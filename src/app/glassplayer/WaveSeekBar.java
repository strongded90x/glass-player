package app.glassplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

/**
 * Seek bar drawn as the track's real loudness waveform (from {@link Analyzer}). Bars grow in as the
 * analysis arrives, the played part glows in the cover colours, bars near the play head dance
 * with the current loudness, and dragging scrubs with a time bubble and haptic ticks.
 */
final class WaveSeekBar extends View {
    interface OnSeek { void onSeek(long ms); void onScrub(boolean active, long ms); }

    private final Pulse pulse;
    private final Paint played = new Paint(Paint.ANTI_ALIAS_FLAG), rest = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint head = new Paint(Paint.ANTI_ALIAS_FLAG), bubble = new Paint(Paint.ANTI_ALIAS_FLAG), bubbleText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float[] target = new float[0], shown = new float[0];
    private long envId = -1; private float envProgress = -1; private long lastBars;
    private boolean scrubbing; private float scrubX; private int lastTickBar = -1;
    private float scrubAnim;
    OnSeek listener;

    WaveSeekBar(Context c) {
        super(c);
        pulse = Pulse.get(c);
        rest.setColor(0x38FFFFFF);
        head.setColor(0xFFFFFFFF);
        bubble.setColor(0xF2FFFFFF);
        bubbleText.setColor(0xFF14141C);
        bubbleText.setTextSize(Ui.dpf(12));
        bubbleText.setTypeface(Ui.semi());
        bubbleText.setTextAlign(Paint.Align.CENTER);
        setClickable(true);
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); pulse.attach(this); pulse.attachPalette(this); }
    @Override protected void onDetachedFromWindow() { pulse.detach(this); super.onDetachedFromWindow(); }

    private int barCount() { return Math.max(16, (int) ((getWidth() + Ui.dpf(2.6f)) / (Ui.dpf(3.2f) + Ui.dpf(2.6f)))); }

    private void refreshBars() {
        int n = barCount();
        if (target.length != n) { target = new float[n]; shown = new float[n]; envId = -2; }
        Analyzer.Envelope env = pulse.envelope();
        long now = System.currentTimeMillis();
        if (env == null) { java.util.Arrays.fill(target, -1); envId = -1; return; }
        if (env.trackId != envId) {
            envId = env.trackId; envProgress = -1;
            java.util.Arrays.fill(shown, 0f);
        }
        float p = env.progress();
        if (p != envProgress && (now - lastBars > 120 || p >= 1f)) { env.bars(target); envProgress = p; lastBars = now; }
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0) return;
        refreshBars();
        int n = target.length;
        float bw = Ui.dpf(3.2f), gap = (w - n * bw) / Math.max(1, n - 1);
        long dur = Math.max(1, Engine.get(getContext()).duration());
        float prog = scrubbing ? scrubX / w : Math.min(1f, pulse.position / (float) dur);
        int[] p = pulse.palette;
        played.setShader(new LinearGradient(0, 0, w, 0, new int[]{Ui.lerpColor(p[0], 0xFFFFFFFF, 0.25f), Ui.lerpColor(p[1], 0xFFFFFFFF, 0.25f), 0xFFFFFFFF},
            new float[]{0, 0.6f, 1}, Shader.TileMode.CLAMP));
        scrubAnim += ((scrubbing ? 1f : 0f) - scrubAnim) * 0.25f;
        float mid = h * 0.58f, maxH = h * 0.70f, minH = Ui.dpf(2.6f);
        float headX = prog * w;
        for (int i = 0; i < n; i++) {
            float tv = target[i] < 0 ? 0.0f : target[i];
            shown[i] += (tv - shown[i]) * 0.16f;
            float x = i * (bw + gap);
            float d = Math.abs(x + bw / 2 - headX) / Ui.dpf(26);
            float dance = d < 1 ? (1 - d) * (0.25f + 0.9f * pulse.level) * (pulse.playing ? 1 : 0.15f) : 0;
            float bh = Math.max(minH, shown[i] * maxH * (1f + dance * 0.45f) + dance * Ui.dpf(4));
            bh *= 1f + scrubAnim * 0.12f;
            r.set(x, mid - bh * 0.62f, x + bw, mid + bh * 0.38f);
            boolean isPlayed = x + bw / 2 <= headX;
            c.drawRoundRect(r, bw / 2, bw / 2, isPlayed ? played : rest);
        }
        // play head
        boolean settling = Math.abs(scrubAnim - (scrubbing ? 1f : 0f)) > 0.01f;
        for (int i = 0; i < n && !settling; i++) if (Math.abs((target[i] < 0 ? 0 : target[i]) - shown[i]) > 0.01f) settling = true;
        if (settling || (pulse.envelope() != null && pulse.envelope().progress() < 1f)) postInvalidateOnAnimation();
        float hx = Ui.clamp(headX, Ui.dpf(1.5f), w - Ui.dpf(1.5f));
        float hh = maxH * (0.75f + 0.25f * scrubAnim) + Ui.dpf(6);
        head.setAlpha((int) (255 * (0.55f + 0.45f * scrubAnim)));
        r.set(hx - Ui.dpf(1.25f), mid - hh * 0.62f, hx + Ui.dpf(1.25f), mid + hh * 0.38f);
        c.drawRoundRect(r, Ui.dpf(1.25f), Ui.dpf(1.25f), head);
        if (scrubAnim > 0.02f) {
            String t = Library.time((long) (prog * dur));
            float tw = bubbleText.measureText(t) + Ui.dpf(16), th = Ui.dpf(22);
            float bx = Ui.clamp(hx, tw / 2, w - tw / 2);
            float by = mid - hh * 0.62f - Ui.dpf(6) - th;
            bubble.setAlpha((int) (242 * scrubAnim));
            bubbleText.setAlpha((int) (255 * scrubAnim));
            r.set(bx - tw / 2, by, bx + tw / 2, by + th);
            c.drawRoundRect(r, th / 2, th / 2, bubble);
            c.drawText(t, bx, by + th / 2 + Ui.dpf(4.2f), bubbleText);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        invalidate();
        long dur = Math.max(1, Engine.get(getContext()).duration());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                scrubbing = true; scrubX = Ui.clamp(e.getX(), 0, getWidth());
                lastTickBar = -1;
                if (listener != null) listener.onScrub(true, (long) (scrubX / getWidth() * dur));
                Ui.click(this);
                return true;
            case MotionEvent.ACTION_MOVE:
                scrubX = Ui.clamp(e.getX(), 0, getWidth());
                int bar = (int) (scrubX / getWidth() * Math.max(1, target.length));
                if (bar != lastTickBar && bar % 4 == 0) { Ui.tick(this); lastTickBar = bar; }
                if (listener != null) listener.onScrub(true, (long) (scrubX / getWidth() * dur));
                return true;
            case MotionEvent.ACTION_UP:
                scrubX = Ui.clamp(e.getX(), 0, getWidth());
                if (listener != null) { listener.onSeek((long) (scrubX / getWidth() * dur)); listener.onScrub(false, 0); }
                scrubbing = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                scrubbing = false;
                if (listener != null) listener.onScrub(false, 0);
                return true;
            default: return true;
        }
    }
}
