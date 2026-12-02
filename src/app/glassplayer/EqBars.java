package app.glassplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Tiny "now playing" equaliser driven by the real loudness/bass of the current track. */
final class EqBars extends View {
    private final Pulse pulse;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float[] h = new float[4];

    EqBars(Context c) { super(c); pulse = Pulse.get(c); p.setColor(0xFFFFFFFF); }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); pulse.attach(this); }
    @Override protected void onDetachedFromWindow() { pulse.detach(this); super.onDetachedFromWindow(); }

    @Override protected void onDraw(Canvas c) {
        int n = h.length;
        float w = getWidth(), ht = getHeight();
        float bw = w / (n * 1.7f), gap = (w - n * bw) / (n - 1);
        float t = pulse.time;
        for (int i = 0; i < n; i++) {
            float target;
            if (pulse.playing) {
                float wob = 0.5f + 0.5f * (float) Math.sin(t * (7.0 + i * 2.3) + i * 1.7);
                float src = i == 0 ? pulse.bass : i == n - 1 ? pulse.level * 0.8f : (pulse.level + pulse.bass) * 0.5f;
                target = 0.18f + 0.82f * Ui.clamp(src * (0.55f + 0.6f * wob) + pulse.beat * 0.25f, 0, 1);
            } else target = 0.2f + 0.12f * (i % 2);
            if (Math.abs(target - h[i]) > 0.01f && !pulse.playing) postInvalidateOnAnimation();
            h[i] += (target - h[i]) * 0.35f;
            float bh = Math.max(bw, h[i] * ht);
            float x = i * (bw + gap);
            r.set(x, ht - bh, x + bw, ht);
            c.drawRoundRect(r, bw / 2, bw / 2, p);
        }
    }
}
