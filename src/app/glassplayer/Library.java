package app.glassplayer;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Local music from MediaStore, grouped into albums and artists. */
public final class Library {

    public static final class Track {
        public final long id, albumId, artistId, duration, dateAdded;
        public final String title, artist, album;
        public final int trackNo, year;
        public final Uri uri;
        final String key;

        Track(long id, String title, String artist, String album, long albumId, long artistId,
              long duration, int trackNo, int year, long dateAdded) {
            this.id = id; this.title = title; this.artist = artist; this.album = album;
            this.albumId = albumId; this.artistId = artistId; this.duration = duration;
            this.trackNo = trackNo; this.year = year; this.dateAdded = dateAdded;
            this.uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
            this.key = norm(title + " " + artist + " " + album);
        }
    }

    public static final class Album {
        public final long id; public final String title, artist; public int year;
        public final List<Track> tracks = new ArrayList<>();
        final String key;
        Album(long id, String title, String artist) { this.id = id; this.title = title; this.artist = artist; key = norm(title + " " + artist); }
        public long totalMs() { long s = 0; for (Track t : tracks) s += t.duration; return s; }
        public Track first() { return tracks.isEmpty() ? null : tracks.get(0); }
    }

    public static final class Artist {
        public final String name; public final List<Track> tracks = new ArrayList<>();
        public final List<Album> albums = new ArrayList<>();
        final String key;
        Artist(String name) { this.name = name; key = norm(name); }
        public Track first() { return tracks.isEmpty() ? null : tracks.get(0); }
    }

    public interface Listener { void onLibraryChanged(); }

    private static Library inst;
    public static synchronized Library get(Context c) {
        if (inst == null) inst = new Library(c.getApplicationContext());
        return inst;
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile List<Track> tracks = Collections.emptyList();
    private volatile List<Album> albums = Collections.emptyList();
    private volatile List<Artist> artists = Collections.emptyList();
    private volatile Map<Long, Track> byId = Collections.emptyMap();
    private volatile boolean loaded;
    private boolean observing;
    private final Object loadLock = new Object();

    private Library(Context c) { ctx = c; }

    public List<Track> tracks() { return tracks; }
    public List<Album> albums() { return albums; }
    public List<Artist> artists() { return artists; }
    public boolean isLoaded() { return loaded; }
    public Track byId(long id) { return byId.get(id); }

    public Album album(long id) { for (Album a : albums) if (a.id == id) return a; return null; }
    public Artist artist(String name) { for (Artist a : artists) if (a.name.equals(name)) return a; return null; }

    public void addListener(Listener l) { listeners.addIfAbsent(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    public boolean hasPermission() {
        return ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    /** Loads on a background thread, notifies listeners on the main thread. */
    public void loadAsync() {
        new Thread(() -> { loadSync(); main.post(this::fire); }, "library").start();
    }

    public void ensureLoaded() { if (!loaded) loadSync(); }

    private void fire() { for (Listener l : listeners) l.onLibraryChanged(); }

    public void loadSync() {
        synchronized (loadLock) {
            if (!hasPermission()) { loaded = true; return; }
            List<Track> list = new ArrayList<>();
            String[] proj = {
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.ARTIST_ID,
                MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR,
                MediaStore.Audio.Media.DATE_ADDED
            };
            String sel = "(" + MediaStore.Audio.Media.IS_MUSIC + "!=0 OR " + MediaStore.Audio.Media.IS_AUDIOBOOK + "!=0) AND "
                + MediaStore.Audio.Media.DURATION + ">=5000";
            try (Cursor c = ctx.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, sel, null, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String title = clean(c.getString(1), "Без названия");
                        String artist = clean(c.getString(2), "Неизвестный исполнитель");
                        String album = clean(c.getString(3), "Без альбома");
                        int tn = c.getInt(7) % 1000;
                        list.add(new Track(c.getLong(0), title, artist, album, c.getLong(4), c.getLong(5),
                            c.getLong(6), tn, c.getInt(8), c.getLong(9)));
                    }
                }
            } catch (Exception e) { android.util.Log.w("GlassLibrary", "query failed", e); }
            final java.text.Collator col = java.text.Collator.getInstance();
            col.setStrength(java.text.Collator.SECONDARY);
            list.sort((x, y) -> col.compare(x.title, y.title));

            Map<Long, Track> ids = new HashMap<>();
            LinkedHashMap<Long, Album> al = new LinkedHashMap<>();
            LinkedHashMap<String, Artist> ar = new LinkedHashMap<>();
            for (Track t : list) {
                ids.put(t.id, t);
                Album a = al.get(t.albumId);
                if (a == null) { a = new Album(t.albumId, t.album, t.artist); al.put(t.albumId, a); }
                a.tracks.add(t);
                if (t.year > 0) a.year = t.year;
                Artist r = ar.get(t.artist);
                if (r == null) { r = new Artist(t.artist); ar.put(t.artist, r); }
                r.tracks.add(t);
            }
            List<Album> albumList = new ArrayList<>(al.values());
            for (Album a : albumList) a.tracks.sort((x, y) -> x.trackNo != y.trackNo ? Integer.compare(x.trackNo, y.trackNo) : x.title.compareToIgnoreCase(y.title));
            albumList.sort((x, y) -> col.compare(x.title, y.title));
            List<Artist> artistList = new ArrayList<>(ar.values());
            for (Artist r : artistList) {
                for (Album a : albumList) if (a.artist.equals(r.name)) r.albums.add(a);
            }
            artistList.sort((x, y) -> col.compare(x.name, y.name));

            tracks = Collections.unmodifiableList(list);
            albums = Collections.unmodifiableList(albumList);
            artists = Collections.unmodifiableList(artistList);
            byId = ids;
            loaded = true;
            if (!observing) {
                observing = true;
                main.post(() -> ctx.getContentResolver().registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true,
                    new ContentObserver(main) {
                        Runnable pending = () -> loadAsync();
                        @Override public void onChange(boolean self) { main.removeCallbacks(pending); main.postDelayed(pending, 1500); }
                    }));
            }
        }
    }

    // ---- search -------------------------------------------------------------------------------

    public static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    public List<Track> searchTracks(String q) {
        String n = norm(q.trim()); List<Track> out = new ArrayList<>();
        if (n.isEmpty()) return out;
        for (Track t : tracks) if (t.key.contains(n)) out.add(t);
        return out;
    }
    public List<Album> searchAlbums(String q) {
        String n = norm(q.trim()); List<Album> out = new ArrayList<>();
        if (n.isEmpty()) return out;
        for (Album a : albums) if (a.key.contains(n)) out.add(a);
        return out;
    }
    public List<Artist> searchArtists(String q) {
        String n = norm(q.trim()); List<Artist> out = new ArrayList<>();
        if (n.isEmpty()) return out;
        for (Artist a : artists) if (a.key.contains(n)) out.add(a);
        return out;
    }

    private static String clean(String s, String fallback) {
        if (s == null) return fallback;
        s = s.trim();
        if (s.isEmpty() || s.equals("<unknown>")) return fallback;
        return s;
    }

    // ---- formatting ---------------------------------------------------------------------------

    public static String time(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (h > 0) return String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec);
        return String.format(Locale.ROOT, "%d:%02d", m, sec);
    }

    public static String plural(int n, String one, String few, String many) {
        int a = Math.abs(n) % 100, b = a % 10;
        String w = (a > 10 && a < 20) ? many : b > 1 && b < 5 ? few : b == 1 ? one : many;
        return n + " " + w;
    }

    public static String tracksWord(int n) { return plural(n, "трек", "трека", "треков"); }
    public static String albumsWord(int n) { return plural(n, "альбом", "альбома", "альбомов"); }

    public static String longTime(long ms) {
        long min = Math.round(ms / 60000.0);
        if (min < 60) return min + " мин";
        return (min / 60) + " ч " + (min % 60) + " мин";
    }
}
