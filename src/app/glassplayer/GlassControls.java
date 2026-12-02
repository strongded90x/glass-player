package app.glassplayer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

/** Small glass controls: a slider and an on/off switch. */
final class GlassControls {
    private GlassControls() {}

    interface OnValue { void onValue(float v, boolean fromUser); }

    /** Horizontal slider; bipolar sliders fill from the centre. Haptic tick on every whole step. */
    static final class Slider extends View {
        private final float min, max; private final boolean bipolar;
        private float value;
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private int lastStep = Integer.MIN_VALUE;
        private final float stepSize;
        OnValue listener;

        Slider(Context c, float min, float max, float stepSize, boolean bipolar) {
            super(c);
            this.min = min; this.max = max; this.stepSize = stepSize; this.bipolar = bipolar;
            track.setColor(0x2EFFFFFF);
            knob.setColor(0xFFFFFFFF);
            knob.setShadowLayer(Ui.dpf(4), 0, Ui.dpf(1), 0x55000000);
            setLayerType(LAYER_TYPE_NONE, null);
        }

        void setValue(float v) { value = Ui.clamp(v, min, max); invalidate(); }
        float value() { return value; }

        private float pad() { return Ui.dpf(12); }
        private float xOf(float v) { return pad() + (getWidth() - 2 * pad()) * (v - min) / (max - min); }

        @Override protected void onDraw(Canvas c) {
            float cy = getHeight() / 2f, th = Ui.dpf(6);
            r.set(pad(), cy - th / 2, getWidth() - pad(), cy + th / 2);
            c.drawRoundRect(r, th / 2, th / 2, track);
            int[] p = Pulse.get(getContext()).palette;
            fill.setShader(new LinearGradient(pad(), 0, getWidth() - pad(), 0, Ui.lerpColor(p[0], 0xFFFFFFFF, 0.3f), Ui.lerpColor(p[1], 0xFFFFFFFF, 0.3f), Shader.TileMode.CLAMP));
            float from = bipolar ? xOf((min + max) / 2f) : pad(), to = xOf(value);
            r.set(Math.min(from, to), cy - th / 2, Math.max(from, to), cy + th / 2);
            c.drawRoundRect(r, th / 2, th / 2, fill);
            if (bipolar) { Paint m = new Paint(Paint.ANTI_ALIAS_FLAG); m.setColor(0x66FFFFFF); c.drawCircle(from, cy, Ui.dpf(2), m); }
            c.drawCircle(to, cy, Ui.dpf(11), knob);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE || a == MotionEvent.ACTION_UP) {
                float v = min + (max - min) * Ui.clamp((e.getX() - pad()) / (getWidth() - 2 * pad()), 0, 1);
                v = Math.round(v / stepSize) * stepSize;
                int step = Math.round(v / Math.max(stepSize, (max - min) / 20f));
                if (step != lastStep && lastStep != Integer.MIN_VALUE) Ui.tick(this);
                lastStep = step;
                if (v != value) { value = v; invalidate(); if (listener != null) listener.onValue(v, true); }
                if (a == MotionEvent.ACTION_UP) lastStep = Integer.MIN_VALUE;
            }
            return true;
        }
    }

    /** iOS-like glass toggle with a springy knob. */
    static final class Switch extends View {
        private boolean on;
        private float t;
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), knob = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private ValueAnimator anim;
        OnValue listener;

        Switch(Context c) {
            super(c);
            knob.setColor(0xFFFFFFFF);
            knob.setShadowLayer(Ui.dpf(3), 0, Ui.dpf(1), 0x66000000);
            edge.setStyle(Paint.Style.STROKE); edge.setStrokeWidth(Math.max(1f, Ui.dpf(1))); edge.setColor(0x40FFFFFF);
            setClickable(true);
            setOnClickListener(v -> { Ui.click(v); setOn(!on, true); if (listener != null) listener.onValue(on ? 1 : 0, true); });
        }

        boolean isOn() { return on; }

        void setOn(boolean v, boolean animate) {
            on = v;
            setContentDescription(v ? "Включён" : "Выключен");
            if (anim != null) anim.cancel();
            if (!animate) { t = v ? 1 : 0; invalidate(); return; }
            anim = ValueAnimator.ofFloat(t, v ? 1 : 0);
            anim.setDuration(320);
            anim.setInterpolator(new android.view.animation.OvershootInterpolator(1.6f));
            anim.addUpdateListener(a -> { t = (float) a.getAnimatedValue(); invalidate(); });
            anim.start();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            r.set(0, 0, w, h);
            int[] p = Pulse.get(getContext()).palette;
            int onColor = Ui.lerpColor(p[0], 0xFFFFFFFF, 0.15f);
            bg.setColor(Ui.lerpColor(0x33FFFFFF, onColor, Ui.clamp(t, 0, 1)));
            c.drawRoundRect(r, h / 2, h / 2, bg);
            r.inset(0.5f, 0.5f);
            c.drawRoundRect(r, h / 2, h / 2, edge);
            float kr = h / 2f - Ui.dpf(3);
            float kx = h / 2f + (w - h) * t;
            c.drawCircle(kx, h / 2f, kr, knob);
        }
    }
}
