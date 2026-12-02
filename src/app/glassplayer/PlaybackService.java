package app.glassplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.service.media.MediaBrowserService;
import android.util.Log;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Foreground media service: owns the MediaSession (lock screen, shade player, headset buttons,
 * Bluetooth), the media notification and widget refreshes. Playback itself lives in {@link Engine}.
 */
public class PlaybackService extends MediaBrowserService implements Engine.Listener, Engine.Host {
    static final String TAG = "GlassService";
    static final String ACT_FOREGROUND = "app.glassplayer.FOREGROUND";
    static final String ACT_TOGGLE = "app.glassplayer.TOGGLE";
    static final String ACT_PLAY = "app.glassplayer.PLAY";
    static final String ACT_PAUSE = "app.glassplayer.PAUSE";
    static final String ACT_NEXT = "app.glassplayer.NEXT";
    static final String ACT_PREV = "app.glassplayer.PREV";
    static final String ACT_SHUFFLE = "app.glassplayer.SHUFFLE";
    static final String ACT_REPEAT = "app.glassplayer.REPEAT";
    static final String ACT_DISMISS = "app.glassplayer.DISMISS";
    static final String CUSTOM_SHUFFLE = "shuffle", CUSTOM_REPEAT = "repeat";

    static final String CHANNEL = "playback";
    static final int NOTIF_ID = 7;

    static volatile PlaybackService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Engine engine;
    private MediaSession session;
    private NotificationManager nm;
    private boolean foreground, started;
    private Bitmap art; private long artAlbum = Long.MIN_VALUE; private boolean artReal;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (engine.isPlaying()) { Widgets.updateProgress(PlaybackService.this); engine.savePosition(); main.postDelayed(this, 5000); }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Воспроизведение", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Управление музыкой в шторке и на экране блокировки");
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);

        engine = Engine.get(this);
        engine.host = this;
        session = new MediaSession(this, "GlassPlayer");
        session.setCallback(new Callback(), main);
        session.setSessionActivity(openApp());
        session.setMediaButtonBroadcastReceiver(new ComponentName(this, MediaButtonReceiver.class));
        session.setPlaybackToLocal(new android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build());
        setSessionToken(session.getSessionToken());
        engine.addListener(this);
        engine.restoreIfNeeded();
        refreshAll(true);
    }

    @Override public void onDestroy() {
        instance = null;
        main.removeCallbacksAndMessages(null);
        engine.removeListener(this);
        if (engine.host == this) engine.host = null;
        session.setActive(false);
        session.release();
        super.onDestroy();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Started via startForegroundService(): promote right away, before touching audio focus.
        started = true;
        goForeground();
        String a = intent == null ? null : intent.getAction();
        if (a != null) {
            switch (a) {
                case ACT_TOGGLE: engine.toggle(); break;
                case ACT_PLAY: engine.play(); break;
                case ACT_PAUSE: engine.pause(); break;
                case ACT_NEXT: engine.next(); break;
                case ACT_PREV: engine.prev(); break;
                case ACT_SHUFFLE: engine.toggleShuffle(); break;
                case ACT_REPEAT: engine.cycleRepeat(); break;
                case ACT_DISMISS: dismiss(); return START_NOT_STICKY;
                case Intent.ACTION_MEDIA_BUTTON:
                    KeyEvent ke = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent.class);
                    if (ke != null) handleKey(ke);
                    break;
                default: break;
            }
        }
        settleForeground();
        return START_NOT_STICKY;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        if (!engine.isPlaying()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
    }

    private void dismiss() {
        engine.stop();
        session.setActive(false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        nm.cancel(NOTIF_ID);
        foreground = false;
        stopSelf();
    }

    private void handleKey(KeyEvent ke) {
        if (ke.getAction() != KeyEvent.ACTION_DOWN) return;
        switch (ke.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_PLAY: engine.play(); break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: engine.pause(); break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: engine.next(); break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: engine.prev(); break;
            case KeyEvent.KEYCODE_MEDIA_STOP: engine.pause(); break;
            default: engine.toggle(); break;
        }
    }

    // ---- Engine.Host --------------------------------------------------------------------------

    @Override public void beforePlay() {
        started = true;
        session.setActive(true);
        goForeground();
    }

    private void goForeground() {
        try {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            foreground = true;
        } catch (Exception e) {
            Log.w(TAG, "startForeground not allowed: " + e);
        }
    }

    /** Keep the service foreground only while music plays; when paused, leave a dismissible notification. */
    private void settleForeground() {
        if (engine.isPlaying()) { if (!foreground) goForeground(); return; }
        if (foreground) {
            stopForeground(STOP_FOREGROUND_DETACH);
            foreground = false;
        }
        if (engine.current() != null) nm.notify(NOTIF_ID, buildNotification());
        else { nm.cancel(NOTIF_ID); }
    }

    // ---- Engine.Listener ----------------------------------------------------------------------

    @Override public void onTrackChanged(Library.Track t) { refreshAll(true); }
    @Override public void onStateChanged() { refreshAll(false); }
    @Override public void onQueueChanged() { updateQueue(); }

    private void refreshAll(boolean trackChanged) {
        Library.Track t = engine.current();
        if (t != null && (trackChanged || t.albumId != artAlbum)) loadArt(t);
        updateMetadata();
        updateState();
        if (engine.isPlaying()) started = true;
        if (started) {
            if (t != null) session.setActive(true);
            if (engine.isPlaying()) { if (foreground) nm.notify(NOTIF_ID, buildNotification()); else goForeground(); }
            else settleForeground();
        }
        Widgets.updateAll(this);
        main.removeCallbacks(ticker);
        if (engine.isPlaying()) main.postDelayed(ticker, 5000);
    }

    private void loadArt(Library.Track t) {
        final long album = t.albumId;
        artAlbum = album;
        Bitmap hit = Art.cached(t, 512);
        if (hit != null) { art = hit; artReal = true; return; }
        art = null;
        Art.load(this, t, 512, (b, real) -> {
            if (artAlbum != album) return;
            art = b; artReal = real;
            updateMetadata();
            if (started && engine.current() != null) nm.notify(NOTIF_ID, buildNotification());
            Widgets.updateAll(this);
        });
    }

    private void updateMetadata() {
        Library.Track t = engine.current();
        if (t == null) { session.setMetadata(null); return; }
        MediaMetadata.Builder b = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, String.valueOf(t.id))
            .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, t.title)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, t.artist)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, t.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, engine.duration())
            .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, engine.index() + 1)
            .putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, engine.queue().size());
        if (art != null) { b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art); b.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, art); }
        session.setMetadata(b.build());
    }

    private void updateState() {
        boolean playing = engine.isPlaying();
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO
            | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM | PlaybackState.ACTION_PLAY_FROM_MEDIA_ID;
        int state = engine.current() == null ? PlaybackState.STATE_NONE
            : engine.isBuffering() && playing ? PlaybackState.STATE_BUFFERING
            : playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        PlaybackState.Builder b = new PlaybackState.Builder()
            .setActions(actions)
            .setState(state, engine.position(), playing ? 1f : 0f, SystemClock.elapsedRealtime())
            .setActiveQueueItemId(engine.index());
        boolean sh = engine.isShuffle();
        int rp = engine.repeatMode();
        b.addCustomAction(new PlaybackState.CustomAction.Builder(CUSTOM_SHUFFLE,
            sh ? "Перемешивание: вкл" : "Перемешивание: выкл", sh ? R.drawable.ic_shuffle_on : R.drawable.ic_shuffle).build());
        b.addCustomAction(new PlaybackState.CustomAction.Builder(CUSTOM_REPEAT,
            rp == Engine.REPEAT_ONE ? "Повтор трека" : rp == Engine.REPEAT_ALL ? "Повтор очереди" : "Повтор выкл",
            rp == Engine.REPEAT_ONE ? R.drawable.ic_repeat_one : rp == Engine.REPEAT_ALL ? R.drawable.ic_repeat_on : R.drawable.ic_repeat).build());
        session.setPlaybackState(b.build());
    }

    private void updateQueue() {
        List<Library.Track> q = engine.queue();
        List<MediaSession.QueueItem> items = new ArrayList<>(Math.min(q.size(), 500));
        for (int i = 0; i < q.size() && i < 500; i++) {
            Library.Track t = q.get(i);
            items.add(new MediaSession.QueueItem(new MediaDescription.Builder().setMediaId(String.valueOf(t.id))
                .setTitle(t.title).setSubtitle(t.artist).setDescription(t.album).build(), i));
        }
        session.setQueue(items);
        session.setQueueTitle("Очередь");
    }

    // ---- notification -------------------------------------------------------------------------

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_PLAYER, true);
        return PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static PendingIntent action(Context c, String a, int req) {
        Intent i = new Intent(c, PlaybackService.class).setAction(a);
        return PendingIntent.getForegroundService(c, req, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNotification() {
        Library.Track t = engine.current();
        boolean playing = engine.isPlaying();
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(t == null ? "Glass Player" : t.title)
            .setContentText(t == null ? "Готов к воспроизведению" : t.artist)
            .setSubText(t == null ? null : t.album)
            .setContentIntent(openApp())
            .setDeleteIntent(action(this, ACT_DISMISS, 20))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setColor(0xFF7C5CFF);
        if (art != null) b.setLargeIcon(art);
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_prev), "Назад", action(this, ACT_PREV, 21)).build());
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, playing ? R.drawable.ic_pause : R.drawable.ic_play),
            playing ? "Пауза" : "Играть", action(this, ACT_TOGGLE, 22)).build());
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_next), "Далее", action(this, ACT_NEXT, 23)).build());
        b.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }

    // ---- MediaSession callbacks (shade player, lock screen, headset, Bluetooth, Wear) ---------

    private final class Callback extends MediaSession.Callback {
        @Override public void onPlay() { beforePlay(); engine.play(); }
        @Override public void onPause() { engine.pause(); }
        @Override public void onStop() { engine.pause(); }
        @Override public void onSkipToNext() { engine.next(); }
        @Override public void onSkipToPrevious() { engine.prev(); }
        @Override public void onSeekTo(long pos) { engine.seek(pos); }
        @Override public void onSkipToQueueItem(long id) { beforePlay(); engine.jumpTo((int) id); }
        @Override public void onPlayFromMediaId(String mediaId, Bundle extras) {
            Library lib = Library.get(PlaybackService.this);
            lib.ensureLoaded();
            List<Library.Track> all = lib.tracks();
            try {
                long id = Long.parseLong(mediaId);
                for (int i = 0; i < all.size(); i++) if (all.get(i).id == id) { beforePlay(); engine.playQueue(all, i, false); return; }
            } catch (NumberFormatException ignored) { }
        }
        @Override public void onCustomAction(String action, Bundle extras) {
            if (CUSTOM_SHUFFLE.equals(action)) engine.toggleShuffle();
            else if (CUSTOM_REPEAT.equals(action)) engine.cycleRepeat();
        }
    }

    // ---- MediaBrowserService: lets System UI resume playback and cars browse the library -----

    @Override public BrowserRoot onGetRoot(String clientPackageName, int clientUid, Bundle rootHints) {
        boolean trusted = clientUid == Process.myUid() || clientUid == Process.SYSTEM_UID
            || "com.android.systemui".equals(clientPackageName)
            || "com.google.android.projection.gearhead".equals(clientPackageName)
            || "com.samsung.android.app.routines".equals(clientPackageName);
        if (!trusted) return null;
        if (rootHints != null && rootHints.getBoolean(BrowserRoot.EXTRA_RECENT)) {
            Bundle extras = new Bundle(); extras.putBoolean(BrowserRoot.EXTRA_RECENT, true);
            return new BrowserRoot("recent", extras);
        }
        return new BrowserRoot("root", null);
    }

    @Override public void onLoadChildren(String parentId, Result<List<MediaBrowser.MediaItem>> result) {
        List<MediaBrowser.MediaItem> out = new ArrayList<>();
        if ("recent".equals(parentId)) {
            engine.restoreIfNeeded();
            Library.Track t = engine.current();
            if (t != null) out.add(item(t));
        } else if ("root".equals(parentId)) {
            Library lib = Library.get(this);
            lib.ensureLoaded();
            for (Library.Track t : lib.tracks()) { out.add(item(t)); if (out.size() >= 400) break; }
        }
        result.sendResult(out);
    }

    private MediaBrowser.MediaItem item(Library.Track t) {
        MediaDescription.Builder d = new MediaDescription.Builder().setMediaId(String.valueOf(t.id))
            .setTitle(t.title).setSubtitle(t.artist).setDescription(t.album);
        Bitmap b = Art.cached(t, 160);
        if (b != null) d.setIconBitmap(b);
        return new MediaBrowser.MediaItem(d.build(), MediaBrowser.MediaItem.FLAG_PLAYABLE);
    }
}
