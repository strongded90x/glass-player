package app.glassplayer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

/** Process-wide playback core. Lives on the main thread. The service mirrors it into MediaSession. */
public final class Engine implements MediaPlayer.OnPreparedListener, MediaPlayer.OnCompletionListener,
        MediaPlayer.OnErrorListener, AudioManager.OnAudioFocusChangeListener {

    static final String TAG = "GlassEngine";
    public static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;

    public interface Listener {
        default void onTrackChanged(Library.Track t) {}
        default void onStateChanged() {}
        default void onQueueChanged() {}
    }

    /** Implemented by the service: must make us foreground before audio focus is requested. */
    interface Host { void beforePlay(); }

    private static Engine inst;
    public static synchronized Engine get(Context c) {
        if (inst == null) inst = new Engine(c.getApplicationContext());
        return inst;
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager am;
    private final SharedPreferences prefs;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final AudioFocusRequest focusReq;
    /** One audio session for every MediaPlayer we create, so the equalizer survives track changes. */
    private final int sessionId;
    Host host;

    private MediaPlayer mp;
    private boolean prepared, preparing;
    private boolean playWhenReady;
    private boolean hasFocus, resumeOnFocus;
    private long pendingSeek = -1;
    private int errors;

    private final List<Library.Track> queue = new ArrayList<>();
    private List<Library.Track> original = new ArrayList<>();
    private int index = -1;
    private boolean shuffle;
    private int repeat = REPEAT_OFF;
    private boolean restored;

    private long lastPos, lastPosAt;
    private float volume = 1f;
    private final Runnable fader = new Runnable() { @Override public void run() { stepFade(); } };
    private float fadeTarget = 1f; private Runnable afterFade;

    private boolean noisyRegistered;
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) pause();
        }
    };

    private Engine(Context c) {
        ctx = c;
        am = c.getSystemService(AudioManager.class);
        prefs = c.getSharedPreferences("engine", Context.MODE_PRIVATE);
        AudioAttributes attrs = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
        focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener(this, main).setWillPauseWhenDucked(false).build();
        sessionId = am.generateAudioSessionId();
        AudioFx.get(c).attach(sessionId);
    }

    public int audioSession() { return sessionId; }

    // ---- listeners ----------------------------------------------------------------------------

    public void addListener(Listener l) { listeners.addIfAbsent(l); }
    public void removeListener(Listener l) { listeners.remove(l); }
    private void fireTrack() {
        Library.Track t = current();
        for (Listener l : listeners) l.onTrackChanged(t);
    }
    private void fireState() { for (Listener l : listeners) l.onStateChanged(); }
    private void fireQueue() { for (Listener l : listeners) l.onQueueChanged(); }

    // ---- state --------------------------------------------------------------------------------

    public Library.Track current() { return index >= 0 && index < queue.size() ? queue.get(index) : null; }
    public List<Library.Track> queue() { return Collections.unmodifiableList(queue); }
    public int index() { return index; }
    public boolean isPlaying() { return playWhenReady; }
    public boolean isShuffle() { return shuffle; }
    public int repeatMode() { return repeat; }
    public boolean isBuffering() { return preparing; }

    public long duration() {
        Library.Track t = current();
        if (prepared) { try { int d = mp.getDuration(); if (d > 0) return d; } catch (Exception ignored) { } }
        return t == null ? 0 : t.duration;
    }

    /** Smoothly interpolated play-head position (queried from MediaPlayer at most every 200 ms). */
    public long position() {
        if (!prepared) return Math.max(0, pendingSeek);
        long now = SystemClock.uptimeMillis();
        boolean running = playWhenReady && !preparing;
        if (now - lastPosAt > 200 || !running) {
            try { lastPos = mp.getCurrentPosition(); } catch (Exception ignored) { }
            lastPosAt = now;
            return lastPos;
        }
        return Math.min(duration(), lastPos + (now - lastPosAt));
    }

    // ---- commands -----------------------------------------------------------------------------

    public void playQueue(List<Library.Track> list, int start, boolean shuffled) {
        if (list == null || list.isEmpty()) return;
        original = new ArrayList<>(list);
        queue.clear();
        if (shuffled) {
            List<Library.Track> rest = new ArrayList<>(list);
            Library.Track first = start >= 0 && start < rest.size() ? rest.remove(start) : rest.remove(new Random().nextInt(rest.size()));
            Collections.shuffle(rest);
            queue.add(first); queue.addAll(rest);
            index = 0; shuffle = true;
        } else {
            queue.addAll(list);
            index = Math.max(0, Math.min(start, list.size() - 1));
            shuffle = false;
        }
        fireQueue();
        load(true, 0);
    }

    public void jumpTo(int i) {
        if (i < 0 || i >= queue.size()) return;
        index = i;
        load(true, 0);
    }

    public void playNext(Library.Track t) {
        if (t == null) return;
        if (queue.isEmpty()) { playQueue(Collections.singletonList(t), 0, false); return; }
        queue.add(index + 1, t);
        original.add(t);
        fireQueue(); save();
    }

    public void enqueue(Library.Track t) {
        if (t == null) return;
        if (queue.isEmpty()) { playQueue(Collections.singletonList(t), 0, false); return; }
        queue.add(t); original.add(t);
        fireQueue(); save();
    }

    public void removeAt(int i) {
        if (i < 0 || i >= queue.size()) return;
        if (i == index) { // removing the current track: move on
            queue.remove(i);
            if (queue.isEmpty()) { index = -1; stopInternal(); fireTrack(); fireQueue(); fireState(); save(); return; }
            if (index >= queue.size()) index = 0;
            fireQueue();
            load(playWhenReady, 0);
            return;
        }
        Library.Track t = queue.remove(i);
        original.remove(t);
        if (i < index) index--;
        fireQueue(); save();
    }

    public void play() {
        restoreIfNeeded();
        if (current() == null) {
            List<Library.Track> all = Library.get(ctx).tracks();
            if (all.isEmpty()) return;
            playQueue(all, 0, false);
            return;
        }
        if (host != null) host.beforePlay(); else startService();
        if (!requestFocus()) { Log.w(TAG, "audio focus denied"); return; }
        playWhenReady = true;
        registerNoisy(true);
        if (mp == null || (!prepared && !preparing)) { load(true, pendingSeek > 0 ? pendingSeek : 0); return; }
        if (prepared) {
            try { setVolume(0f); mp.start(); fadeTo(1f, 320, null); } catch (Exception e) { Log.w(TAG, "start", e); }
        }
        lastPosAt = 0;
        fireState(); save();
    }

    public void pause() {
        if (!playWhenReady) return;
        playWhenReady = false;
        resumeOnFocus = false;
        registerNoisy(false);
        lastPosAt = 0;
        if (prepared) {
            final MediaPlayer p = mp;
            fadeTo(0f, 200, () -> { try { if (!playWhenReady && p == mp && p.isPlaying()) p.pause(); } catch (Exception ignored) { } savePosition(); });
        }
        fireState(); save();
    }

    public void toggle() { if (playWhenReady) pause(); else play(); }

    public void next() { skip(+1, true); }

    public void prev() {
        if (position() > 3500) { seek(0); return; }
        skip(-1, true);
    }

    private void skip(int dir, boolean user) {
        restoreIfNeeded();
        if (queue.isEmpty()) { if (user) play(); return; }
        int n = queue.size();
        int ni = index + dir;
        if (ni >= n) { if (repeat == REPEAT_OFF && !user) { index = 0; stopAtEnd(); return; } ni = 0; }
        if (ni < 0) ni = repeat == REPEAT_OFF ? 0 : n - 1;
        index = ni;
        load(playWhenReady, 0);
    }

    public void seek(long ms) {
        ms = Math.max(0, Math.min(ms, Math.max(0, duration() - 250)));
        if (prepared) { try { mp.seekTo((int) ms); } catch (Exception ignored) { } lastPos = ms; lastPosAt = SystemClock.uptimeMillis(); }
        else pendingSeek = ms;
        fireState(); savePosition();
    }

    public void toggleShuffle() {
        Library.Track cur = current();
        if (!shuffle) {
            List<Library.Track> rest = new ArrayList<>(queue);
            if (cur != null) rest.remove(index);
            Collections.shuffle(rest);
            queue.clear();
            if (cur != null) queue.add(cur);
            queue.addAll(rest);
            index = cur == null ? -1 : 0;
            shuffle = true;
        } else {
            queue.clear();
            queue.addAll(original);
            index = cur == null ? -1 : Math.max(0, queue.indexOf(cur));
            shuffle = false;
        }
        fireQueue(); fireState(); save();
    }

    public void cycleRepeat() {
        repeat = (repeat + 1) % 3;
        if (mp != null) try { mp.setLooping(repeat == REPEAT_ONE); } catch (Exception ignored) { }
        fireState(); save();
    }

    /** Full stop: used when the notification is dismissed. */
    public void stop() {
        playWhenReady = false;
        registerNoisy(false);
        savePosition();
        stopInternal();
        abandonFocus();
        fireState();
    }

    // ---- MediaPlayer plumbing -----------------------------------------------------------------

    private void load(boolean autoplay, long seekTo) {
        Library.Track t = current();
        stopInternal();
        if (t == null) { fireTrack(); fireState(); return; }
        if (autoplay) {
            if (host != null) host.beforePlay(); else startService();
            if (!requestFocus()) autoplay = false;
        }
        playWhenReady = autoplay;
        registerNoisy(autoplay);
        pendingSeek = seekTo;
        mp = new MediaPlayer();
        mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK);
        try { mp.setAudioSessionId(sessionId); } catch (Exception e) { Log.w(TAG, "session", e); }
        mp.setOnPreparedListener(this);
        mp.setOnCompletionListener(this);
        mp.setOnErrorListener(this);
        try {
            mp.setDataSource(ctx, t.uri);
            mp.setLooping(repeat == REPEAT_ONE);
            preparing = true;
            mp.prepareAsync();
        } catch (Exception e) {
            Log.w(TAG, "setDataSource", e);
            preparing = false;
            main.postDelayed(this::onLoadError, 300);
        }
        Analyzer.get(ctx, t);
        if (index + 1 < queue.size()) Analyzer.prefetch(ctx, queue.get(index + 1));
        fireTrack(); fireState(); save();
    }

    private void stopInternal() {
        main.removeCallbacks(fader);
        afterFade = null;
        if (mp != null) {
            try { mp.reset(); } catch (Exception ignored) { }
            try { mp.release(); } catch (Exception ignored) { }
            mp = null;
        }
        prepared = false; preparing = false;
        lastPosAt = 0;
    }

    @Override public void onPrepared(MediaPlayer p) {
        if (p != mp) return;
        prepared = true; preparing = false; errors = 0;
        if (pendingSeek > 0) { try { p.seekTo((int) pendingSeek); } catch (Exception ignored) { } lastPos = pendingSeek; }
        pendingSeek = -1;
        if (playWhenReady) { setVolume(0f); p.start(); fadeTo(1f, 260, null); }
        else setVolume(1f);
        lastPosAt = 0;
        fireState();
    }

    @Override public void onCompletion(MediaPlayer p) {
        if (p != mp) return;
        if (repeat == REPEAT_ONE) { p.seekTo(0); p.start(); return; }
        if (index + 1 >= queue.size() && repeat == REPEAT_OFF) { stopAtEnd(); return; }
        skip(+1, false);
    }

    private void stopAtEnd() {
        index = Math.max(0, Math.min(index, queue.size() - 1));
        if (index >= queue.size() - 1 && queue.size() > 0) index = 0;
        playWhenReady = false;
        registerNoisy(false);
        load(false, 0);
        abandonFocus();
    }

    @Override public boolean onError(MediaPlayer p, int what, int extra) {
        Log.w(TAG, "error " + what + "/" + extra);
        if (p != mp) return true;
        main.postDelayed(this::onLoadError, 300);
        return true;
    }

    private void onLoadError() {
        stopInternal();
        if (++errors >= Math.min(5, Math.max(1, queue.size()))) { playWhenReady = false; errors = 0; fireState(); return; }
        if (queue.size() > 1) skip(+1, false); else { playWhenReady = false; fireState(); }
    }

    private void setVolume(float v) { volume = v; if (mp != null) try { mp.setVolume(v, v); } catch (Exception ignored) { } }

    private void fadeTo(float target, int ms, Runnable done) {
        main.removeCallbacks(fader);
        fadeTarget = target; afterFade = done;
        fadeStep = Math.max(0.02f, 16f / ms);
        main.post(fader);
    }
    private float fadeStep = 0.05f;
    private void stepFade() {
        float v = volume;
        if (Math.abs(fadeTarget - v) <= fadeStep) {
            setVolume(fadeTarget);
            Runnable r = afterFade; afterFade = null;
            if (r != null) r.run();
            return;
        }
        setVolume(v + Math.signum(fadeTarget - v) * fadeStep);
        main.postDelayed(fader, 16);
    }

    // ---- focus & noisy ------------------------------------------------------------------------

    private boolean requestFocus() {
        if (hasFocus) return true;
        int r = am.requestAudioFocus(focusReq);
        hasFocus = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        return hasFocus;
    }

    private void abandonFocus() { if (hasFocus) { am.abandonAudioFocusRequest(focusReq); hasFocus = false; } }

    @Override public void onAudioFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                hasFocus = false; resumeOnFocus = false; pause(); abandonFocus(); break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                boolean was = playWhenReady; pause(); resumeOnFocus = was; break;
            case AudioManager.AUDIOFOCUS_GAIN:
                hasFocus = true;
                if (resumeOnFocus) { resumeOnFocus = false; play(); }
                break;
            default: break;
        }
    }

    private void registerNoisy(boolean on) {
        if (on == noisyRegistered) return;
        try {
            if (on) ctx.registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED);
            else ctx.unregisterReceiver(noisy);
            noisyRegistered = on;
        } catch (Exception ignored) { }
    }

    private void startService() {
        try {
            ctx.startForegroundService(new Intent(ctx, PlaybackService.class).setAction(PlaybackService.ACT_FOREGROUND));
        } catch (Exception e) { Log.w(TAG, "startForegroundService", e); }
    }

    // ---- persistence --------------------------------------------------------------------------

    private void save() {
        StringBuilder q = new StringBuilder(), o = new StringBuilder();
        for (Library.Track t : queue) q.append(t.id).append(',');
        for (Library.Track t : original) o.append(t.id).append(',');
        Library.Track c = current();
        SharedPreferences.Editor e = prefs.edit()
            .putString("queue", q.toString()).putString("orig", o.toString())
            .putInt("index", index).putBoolean("shuffle", shuffle).putInt("repeat", repeat)
            .putLong("pos", position());
        if (c != null) e.putLong("cur_id", c.id).putString("cur_title", c.title).putString("cur_artist", c.artist)
            .putString("cur_album", c.album).putLong("cur_album_id", c.albumId).putLong("cur_dur", c.duration);
        e.apply();
    }

    public void savePosition() { prefs.edit().putLong("pos", position()).apply(); }

    /** Restores queue/index/position after process death (needs the library). */
    public void restoreIfNeeded() {
        if (restored || !queue.isEmpty()) { restored = true; return; }
        restored = true;
        Library lib = Library.get(ctx);
        lib.ensureLoaded();
        List<Library.Track> q = parse(lib, prefs.getString("queue", ""));
        if (q.isEmpty()) return;
        original = parse(lib, prefs.getString("orig", ""));
        if (original.isEmpty()) original = new ArrayList<>(q);
        queue.addAll(q);
        index = Math.max(0, Math.min(prefs.getInt("index", 0), queue.size() - 1));
        shuffle = prefs.getBoolean("shuffle", false);
        repeat = prefs.getInt("repeat", REPEAT_OFF);
        pendingSeek = prefs.getLong("pos", 0);
        fireQueue(); fireTrack(); fireState();
    }

    private static List<Library.Track> parse(Library lib, String s) {
        List<Library.Track> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        for (String p : s.split(",")) {
            if (p.isEmpty()) continue;
            try { Library.Track t = lib.byId(Long.parseLong(p)); if (t != null) out.add(t); } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    /** Last known track for widgets when the process was just started (no library loaded). */
    public static String[] lastKnown(Context c) {
        SharedPreferences p = c.getSharedPreferences("engine", Context.MODE_PRIVATE);
        if (!p.contains("cur_id")) return null;
        return new String[]{p.getString("cur_title", ""), p.getString("cur_artist", ""), p.getString("cur_album", ""),
            String.valueOf(p.getLong("cur_id", 0)), String.valueOf(p.getLong("cur_album_id", 0)), String.valueOf(p.getLong("cur_dur", 0)),
            String.valueOf(p.getLong("pos", 0))};
    }
}
