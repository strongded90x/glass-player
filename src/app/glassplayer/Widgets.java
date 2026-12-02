package app.glassplayer;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.RemoteViews;

/** Home-screen widgets: glass tiles over a blurred cover, three sizes. */
final class Widgets {
    private Widgets() {}

    static final int SMALL = 0, WIDE = 1, LARGE = 2;
    private static final Class<?>[] PROVIDERS = {WidgetSmall.class, WidgetWide.class, WidgetLarge.class};
    private static final int[] LAYOUTS = {R.layout.widget_small, R.layout.widget_wide, R.layout.widget_large};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static long artKey = Long.MIN_VALUE;
    private static Bitmap cover, backdrop;
    private static boolean loadingArt;

    /** Called by providers (any process state): load library + art off the main thread, then render. */
    static void refreshAsync(Context ctx, BroadcastReceiver.PendingResult pr) {
        Context c = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                Library.get(c).ensureLoaded();
                MAIN.post(() -> {
                    Engine.get(c).restoreIfNeeded();
                    Library.Track t = Engine.get(c).current();
                    Art.execute(() -> {
                        if (t != null) Art.loadSync(c, t, 512);
                        MAIN.post(() -> { updateAll(c); if (pr != null) pr.finish(); });
                    });
                });
            } catch (Throwable e) { if (pr != null) pr.finish(); }
        }, "widgets").start();
    }

    static boolean any(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (Class<?> p : PROVIDERS) if (m.getAppWidgetIds(new ComponentName(c, p)).length > 0) return true;
        return false;
    }

    static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[][] ids = new int[3][];
        boolean any = false;
        for (int i = 0; i < 3; i++) { ids[i] = m.getAppWidgetIds(new ComponentName(c, PROVIDERS[i])); any |= ids[i].length > 0; }
        if (!any) return;
        prepareArt(c);
        for (int i = 0; i < 3; i++) for (int id : ids[i]) m.updateAppWidget(id, i == LARGE ? responsiveLarge(c) : build(c, i, LAYOUTS[i]));
    }

    static void updateProgress(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, WidgetLarge.class));
        if (ids.length == 0) return;
        Engine e = Engine.get(c);
        long dur = Math.max(1, e.duration()), pos = e.position();
        java.util.Map<android.util.SizeF, RemoteViews> map = new java.util.HashMap<>();
        int[] layouts = {R.layout.widget_large, R.layout.widget_large_tall};
        float[] heights = {100f, 230f};
        for (int i = 0; i < 2; i++) {
            RemoteViews v = new RemoteViews(c.getPackageName(), layouts[i]);
            v.setProgressBar(R.id.w_progress, 1000, (int) (pos * 1000 / dur), false);
            v.setChronometer(R.id.w_elapsed, SystemClock.elapsedRealtime() - pos, null, e.isPlaying());
            map.put(new android.util.SizeF(240f, heights[i]), v);
        }
        RemoteViews all = new RemoteViews(map);
        for (int id : ids) m.partiallyUpdateAppWidget(id, all);
    }

    private static void prepareArt(Context c) {
        Engine e = Engine.get(c);
        Library.Track t = e.current();
        long key = t == null ? -1 : t.albumId;
        if (key == artKey && cover != null) return;
        Bitmap src = t == null ? null : Art.cached(t, 512);
        if (src == null && t != null && !Art.isMissing(t)) {
            if (!loadingArt) {
                loadingArt = true;
                Art.load(c, t, 512, (b, real) -> { loadingArt = false; updateAll(c); });
            }
            src = null;
        }
        if (src == null) src = Art.generated(t, 360);
        else artKey = key;
        if (t == null || Art.isMissing(t)) artKey = key;
        cover = Art.rounded(src, 220, 0.16f);
        backdrop = Art.blur(src, 48, 48, 3, 0.30f);
    }

    /** 4×2 gets the compact layout, 4×3 and taller get a big-cover layout (Android 12+ responsive RemoteViews). */
    private static RemoteViews responsiveLarge(Context c) {
        java.util.Map<android.util.SizeF, RemoteViews> map = new java.util.HashMap<>();
        map.put(new android.util.SizeF(240f, 100f), build(c, LARGE, R.layout.widget_large));
        map.put(new android.util.SizeF(240f, 230f), build(c, LARGE, R.layout.widget_large_tall));
        return new RemoteViews(map);
    }

    private static RemoteViews build(Context c, int type, int layout) {
        Engine e = Engine.get(c);
        Library.Track t = e.current();
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        String title = "Glass Player", artist = "Нажмите, чтобы слушать", album = "";
        long dur = 0, pos = 0;
        if (t != null) { title = t.title; artist = t.artist; album = t.album; dur = e.duration(); pos = e.position(); }
        else {
            String[] last = Engine.lastKnown(c);
            if (last != null) { title = last[0]; artist = last[1]; album = last[2]; dur = parse(last[5]); pos = parse(last[6]); }
        }
        boolean playing = e.isPlaying();
        v.setTextViewText(R.id.w_title, title);
        v.setTextViewText(R.id.w_artist, artist);
        if (cover != null) v.setImageViewBitmap(R.id.w_cover, cover);
        if (backdrop != null) v.setImageViewBitmap(R.id.w_bg, backdrop);
        v.setImageViewResource(R.id.w_play, playing ? R.drawable.ic_pause : R.drawable.ic_play);
        v.setContentDescription(R.id.w_play, playing ? "Пауза" : "Играть");
        v.setOnClickPendingIntent(R.id.w_play, PlaybackService.action(c, PlaybackService.ACT_TOGGLE, 100));
        v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, 101,
            new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        if (type != SMALL) {
            v.setOnClickPendingIntent(R.id.w_prev, PlaybackService.action(c, PlaybackService.ACT_PREV, 102));
            v.setOnClickPendingIntent(R.id.w_next, PlaybackService.action(c, PlaybackService.ACT_NEXT, 103));
        }
        if (type == LARGE) {
            v.setTextViewText(R.id.w_album, album);
            long d = Math.max(1, dur);
            v.setProgressBar(R.id.w_progress, 1000, (int) (Math.min(pos, d) * 1000 / d), false);
            v.setChronometer(R.id.w_elapsed, SystemClock.elapsedRealtime() - pos, null, playing);
            v.setTextViewText(R.id.w_duration, Library.time(dur));
            boolean sh = e.isShuffle(); int rp = e.repeatMode();
            v.setImageViewResource(R.id.w_shuffle, sh ? R.drawable.ic_shuffle_on : R.drawable.ic_shuffle);
            v.setInt(R.id.w_shuffle, "setColorFilter", sh ? 0xFFFFFFFF : 0x99FFFFFF);
            v.setImageViewResource(R.id.w_repeat, rp == Engine.REPEAT_ONE ? R.drawable.ic_repeat_one : rp == Engine.REPEAT_ALL ? R.drawable.ic_repeat_on : R.drawable.ic_repeat);
            v.setInt(R.id.w_repeat, "setColorFilter", rp != Engine.REPEAT_OFF ? 0xFFFFFFFF : 0x99FFFFFF);
            v.setOnClickPendingIntent(R.id.w_shuffle, PlaybackService.action(c, PlaybackService.ACT_SHUFFLE, 104));
            v.setOnClickPendingIntent(R.id.w_repeat, PlaybackService.action(c, PlaybackService.ACT_REPEAT, 105));
        }
        return v;
    }

    private static long parse(String s) { try { return Long.parseLong(s); } catch (Exception e) { return 0; } }

    /** Asks the launcher to pin a widget (shows the system "Add to Home screen" dialog). */
    static boolean requestPin(Context c, int type) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (!m.isRequestPinAppWidgetSupported()) return false;
        return m.requestPinAppWidget(new ComponentName(c, PROVIDERS[type]), null, null);
    }
}
