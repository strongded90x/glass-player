package app.glassplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Segmented tabs with a liquid glass pill that follows the pager finger-for-finger. */
final class TabBar extends LinearLayout {
    interface OnTab { void onTab(int i); }

    private final TextView[] labels;
    private float pos;
    private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    OnTab listener;

    TabBar(Context c, String... names) {
        super(c);
        setOrientation(HORIZONTAL);
        setWillNotDraw(false);
        int pad = Ui.dp(4);
        setPadding(pad, pad, pad, pad);
        setBackground(Ui.round(0x1A000000, 18));
        labels = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            TextView t = Ui.line(c, names[i], 14, Ui.WHITE, Ui.semi());
            t.setGravity(Gravity.CENTER);
            t.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            final int idx = i;
            t.setOnClickListener(v -> { Ui.click(v); if (listener != null) listener.onTab(idx); });
            addView(t, new LayoutParams(0, Ui.dp(36), 1f));
            labels[i] = t;
        }
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, Ui.dpf(1)));
        setPosition(0);
    }

    void setPosition(float p) {
        pos = p;
        for (int i = 0; i < labels.length; i++) {
            float d = Math.min(1f, Math.abs(p - i));
            labels[i].setTextColor(Ui.lerpColor(0xFFFFFFFF, 0x8CFFFFFF, d));
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        if (labels.length == 0 || labels[0].getWidth() == 0) return;
        float cw = labels[0].getWidth();
        int i0 = (int) Math.floor(pos), i1 = Math.min(labels.length - 1, i0 + 1);
        float f = pos - i0;
        // stretch while moving between tabs: leading edge runs ahead, trailing edge follows
        float lead = Math.min(1f, f * 1.6f), trail = Math.max(0f, f * 1.6f - 0.6f);
        float left = getPaddingLeft() + (i0 + trail) * cw, right = getPaddingLeft() + (i0 + lead) * cw + cw;
        if (i1 == i0) { left = getPaddingLeft() + i0 * cw; right = left + cw; }
        r.set(left, getPaddingTop(), right, getHeight() - getPaddingBottom());
        float rad = r.height() / 2f;
        pill.setShader(new LinearGradient(0, r.top, 0, r.bottom, 0x40FFFFFF, 0x1FFFFFFF, Shader.TileMode.CLAMP));
        edge.setShader(new LinearGradient(0, r.top, 0, r.bottom, 0x66FFFFFF, 0x14FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, pill);
        r.inset(edge.getStrokeWidth() / 2, edge.getStrokeWidth() / 2);
        c.drawRoundRect(r, rad, rad, edge);
    }
}
