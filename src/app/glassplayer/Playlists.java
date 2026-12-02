package app.glassplayer;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * App-local playlists (JSON in private storage): MediaStore playlists are deprecated and
 * read-only for other apps' files under scoped storage. "Любимые" always exists.
 */
final class Playlists {
    static final long FAVORITES = 1;

    static final class Playlist {
        final long id; String name; final long created; final List<Long> ids = new ArrayList<>();
        Playlist(long id, String name, long created) { this.id = id; this.name = name; this.created = created; }
        boolean isFavorites() { return id == FAVORITES; }
    }

    interface Listener { void onPlaylistsChanged(); }

    private static Playlists inst;
    static synchronized Playlists get(Context c) { if (inst == null) inst = new Playlists(c.getApplicationContext()); return inst; }

    private final Context ctx;
    private final File file;
    private final List<Playlist> items = new ArrayList<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private long nextId = 2;

    private Playlists(Context c) {
        ctx = c;
        file = new File(c.getFilesDir(), "playlists.json");
        load();
        if (get(FAVORITES) == null) items.add(0, new Playlist(FAVORITES, "Любимые", 0));
    }

    void addListener(Listener l) { listeners.addIfAbsent(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    /** Favourites first, then newest first. */
    List<Playlist> all() {
        List<Playlist> out = new ArrayList<>(items);
        out.sort((a, b) -> a.isFavorites() ? -1 : b.isFavorites() ? 1 : Long.compare(b.created, a.created));
        return out;
    }

    Playlist get(long id) { for (Playlist p : items) if (p.id == id) return p; return null; }

    /** Resolves ids to tracks; prunes songs that disappeared from the device. */
    List<Library.Track> tracks(Playlist p) {
        Library lib = Library.get(ctx);
        List<Library.Track> out = new ArrayList<>();
        boolean pruned = false;
        for (int i = 0; i < p.ids.size(); i++) {
            Library.Track t = lib.byId(p.ids.get(i));
            if (t != null) out.add(t);
            else if (lib.isLoaded() && !lib.tracks().isEmpty()) { p.ids.remove(i--); pruned = true; }
        }
        if (pruned) save();
        return out;
    }

    long totalMs(Playlist p) { long s = 0; for (Library.Track t : tracks(p)) s += t.duration; return s; }

    long create(String name, List<Library.Track> initial) {
        Playlist p = new Playlist(nextId++, clean(name), System.currentTimeMillis());
        if (initial != null) for (Library.Track t : initial) if (!p.ids.contains(t.id)) p.ids.add(t.id);
        items.add(p);
        changed();
        return p.id;
    }

    void rename(long id, String name) { Playlist p = get(id); if (p != null && !p.isFavorites()) { p.name = clean(name); changed(); } }

    void delete(long id) { Playlist p = get(id); if (p != null && !p.isFavorites()) { items.remove(p); changed(); } }

    /** Adds tracks that are not there yet; returns how many were added. */
    int add(long id, List<Library.Track> ts) {
        Playlist p = get(id);
        if (p == null) return 0;
        int n = 0;
        for (Library.Track t : ts) if (!p.ids.contains(t.id)) { p.ids.add(t.id); n++; }
        if (n > 0) changed();
        return n;
    }

    void remove(long id, long trackId) { Playlist p = get(id); if (p != null && p.ids.remove(Long.valueOf(trackId))) changed(); }

    void move(long id, int from, int to) {
        Playlist p = get(id);
        if (p == null || from == to || from < 0 || to < 0 || from >= p.ids.size() || to >= p.ids.size()) return;
        Long v = p.ids.remove(from);
        p.ids.add(to, v);
        changed();
    }

    boolean isFavorite(Library.Track t) { Playlist f = get(FAVORITES); return t != null && f != null && f.ids.contains(t.id); }

    /** Returns the new state. */
    boolean toggleFavorite(Library.Track t) {
        Playlist f = get(FAVORITES);
        if (t == null || f == null) return false;
        boolean on;
        if (f.ids.contains(t.id)) { f.ids.remove(Long.valueOf(t.id)); on = false; }
        else { f.ids.add(0, t.id); on = true; }
        changed();
        return on;
    }

    private static String clean(String s) {
        s = s == null ? "" : s.trim();
        return s.isEmpty() ? "Новый плейлист" : s.length() > 60 ? s.substring(0, 60) : s;
    }

    private void changed() {
        save();
        main.post(() -> { for (Listener l : listeners) l.onPlaylistsChanged(); });
    }

    // ---- persistence ---------------------------------------------------------------------------

    private void load() {
        if (!file.exists()) return;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int off = 0, r;
            while (off < buf.length && (r = in.read(buf, off, buf.length - off)) > 0) off += r;
            JSONObject root = new JSONObject(new String(buf, 0, off, StandardCharsets.UTF_8));
            nextId = Math.max(2, root.optLong("next", 2));
            JSONArray arr = root.getJSONArray("playlists");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Playlist p = new Playlist(o.getLong("id"), o.getString("name"), o.optLong("created"));
                JSONArray ids = o.getJSONArray("tracks");
                for (int k = 0; k < ids.length(); k++) p.ids.add(ids.getLong(k));
                items.add(p);
                nextId = Math.max(nextId, p.id + 1);
            }
        } catch (Exception e) { Log.w("GlassPlaylists", "load", e); }
    }

    private void save() {
        try {
            JSONObject root = new JSONObject();
            root.put("next", nextId);
            JSONArray arr = new JSONArray();
            for (Playlist p : items) {
                JSONObject o = new JSONObject();
                o.put("id", p.id); o.put("name", p.name); o.put("created", p.created);
                JSONArray ids = new JSONArray();
                for (Long id : p.ids) ids.put(id);
                o.put("tracks", ids);
                arr.put(o);
            }
            root.put("playlists", arr);
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(root.toString().getBytes(StandardCharsets.UTF_8)); }
            if (!tmp.renameTo(file)) Log.w("GlassPlaylists", "rename failed");
        } catch (Exception e) { Log.w("GlassPlaylists", "save", e); }
    }

    static List<Long> unmodifiable(List<Long> l) { return Collections.unmodifiableList(l); }
}
