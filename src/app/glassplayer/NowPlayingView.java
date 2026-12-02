package app.glassplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Full-screen player: big cover with music-reactive glow, glass control card, waveform seek. */
final class NowPlayingView extends FrameLayout implements Engine.Listener, Pulse.Frame, Playlists.Listener, AudioFx.Listener {
    interface Host {
        void dragSheet(float dy); void releaseSheet(float vy); void closePlayer();
        void openQueue(); void trackMenu(Library.Track t); void openEq();
    }

    Host host;
    private final Engine engine;
    private final Pulse pulse;
    private final LinearLayout root;
    private final FrameLayout coverArea;
    private final ImageView cover, glow;
    private final TextView albumLabel, title, artist, elapsed, remaining;
    final GlassPanel card;
    private final WaveSeekBar wave;
    private final PlayPauseView pp;
    private final ImageView shuffle, repeat, heart, eqBtn;
    private final int slop;
    private float downX, downY; private int mode; private boolean downOnCover;
    private VelocityTracker vt;
    private int pendingDir;
    private long boundId = -1, lastSec = -1;
    private boolean scrubbing; private long scrubMs;
    private final GestureDetector taps;
    float openness = 0f;
    private long scaleLock;

    NowPlayingView(Context c) {
        super(c);
        engine = Engine.get(c);
        pulse = Pulse.get(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setClipChildren(false);

        root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipChildren(false);
        addView(root, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // top bar
        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(10), 0, Ui.dp(10), 0);
        root.addView(top, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(60)));
        ImageView down = Ui.icon(c, R.drawable.ic_down, 44, 8, Ui.WHITE);
        down.setContentDescription("Свернуть");
        down.setOnClickListener(v -> { Ui.click(v); if (host != null) host.closePlayer(); });
        top.addView(down, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        LinearLayout mid = new LinearLayout(c);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setGravity(Gravity.CENTER_HORIZONTAL);
        top.addView(mid, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView now = Ui.line(c, "СЕЙЧАС ИГРАЕТ", 11, Ui.TEXT3, Ui.semi());
        now.setLetterSpacing(0.14f);
        now.setGravity(Gravity.CENTER);
        mid.addView(now, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        albumLabel = Ui.line(c, "", 14, Ui.WHITE, Ui.semi());
        albumLabel.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        al.topMargin = Ui.dp(4);
        mid.addView(albumLabel, al);
        eqBtn = Ui.icon(c, R.drawable.ic_eq, 44, 11, Ui.WHITE);
        eqBtn.setContentDescription("Эквалайзер");
        eqBtn.setOnClickListener(v -> { Ui.click(v); if (host != null) host.openEq(); });
        top.addView(eqBtn, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        ImageView queue = Ui.icon(c, R.drawable.ic_queue, 44, 10, Ui.WHITE);
        queue.setContentDescription("Очередь");
        queue.setOnClickListener(v -> { Ui.click(v); if (host != null) host.openQueue(); });
        top.addView(queue, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));

        // cover
        coverArea = new FrameLayout(c) {
            @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
                int w = r - l, h = b - t;
                int s = Math.max(0, Math.min(w - Ui.dp(56), h - Ui.dp(24)));
                int cx = w / 2, cy = h / 2;
                cover.layout(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2);
                int g = (int) (s / Art.GLOW_INNER * 0.5f);
                glow.layout(cx - g, cy - g + Ui.dp(16), cx + g, cy + g + Ui.dp(16));
            }
            @Override protected void onMeasure(int ws, int hs) {
                setMeasuredDimension(MeasureSpec.getSize(ws), MeasureSpec.getSize(hs));
                int w = getMeasuredWidth(), h = getMeasuredHeight();
                int s = Math.max(0, Math.min(w - Ui.dp(56), h - Ui.dp(24)));
                cover.measure(MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY));
                int g = (int) (s / Art.GLOW_INNER);
                glow.measure(MeasureSpec.makeMeasureSpec(g, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(g, MeasureSpec.EXACTLY));
            }
        };
        coverArea.setClipChildren(false);
        glow = new ImageView(c);
        glow.setScaleType(ImageView.ScaleType.FIT_XY);
        glow.setAlpha(0.8f);
        coverArea.addView(glow);
        cover = new ImageView(c);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Ui.clipRound(cover, 30);
        cover.setElevation(Ui.dpf(2));
        coverArea.addView(cover);
        root.addView(coverArea, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // glass control card
        card = new GlassPanel(c, 32);
        card.setTint(0x26FFFFFF, 0x12FFFFFF);
        card.setDarken(0x1A000000);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cl.leftMargin = cl.rightMargin = Ui.dp(14);
        root.addView(card, cl);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(22), Ui.dp(20), Ui.dp(16), Ui.dp(10));
        card.addView(box, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(head);
        LinearLayout names = new LinearLayout(c);
        names.setOrientation(LinearLayout.VERTICAL);
        head.addView(names, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        title = Ui.line(c, "Ничего не играет", 24, Ui.WHITE, Ui.bold());
        title.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        title.setMarqueeRepeatLimit(-1);
        title.setHorizontalFadingEdgeEnabled(true);
        title.setSelected(true);
        names.addView(title);
        artist = Ui.line(c, "", 16, Ui.TEXT2, Ui.medium());
        LinearLayout.LayoutParams arl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        arl.topMargin = Ui.dp(6);
        names.addView(artist, arl);
        heart = Ui.icon(c, R.drawable.ic_heart_outline, 44, 10, Ui.WHITE);
        heart.setContentDescription("В любимые");
        heart.setOnClickListener(v -> {
            Library.Track t = engine.current();
            if (t == null) return;
            boolean on = Playlists.get(getContext()).toggleFavorite(t);
            Ui.confirm(v);
            updateHeart();
            heart.setScaleX(0.6f); heart.setScaleY(0.6f);
            heart.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(new android.view.animation.OvershootInterpolator(4f)).start();
            android.widget.Toast.makeText(getContext(), on ? "Добавлено в «Любимые»" : "Убрано из «Любимых»", android.widget.Toast.LENGTH_SHORT).show();
        });
        head.addView(heart, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        ImageView more = Ui.icon(c, R.drawable.ic_more, 40, 9, Ui.WHITE);
        more.setContentDescription("Действия с треком");
        more.setOnClickListener(v -> { Ui.click(v); if (host != null && engine.current() != null) host.trackMenu(engine.current()); });
        head.addView(more, new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(40)));

        wave = new WaveSeekBar(c);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(64));
        wl.topMargin = Ui.dp(8); wl.rightMargin = Ui.dp(6);
        box.addView(wave, wl);
        wave.listener = new WaveSeekBar.OnSeek() {
            @Override public void onSeek(long ms) { engine.seek(ms); }
            @Override public void onScrub(boolean active, long ms) { scrubbing = active; scrubMs = ms; lastSec = -1; }
        };

        LinearLayout times = new LinearLayout(c);
        times.setOrientation(LinearLayout.HORIZONTAL);
        times.setPadding(0, 0, Ui.dp(6), 0);
        box.addView(times);
        elapsed = Ui.line(c, "0:00", 12, Ui.TEXT2, Ui.medium());
        elapsed.setFontFeatureSettings("tnum");
        remaining = Ui.line(c, "-0:00", 12, Ui.TEXT2, Ui.medium());
        remaining.setFontFeatureSettings("tnum");
        remaining.setGravity(Gravity.END);
        times.addView(elapsed, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        times.addView(remaining, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout controls = new LinearLayout(c);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ctl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(96));
        ctl.rightMargin = Ui.dp(6);
        box.addView(controls, ctl);
        shuffle = Ui.icon(c, R.drawable.ic_shuffle, 48, 12, Ui.WHITE);
        shuffle.setOnClickListener(v -> { Ui.click(v); engine.toggleShuffle(); });
        ImageView prev = Ui.icon(c, R.drawable.ic_prev, 60, 12, Ui.WHITE);
        prev.setContentDescription("Предыдущий");
        prev.setOnClickListener(v -> { Ui.click(v); pendingDir = -1; engine.prev(); });
        pp = new PlayPauseView(c, true);
        pp.setOnClickListener(v -> { Ui.confirm(v); engine.toggle(); });
        ImageView next = Ui.icon(c, R.drawable.ic_next, 60, 12, Ui.WHITE);
        next.setContentDescription("Следующий");
        next.setOnClickListener(v -> { Ui.click(v); pendingDir = 1; engine.next(); });
        repeat = Ui.icon(c, R.drawable.ic_repeat, 48, 12, Ui.WHITE);
        repeat.setOnClickListener(v -> { Ui.click(v); engine.cycleRepeat(); });
        controls.addView(shuffle, ctrl(48, 1f));
        controls.addView(prev, ctrl(60, 1f));
        controls.addView(pp, ctrl(96, 1.3f));
        controls.addView(next, ctrl(60, 1f));
        controls.addView(repeat, ctrl(48, 1f));

        taps = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (!downOnCover) return false;
                Ui.confirm(NowPlayingView.this);
                scaleLock = android.os.SystemClock.uptimeMillis() + 600;
                engine.toggle();
                cover.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).withEndAction(() ->
                    cover.animate().scaleX(1f).scaleY(1f).setDuration(380).setInterpolator(new android.view.animation.OvershootInterpolator(2.5f)).start()).start();
                return true;
            }
        });
    }

    private LinearLayout.LayoutParams ctrl(int sizeDp, float weight) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, Ui.dp(sizeDp), weight);
        l.gravity = Gravity.CENTER;
        return l;
    }

    void setInsets(int top, int bottom) { root.setPadding(0, top, 0, bottom + Ui.dp(10)); }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        engine.addListener(this);
        pulse.addFrame(this);
        Playlists.get(getContext()).addListener(this);
        AudioFx.get(getContext()).addListener(this);
        updateHeart();
        onFxChanged();
        bind(engine.current(), false);
        onStateChanged();
    }

    @Override protected void onDetachedFromWindow() {
        engine.removeListener(this);
        pulse.removeFrame(this);
        Playlists.get(getContext()).removeListener(this);
        AudioFx.get(getContext()).removeListener(this);
        super.onDetachedFromWindow();
    }

    @Override public void onTrackChanged(Library.Track t) { bind(t, true); updateHeart(); }
    @Override public void onPlaylistsChanged() { updateHeart(); }
    @Override public void onFxChanged() {
        boolean on = AudioFx.get(getContext()).isEnabled();
        eqBtn.setAlpha(on ? 1f : 0.6f);
        eqBtn.setBackground(on ? Ui.roundStroke(0x26FFFFFF, 22, 0x40FFFFFF) : Ui.rippleOval());
    }

    private void updateHeart() {
        boolean fav = Playlists.get(getContext()).isFavorite(engine.current());
        heart.setImageResource(fav ? R.drawable.ic_heart : R.drawable.ic_heart_outline);
        heart.setImageTintList(android.content.res.ColorStateList.valueOf(fav ? 0xFFFF5C8A : Ui.WHITE));
        heart.setContentDescription(fav ? "Убрать из любимых" : "В любимые");
    }

    @Override public void onStateChanged() {
        pp.setPlaying(engine.isPlaying(), isShown());
        boolean sh = engine.isShuffle(); int rp = engine.repeatMode();
        shuffle.setImageResource(sh ? R.drawable.ic_shuffle_on : R.drawable.ic_shuffle);
        shuffle.setAlpha(sh ? 1f : 0.55f);
        shuffle.setContentDescription(sh ? "Перемешивание включено" : "Перемешивание выключено");
        repeat.setImageResource(rp == Engine.REPEAT_ONE ? R.drawable.ic_repeat_one : rp == Engine.REPEAT_ALL ? R.drawable.ic_repeat_on : R.drawable.ic_repeat);
        repeat.setAlpha(rp == Engine.REPEAT_OFF ? 0.55f : 1f);
        repeat.setContentDescription(rp == Engine.REPEAT_ONE ? "Повтор трека" : rp == Engine.REPEAT_ALL ? "Повтор очереди" : "Повтор выключен");
        lastSec = -1;
    }

    private void bind(Library.Track t, boolean animate) {
        long id = t == null ? -1 : t.id;
        if (id == boundId && animate) return;
        boundId = id;
        title.setText(t == null ? "Ничего не играет" : t.title);
        artist.setText(t == null ? "Выберите трек в библиотеке" : t.artist);
        albumLabel.setText(t == null ? "" : t.album);
        lastSec = -1;
        int dir = pendingDir; pendingDir = 0;
        Art.load(getContext(), t, 720, (b, real) -> {
            if (boundId != id) return;
            setCover(b, animate && isShown() ? (dir == 0 ? 1 : dir) : 0);
        });
    }

    private void setCover(Bitmap b, int dir) {
        if (dir == 0) {
            cover.setImageBitmap(b); glow.setImageBitmap(Art.glow(b));
            cover.setTranslationX(0); glow.setTranslationX(0); cover.setAlpha(1f); cover.setRotationY(0);
            return;
        }
        float w = getWidth();
        cover.animate().cancel();
        float startX = cover.getTranslationX();
        boolean alreadyOut = Math.abs(startX) > w * 0.6f;
        Bitmap halo = Art.glow(b);
        Runnable in = () -> {
            cover.setImageBitmap(b); glow.setImageBitmap(halo);
            cover.setTranslationX(dir * w * 0.7f); glow.setTranslationX(dir * w * 0.7f);
            cover.setRotationY(-dir * 12f); cover.setAlpha(0f);
            cover.animate().translationX(0).rotationY(0).alpha(1f).setDuration(460).setInterpolator(Ui.EASE)
                .setUpdateListener(a -> glow.setTranslationX(cover.getTranslationX())).start();
        };
        if (alreadyOut) { in.run(); return; }
        cover.animate().translationX(-dir * w * 0.7f).rotationY(dir * 12f).alpha(0f).setDuration(180).setInterpolator(Ui.EASE_IN_OUT)
            .setUpdateListener(a -> glow.setTranslationX(cover.getTranslationX())).withEndAction(in).start();
    }

    @Override public void onFrame() {
        if (!isShown() || openness <= 0.01f) return;
        long dur = Math.max(1, engine.duration());
        long pos = scrubbing ? scrubMs : pulse.position;
        long sec = pos / 1000;
        if (sec != lastSec) {
            lastSec = sec;
            elapsed.setText(Library.time(pos));
            remaining.setText("-" + Library.time(Math.max(0, dur - pos)));
        }
        // background no longer "breathes" with the music: the cover and its halo stay still
    }

    // ---- gestures: drag down to close, swipe the cover to skip, double tap to pause ----------

    private boolean inCover(float x, float y) {
        int[] a = new int[2], b = new int[2];
        cover.getLocationInWindow(a); getLocationInWindow(b);
        float cx = x + b[0], cy = y + b[1];
        return cx >= a[0] && cx <= a[0] + cover.getWidth() && cy >= a[1] && cy <= a[1] + cover.getHeight();
    }

    private boolean inCard(float y) { return y >= card.getTop() + root.getTop(); }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) downOnCover = inCover(e.getX(), e.getY());
        if (downOnCover) taps.onTouchEvent(e);
        return super.dispatchTouchEvent(e);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX(); downY = e.getRawY(); mode = 0; track(e, true); return false;
            case MotionEvent.ACTION_MOVE: {
                track(e, false);
                float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                if (dy > slop && dy > Math.abs(dx) * 1.2f) { mode = 1; return true; }
                if (downOnCover && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) { mode = 2; return true; }
                return false;
            }
            default: return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        track(e, e.getActionMasked() == MotionEvent.ACTION_DOWN);
        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX = e.getRawX(); downY = e.getRawY(); mode = 0; return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == 0) {
                    if (dy > slop && dy > Math.abs(dx)) mode = 1;
                    else if (downOnCover && Math.abs(dx) > slop) mode = 2;
                }
                if (mode == 1 && host != null) host.dragSheet(Math.max(0, dy));
                if (mode == 2) {
                    cover.setTranslationX(dx);
                    glow.setTranslationX(dx);
                    cover.setRotationY(-dx / getWidth() * 18f);
                    cover.setAlpha(1f - Math.min(0.6f, Math.abs(dx) / getWidth()));
                }
                return true;
            case MotionEvent.ACTION_UP: {
                vt.computeCurrentVelocity(1000);
                if (mode == 1 && host != null) host.releaseSheet(vt.getYVelocity());
                if (mode == 2) {
                    float vx = vt.getXVelocity();
                    if (Math.abs(dx) > getWidth() * 0.28f || Math.abs(vx) > Ui.dpf(700)) {
                        int dir = dx < 0 ? 1 : -1;
                        pendingDir = dir;
                        Ui.click(this);
                        float w = getWidth();
                        cover.animate().translationX(-dir * w).alpha(0f).setDuration(160)
                            .setUpdateListener(a -> glow.setTranslationX(cover.getTranslationX())).start();
                        if (dir > 0) engine.next(); else engine.prev();
                        if (engine.current() == null || engine.current().id == boundId) { pendingDir = 0; springCover(); }
                    } else springCover();
                }
                mode = 0;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                if (mode == 1 && host != null) host.releaseSheet(0);
                if (mode == 2) springCover();
                mode = 0;
                return true;
            default: return true;
        }
    }

    private void springCover() {
        cover.animate().translationX(0).rotationY(0).alpha(1f).setDuration(380).setInterpolator(new android.view.animation.OvershootInterpolator(1.2f))
            .setUpdateListener(a -> glow.setTranslationX(cover.getTranslationX())).start();
    }

    private void track(MotionEvent e, boolean reset) {
        if (reset && vt != null) { vt.recycle(); vt = null; }
        if (vt == null) vt = VelocityTracker.obtain();
        MotionEvent ev = MotionEvent.obtain(e);
        ev.setLocation(e.getRawX(), e.getRawY());
        vt.addMovement(ev);
        ev.recycle();
    }

    View coverView() { return cover; }
}
