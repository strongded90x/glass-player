package app.glassplayer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.CornerPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Play ⇄ pause icon that morphs between shapes, optionally on a glowing white disc. */
final class PlayPauseView extends View {
    // vertex sets (unit box): left quad then right quad, TL TR BR BL
    private static final float[] PAUSE = {0.30f, 0.27f, 0.44f, 0.27f, 0.44f, 0.73f, 0.30f, 0.73f,
                                          0.56f, 0.27f, 0.70f, 0.27f, 0.70f, 0.73f, 0.56f, 0.73f};
    private static final float[] PLAY = {0.34f, 0.24f, 0.56f, 0.36f, 0.56f, 0.64f, 0.34f, 0.76f,
                                         0.56f, 0.36f, 0.79f, 0.50f, 0.79f, 0.50f, 0.56f, 0.64f};
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final boolean filled;
    private float t = 1f;          // 1 = play shape, 0 = pause shape
    private boolean playing;
    private ValueAnimator anim;
    private final Pulse pulse;

    PlayPauseView(Context c, boolean filled) {
        super(c);
        this.filled = filled;
        pulse = Pulse.get(c);
        icon.setColor(filled ? 0xFF14141C : 0xFFFFFFFF);
        icon.setStyle(Paint.Style.FILL_AND_STROKE);
        icon.setStrokeJoin(Paint.Join.ROUND);
        disc.setColor(0xFFFFFFFF);
        setClickable(true);
        setFocusable(true);
        setContentDescription("Играть");
        if (!filled) setBackground(Ui.rippleOval());
        Ui.pressScale(this);
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (filled) pulse.attachPalette(this); }
    @Override protected void onDetachedFromWindow() { pulse.detach(this); super.onDetachedFromWindow(); }

    void setPlaying(boolean p, boolean animate) {
        if (p == playing && anim == null) { t = p ? 0f : 1f; invalidate(); return; }
        playing = p;
        setContentDescription(p ? "Пауза" : "Играть");
        float to = p ? 0f : 1f;
        if (anim != null) anim.cancel();
        if (!animate) { t = to; invalidate(); return; }
        anim = ValueAnimator.ofFloat(t, to);
        anim.setDuration(260);
        anim.setInterpolator(Ui.EASE);
        anim.addUpdateListener(a -> { t = (float) a.getAnimatedValue(); invalidate(); });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { anim = null; }
        });
        anim.start();
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float s = Math.min(w, h);
        float ox = (w - s) / 2f, oy = (h - s) / 2f;
        if (filled) {
            float r = s / 2f;
            int g = pulse.palette[0];
            float bloom = 0.95f;
            glow.setShader(new RadialGradient(w / 2f, h / 2f, r * 1.0f * bloom + 1, new int[]{Art.withAlpha(g, 0.55f), Art.withAlpha(g, 0f)}, null, Shader.TileMode.CLAMP));
            c.drawCircle(w / 2f, h / 2f, r * bloom, glow);
            c.drawCircle(w / 2f, h / 2f, r * 0.80f, disc);
            s *= 0.80f; ox = (w - s) / 2f; oy = (h - s) / 2f;
        }
        float inner = filled ? 0.62f : 0.72f;
        float is = s * inner, ix = ox + (s - is) / 2f, iy = oy + (s - is) / 2f;
        icon.setPathEffect(new CornerPathEffect(is * 0.05f));
        icon.setStrokeWidth(is * 0.03f);
        path.reset();
        for (int q = 0; q < 2; q++) {
            for (int v = 0; v < 4; v++) {
                int k = q * 8 + v * 2;
                float x = PAUSE[k] + (PLAY[k] - PAUSE[k]) * t;
                float y = PAUSE[k + 1] + (PLAY[k + 1] - PAUSE[k + 1]) * t;
                if (v == 0) path.moveTo(ix + x * is, iy + y * is); else path.lineTo(ix + x * is, iy + y * is);
            }
            path.close();
        }
        c.drawPath(path, icon);
    }
}
