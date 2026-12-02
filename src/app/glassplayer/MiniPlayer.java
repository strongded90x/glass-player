package app.glassplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Floating glass mini player: tap or swipe up to expand, swipe sideways to skip. */
final class MiniPlayer extends GlassPanel implements Engine.Listener {
    interface Host { void openPlayer(); void dragPlayer(float dy); void releasePlayer(float vy); }

    Host host;
    private final Engine engine;
    private final Pulse pulse;
    private final LinearLayout content;
    private final ImageView cover;
    private final TextView title, artist;
    final PlayPauseView pp;
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final int slop;
    private float downX, downY; private int mode; // 0 none, 1 vertical, 2 horizontal
    private VelocityTracker vt;
    private int pendingDir;
    private long boundId = -1;

    MiniPlayer(Context c) {
        super(c, 26);
        engine = Engine.get(c);
        pulse = Pulse.get(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setTint(0x2EFFFFFF, 0x14FFFFFF);
        setDarken(0x26000000);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(10), 0, Ui.dp(6), 0);
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        content = new LinearLayout(c);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(content, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        cover = new ImageView(c);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Ui.clipRound(cover, 14);
        content.addView(cover, new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48)));

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dp(12); tl.rightMargin = Ui.dp(6);
        content.addView(texts, tl);
        title = Ui.line(c, "Ничего не играет", 15, Ui.WHITE, Ui.semi());
        artist = Ui.line(c, "Выберите трек", 13, Ui.TEXT2, Ui.regular());
        texts.addView(title);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        al.topMargin = Ui.dp(4);
        texts.addView(artist, al);

        pp = new PlayPauseView(c, false);
        pp.setOnClickListener(v -> { Ui.click(v); engine.toggle(); });
        row.addView(pp, new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48)));
        ImageView next = Ui.icon(c, R.drawable.ic_next, 46, 11, Ui.WHITE);
        next.setContentDescription("Следующий трек");
        next.setOnClickListener(v -> { Ui.click(v); pendingDir = 1; engine.next(); });
        row.addView(next, new LinearLayout.LayoutParams(Ui.dp(46), Ui.dp(46)));

        track.setColor(0x26FFFFFF);
        Progress progress = new Progress(c);
        addView(progress, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(14), Gravity.BOTTOM));
        setOnClickListener(v -> { if (host != null) host.openPlayer(); });
        setContentDescription("Открыть плеер");
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        engine.addListener(this);
        bind(engine.current(), false);
        pp.setPlaying(engine.isPlaying(), false);
    }

    @Override protected void onDetachedFromWindow() { engine.removeListener(this); super.onDetachedFromWindow(); }

    @Override public void onTrackChanged(Library.Track t) { bind(t, true); }
    @Override public void onStateChanged() { pp.setPlaying(engine.isPlaying(), true); }

    private void bind(Library.Track t, boolean animate) {
        long id = t == null ? -1 : t.id;
        if (id == boundId && animate) return;
        boundId = id;
        Runnable apply = () -> {
            title.setText(t == null ? "Ничего не играет" : t.title);
            artist.setText(t == null ? "Выберите трек" : t.artist);
            Art.bind(cover, t, 160);
        };
        if (!animate || !isLaidOut()) { apply.run(); return; }
        int dir = pendingDir == 0 ? 1 : pendingDir;
        pendingDir = 0;
        content.animate().cancel();
        content.animate().translationX(-dir * Ui.dpf(40)).alpha(0f).setDuration(120).setInterpolator(Ui.EASE_IN_OUT).withEndAction(() -> {
            apply.run();
            content.setTranslationX(dir * Ui.dpf(40));
            content.animate().translationX(0).alpha(1f).setDuration(320).setInterpolator(Ui.EASE).start();
        }).start();
    }

    /**
     * Progress line lives in its own child view: redrawing it every frame does not touch the
     * panel itself, so the frosted glass behind it is not re-blurred while music plays.
     */
    private final class Progress extends android.view.View {
        Progress(Context c) { super(c); }
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); pulse.attach(this); pulse.attachPalette(this); }
        @Override protected void onDetachedFromWindow() { pulse.detach(this); super.onDetachedFromWindow(); }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float left = Ui.dpf(22), right = w - Ui.dpf(22), y = h - Ui.dpf(5);
            long dur = Math.max(1, engine.duration());
            float p = engine.current() == null ? 0 : Math.min(1f, pulse.position / (float) dur);
            float th = Ui.dpf(2.5f);
            r.set(left, y - th / 2, right, y + th / 2);
            canvas.drawRoundRect(r, th / 2, th / 2, track);
            float x = left + (right - left) * p;
            int[] pal = pulse.palette;
            fill.setShader(new LinearGradient(left, 0, right, 0, Ui.lerpColor(pal[0], 0xFFFFFFFF, 0.3f), Ui.lerpColor(pal[1], 0xFFFFFFFF, 0.3f), Shader.TileMode.CLAMP));
            r.set(left, y - th / 2, Math.max(left + th, x), y + th / 2);
            canvas.drawRoundRect(r, th / 2, th / 2, fill);
            float glowR = Ui.dpf(7);
            dot.setShader(new RadialGradient(x, y, glowR, new int[]{0xCCFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            canvas.drawCircle(x, y, glowR, dot);
        }
    }

    // ---- gestures -----------------------------------------------------------------------------

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX = e.getX(); downY = e.getY(); mode = 0; track(e, true); return false;
            case MotionEvent.ACTION_MOVE:
                track(e, false);
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) { mode = 1; return true; }
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) { mode = 2; return true; }
                return false;
            default: return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        track(e, e.getActionMasked() == MotionEvent.ACTION_DOWN);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX = e.getX(); downY = e.getY(); mode = 0; super.onTouchEvent(e); return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (mode == 0) {
                    if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) mode = 1;
                    else if (Math.abs(dx) > slop) mode = 2;
                    if (mode != 0) { MotionEvent c = MotionEvent.obtain(e); c.setAction(MotionEvent.ACTION_CANCEL); super.onTouchEvent(c); c.recycle(); }
                }
                if (mode == 1 && host != null) host.dragPlayer(dy);
                if (mode == 2) { content.setTranslationX(dx * 0.6f); content.setAlpha(1f - Math.min(0.7f, Math.abs(dx) / getWidth())); }
                if (mode == 0) super.onTouchEvent(e);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                vt.computeCurrentVelocity(1000);
                float dx = e.getX() - downX;
                if (mode == 1 && host != null) host.releasePlayer(vt.getYVelocity());
                else if (mode == 2) {
                    float vx = vt.getXVelocity();
                    if (Math.abs(dx) > getWidth() * 0.25f || Math.abs(vx) > Ui.dpf(600)) {
                        pendingDir = dx < 0 ? 1 : -1;
                        Ui.click(this);
                        if (dx < 0) engine.next(); else engine.prev();
                        if (engine.current() == null || engine.current().id == boundId) springBack();
                    } else springBack();
                } else super.onTouchEvent(e);
                mode = 0;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                if (mode == 1 && host != null) host.releasePlayer(0);
                springBack(); mode = 0; super.onTouchEvent(e);
                return true;
            default: return super.onTouchEvent(e);
        }
    }

    private void springBack() { content.animate().translationX(0).alpha(1f).setDuration(300).setInterpolator(Ui.EASE).start(); }

    private void track(MotionEvent e, boolean reset) {
        if (reset && vt != null) { vt.recycle(); vt = null; }
        if (vt == null) vt = VelocityTracker.obtain();
        MotionEvent ev = MotionEvent.obtain(e);
        ev.setLocation(e.getRawX(), e.getRawY());
        vt.addMovement(ev);
        ev.recycle();
    }
}
