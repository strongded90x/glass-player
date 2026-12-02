package app.glassplayer;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

/** Small toolkit for building the UI in code. */
final class Ui {
    private Ui() {}

    static final int WHITE = 0xFFFFFFFF, TEXT2 = 0xB8FFFFFF, TEXT3 = 0x80FFFFFF, LINE = 0x24FFFFFF;
    static final PathInterpolator EASE = new PathInterpolator(0.2f, 0f, 0f, 1f);       // emphasized decelerate
    static final PathInterpolator EASE_IN_OUT = new PathInterpolator(0.4f, 0f, 0.2f, 1f);

    static float density;
    static int dp(float v) { return Math.round(v * density); }
    static float dpf(float v) { return v * density; }

    static Typeface bold() { return Typeface.create(Typeface.SANS_SERIF, 700, false); }
    static Typeface semi() { return Typeface.create(Typeface.SANS_SERIF, 600, false); }
    static Typeface medium() { return Typeface.create(Typeface.SANS_SERIF, 500, false); }
    static Typeface regular() { return Typeface.create(Typeface.SANS_SERIF, 400, false); }

    static TextView text(Context c, String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        return t;
    }

    static TextView line(Context c, String s, float sp, int color, Typeface tf) {
        TextView t = text(c, s, sp, color, tf);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    static GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dpf(radiusDp));
        return g;
    }

    static GradientDrawable roundStroke(int color, float radiusDp, int stroke) {
        GradientDrawable g = round(color, radiusDp);
        g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    static Drawable ripple(Drawable content, float radiusDp, boolean bounded) {
        Drawable mask = bounded ? round(0xFFFFFFFF, radiusDp) : null;
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask);
    }

    static Drawable rippleOval() { return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null); }

    static ImageView icon(Context c, int res, int sizeDp, int padDp, int tint) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setImageTintList(ColorStateList.valueOf(tint));
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int p = dp(padDp);
        v.setPadding(p, p, p, p);
        v.setBackground(rippleOval());
        v.setClickable(true);
        v.setFocusable(true);
        pressScale(v);
        return v;
    }

    /** Rounded clipping through the outline (hardware, antialiased). */
    static void clipRound(View v, float radiusDp) {
        final float r = dpf(radiusDp);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) { o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r); }
        });
        v.setClipToOutline(true);
    }

    static void clipOval(View v) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) { o.setOval(0, 0, view.getWidth(), view.getHeight()); }
        });
        v.setClipToOutline(true);
    }

    /** Springy press feedback for any clickable view. */
    static void pressScale(View v) {
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).setInterpolator(EASE).start(); break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(320)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(3f)).start(); break;
                default: break;
            }
            return false;
        });
    }

    static void tick(View v) { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); }
    static void click(View v) { v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); }
    static void confirm(View v) { v.performHapticFeedback(HapticFeedbackConstants.CONFIRM); }

    static ColorDrawable clear() { return new ColorDrawable(0); }

    static int lerpColor(int a, int b, float t) { return Art.blend(a, b, t); }

    static float clamp(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }

    static int gravityCenter() { return Gravity.CENTER; }
}
