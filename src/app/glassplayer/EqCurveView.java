package app.glassplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * Interactive 10-band EQ curve: a smooth spline through draggable knobs. Dragging sideways
 * "paints" across bands, so you can draw the whole curve in one stroke.
 */
final class EqCurveView extends View implements AudioFx.Listener {
    private final AudioFx fx;
    private final Pulse pulse;
    private final float[] shown = new float[AudioFx.BANDS];
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG), zero = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG), bubble = new Paint(Paint.ANTI_ALIAS_FLAG), bubbleText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curve = new Path(), area = new Path();
    private final RectF r = new RectF();
    private int active = -1;
    private float activeAnim;
    private int lastTick = Integer.MIN_VALUE;
    private boolean first = true;

    EqCurveView(Context c) {
        super(c);
        fx = AudioFx.get(c);
        pulse = Pulse.get(c);
        grid.setColor(0x14FFFFFF); grid.setStrokeWidth(Math.max(1f, Ui.dpf(1)));
        zero.setColor(0x38FFFFFF); zero.setStrokeWidth(Math.max(1f, Ui.dpf(1)));
        zero.setPathEffect(new android.graphics.DashPathEffect(new float[]{Ui.dpf(4), Ui.dpf(4)}, 0));
        label.setColor(Ui.TEXT3); label.setTextSize(Ui.dpf(11)); label.setTypeface(Ui.medium());
        stroke.setStyle(Paint.Style.STROKE); stroke.setStrokeWidth(Ui.dpf(3)); stroke.setStrokeCap(Paint.Cap.ROUND);
        knob.setColor(0xFFFFFFFF);
        bubble.setColor(0xF2FFFFFF);
        bubbleText.setColor(0xFF14141C); bubbleText.setTextSize(Ui.dpf(12)); bubbleText.setTypeface(Ui.semi());
        bubbleText.setTextAlign(Paint.Align.CENTER);
        setContentDescription("Кривая эквалайзера, 10 полос");
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); fx.addListener(this); }
    @Override protected void onDetachedFromWindow() { fx.removeListener(this); super.onDetachedFromWindow(); }
    @Override public void onFxChanged() { invalidate(); }

    private float left() { return Ui.dpf(36); }
    private float right() { return getWidth() - Ui.dpf(14); }
    private float top() { return Ui.dpf(30); }
    private float bottom() { return getHeight() - Ui.dpf(26); }
    private float x(int i) { return left() + (right() - left()) * i / (AudioFx.BANDS - 1f); }
    private float y(float db) { return top() + (bottom() - top()) * (1f - (db + AudioFx.MAX_DB) / (2f * AudioFx.MAX_DB)); }
    private float db(float y) { return (1f - (y - top()) / (bottom() - top())) * 2f * AudioFx.MAX_DB - AudioFx.MAX_DB; }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth();
        if (w == 0) return;
        boolean moving = false;
        for (int i = 0; i < shown.length; i++) {
            float t = fx.effective(i);
            if (first) shown[i] = t;
            float d = t - shown[i];
            if (Math.abs(d) > 0.02f) { shown[i] += d * (active >= 0 ? 0.55f : 0.22f); moving = true; } else shown[i] = t;
        }
        first = false;
        activeAnim += ((active >= 0 ? 1f : 0f) - activeAnim) * 0.3f;
        if (Math.abs(activeAnim - (active >= 0 ? 1f : 0f)) > 0.01f) moving = true;

        float alpha = fx.isEnabled() ? 1f : 0.45f;
        int[] p = pulse.palette;
        int c1 = Ui.lerpColor(p[0], 0xFFFFFFFF, 0.25f), c2 = Ui.lerpColor(p[1], 0xFFFFFFFF, 0.25f);

        // grid + dB labels
        for (int dbv = -12; dbv <= 12; dbv += 6) {
            float yy = y(dbv);
            if (dbv == 0) c.drawLine(left(), yy, right(), yy, zero); else c.drawLine(left(), yy, right(), yy, grid);
            if (dbv % 12 == 0) {
                String s = dbv > 0 ? "+" + dbv : dbv == 0 ? "0" : "−" + (-dbv);
                c.drawText(s, Ui.dpf(4), yy + Ui.dpf(4), label);
            }
        }
        for (int i = 0; i < AudioFx.BANDS; i++) {
            float xx = x(i);
            c.drawLine(xx, top(), xx, bottom(), grid);
            float tw = label.measureText(AudioFx.LABEL[i]);
            label.setAlpha(i == active ? 255 : 150);
            c.drawText(AudioFx.LABEL[i], xx - tw / 2, getHeight() - Ui.dpf(6), label);
            label.setAlpha(255);
        }

        // smooth curve (Catmull-Rom → cubic Bézier)
        curve.reset();
        int n = AudioFx.BANDS;
        curve.moveTo(x(0), y(shown[0]));
        for (int i = 0; i < n - 1; i++) {
            float x0 = x(Math.max(0, i - 1)), y0 = y(shown[Math.max(0, i - 1)]);
            float x1 = x(i), y1 = y(shown[i]);
            float x2 = x(i + 1), y2 = y(shown[i + 1]);
            float x3 = x(Math.min(n - 1, i + 2)), y3 = y(shown[Math.min(n - 1, i + 2)]);
            curve.cubicTo(x1 + (x2 - x0) / 6f, y1 + (y2 - y0) / 6f, x2 - (x3 - x1) / 6f, y2 - (y3 - y1) / 6f, x2, y2);
        }
        area.set(curve);
        float zy = y(0);
        area.lineTo(x(n - 1), zy);
        area.lineTo(x(0), zy);
        area.close();
        fill.setShader(new LinearGradient(0, top(), 0, bottom(),
            new int[]{Art.withAlpha(c1, 0.55f * alpha), Art.withAlpha(c1, 0.06f * alpha), Art.withAlpha(c2, 0.06f * alpha), Art.withAlpha(c2, 0.5f * alpha)},
            new float[]{0f, 0.5f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(area, fill);
        stroke.setShader(new LinearGradient(left(), 0, right(), 0, Art.withAlpha(c1, alpha), Art.withAlpha(0xFFFFFFFF, alpha), Shader.TileMode.CLAMP));
        c.drawPath(curve, stroke);

        // knobs
        for (int i = 0; i < n; i++) {
            float xx = x(i), yy = y(shown[i]);
            boolean act = i == active;
            float rad = Ui.dpf(6) + (act ? Ui.dpf(4) * activeAnim : 0);
            if (act) {
                glow.setShader(new RadialGradient(xx, yy, rad * 3.2f, new int[]{Art.withAlpha(c1, 0.7f), Art.withAlpha(c1, 0f)}, null, Shader.TileMode.CLAMP));
                c.drawCircle(xx, yy, rad * 3.2f, glow);
            }
            knob.setAlpha((int) (255 * alpha));
            c.drawCircle(xx, yy, rad, knob);
        }

        // value bubble
        if (active >= 0 && activeAnim > 0.05f) {
            float v = fx.effective(active);
            String s = (v > 0.04f ? "+" : v < -0.04f ? "−" : "") + String.format(Locale.ROOT, "%.1f", Math.abs(v)).replace('.', ',') + " дБ";
            float tw = bubbleText.measureText(s) + Ui.dpf(16), th = Ui.dpf(22);
            float bx = Ui.clamp(x(active), left() + tw / 2, right() - tw / 2);
            float by = Math.max(Ui.dpf(2), y(shown[active]) - Ui.dpf(18) - th);
            bubble.setAlpha((int) (242 * activeAnim)); bubbleText.setAlpha((int) (255 * activeAnim));
            r.set(bx - tw / 2, by, bx + tw / 2, by + th);
            c.drawRoundRect(r, th / 2, th / 2, bubble);
            c.drawText(s, bx, by + th / 2 + Ui.dpf(4.2f), bubbleText);
        }
        if (moving) postInvalidateOnAnimation();
    }

    private int band(float xx) {
        float step = (right() - left()) / (AudioFx.BANDS - 1f);
        return Math.max(0, Math.min(AudioFx.BANDS - 1, Math.round((xx - left()) / step)));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                Ui.click(this);
                // fall through
            case MotionEvent.ACTION_MOVE: {
                int b = band(e.getX());
                if (b != active) { active = b; lastTick = Integer.MIN_VALUE; }
                float v = Math.round(Ui.clamp(db(e.getY()), -AudioFx.MAX_DB, AudioFx.MAX_DB) * 2f) / 2f;
                int whole = Math.round(v);
                if (lastTick != Integer.MIN_VALUE && whole != lastTick) Ui.tick(this);
                lastTick = whole;
                if (Math.abs(fx.effective(b) - v) > 0.01f) fx.setEffective(b, v);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                active = -1;
                invalidate();
                return true;
            default: return true;
        }
    }
}
