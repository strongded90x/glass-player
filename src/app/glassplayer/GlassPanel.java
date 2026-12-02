package app.glassplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.view.View;
import android.view.ViewParent;
import android.widget.FrameLayout;

/**
 * Frosted glass: the host's under-layer, blurred and saturated, clipped to a rounded shape,
 * plus a soft white tint, an inner top highlight and a hairline light border.
 */
class GlassPanel extends FrameLayout {
    private final RenderNode blurNode = new RenderNode("glass");
    private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Outline outline = new Outline();
    private final float[] off = new float[2];
    float[] radii;                 // tl, tr, br, bl
    private float blurPx;
    private int tintTop = 0x24FFFFFF, tintBottom = 0x10FFFFFF;
    private int dark = 0x00000000;
    private int lastW = -1, lastH = -1;
    private GlassHost host;
    private View hostChild;

    GlassPanel(Context c, float radiusDp) {
        super(c);
        float r = Ui.dpf(radiusDp);
        radii = new float[]{r, r, r, r};
        blurPx = Ui.dpf(30);
        setWillNotDraw(false);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1f, Ui.dpf(1f)));
        setClipToOutline(false);
        applyEffect();
    }

    void setCorners(float tl, float tr, float br, float bl) {
        radii = new float[]{Ui.dpf(tl), Ui.dpf(tr), Ui.dpf(br), Ui.dpf(bl)};
        lastW = -1; invalidate();
    }

    void setTint(int top, int bottom) { tintTop = top; tintBottom = bottom; lastW = -1; invalidate(); }
    void setDarken(int argb) { dark = argb; invalidate(); }
    void setBlurDp(float dp) { blurPx = Ui.dpf(dp); applyEffect(); invalidate(); }

    private void applyEffect() {
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(1.55f);
        ColorMatrix bright = new ColorMatrix(new float[]{
            1.06f, 0, 0, 0, 6,
            0, 1.06f, 0, 0, 6,
            0, 0, 1.06f, 0, 6,
            0, 0, 0, 1, 0});
        m.postConcat(bright);
        RenderEffect blur = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP);
        blurNode.setRenderEffect(RenderEffect.createChainEffect(RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(m)), blur));
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        host = null; hostChild = null;
        View v = this;
        ViewParent p = getParent();
        while (p instanceof View) {
            if (p instanceof GlassHost) { host = (GlassHost) p; hostChild = v; break; }
            v = (View) p; p = p.getParent();
        }
        if (host != null) host.register(this);
    }

    @Override protected void onDetachedFromWindow() {
        if (host != null) host.unregister(this);
        super.onDetachedFromWindow();
    }

    View hostChild() { return hostChild; }
    float blurRadiusPx() { return blurPx; }

    private boolean canBlur(Canvas c) {
        return host != null && c.isHardwareAccelerated() && host.isGlass(hostChild) && getWidth() > 0 && getHeight() > 0;
    }

    private void offsetInHost(float[] out) {
        float x = 0, y = 0; View v = this;
        while (v != null && v != host) {
            x += v.getLeft() + v.getTranslationX();
            y += v.getTop() + v.getTranslationY();
            ViewParent p = v.getParent();
            if (!(p instanceof View)) break;
            View pv = (View) p;
            if (pv != host) { x -= pv.getScrollX(); y -= pv.getScrollY(); }
            v = pv;
        }
        out[0] = x; out[1] = y;
    }

    private void layoutPaints(int w, int h) {
        if (w == lastW && h == lastH) return;
        lastW = w; lastH = h;
        rect.set(0, 0, w, h);
        tint.setShader(new LinearGradient(0, 0, 0, h, tintTop, tintBottom, Shader.TileMode.CLAMP));
        stroke.setShader(new LinearGradient(0, 0, w * 0.6f, h, new int[]{0x73FFFFFF, 0x1FFFFFFF, 0x30FFFFFF}, new float[]{0, 0.55f, 1}, Shader.TileMode.CLAMP));
        shine.setShader(new LinearGradient(0, 0, 0, Math.min(h, Ui.dpf(28)), 0x1AFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
    }

    private android.graphics.Path path = new android.graphics.Path();

    private android.graphics.Path shape(float inset) {
        path.reset();
        RectF r = new RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset);
        float[] rr = {radii[0], radii[0], radii[1], radii[1], radii[2], radii[2], radii[3], radii[3]};
        path.addRoundRect(r, rr, android.graphics.Path.Direction.CW);
        return path;
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        layoutPaints(w, h);
        boolean uniform = radii[0] == radii[1] && radii[1] == radii[2] && radii[2] == radii[3];
        if (canBlur(canvas)) {
            offsetInHost(off);
            blurNode.setPosition(0, 0, w, h);
            if (uniform) outline.setRoundRect(0, 0, w, h, radii[0]);
            else outline.setPath(shape(0));
            blurNode.setOutline(outline);
            blurNode.setClipToOutline(true);
            blurNode.setClipToBounds(true);
            RecordingCanvas rc = blurNode.beginRecording(w, h);
            try {
                rc.translate(-off[0], -off[1]);
                rc.drawRenderNode(host.under);
            } finally { blurNode.endRecording(); }
            canvas.drawRenderNode(blurNode);
        }
        canvas.save();
        if (uniform) {
            if (dark != 0) { Paint d = new Paint(Paint.ANTI_ALIAS_FLAG); d.setColor(dark); canvas.drawRoundRect(rect, radii[0], radii[0], d); }
            canvas.drawRoundRect(rect, radii[0], radii[0], tint);
            canvas.drawRoundRect(rect, radii[0], radii[0], shine);
        } else {
            android.graphics.Path p = shape(0);
            if (dark != 0) { Paint d = new Paint(Paint.ANTI_ALIAS_FLAG); d.setColor(dark); canvas.drawPath(p, d); }
            canvas.drawPath(p, tint);
            canvas.drawPath(p, shine);
        }
        canvas.restore();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        float in = stroke.getStrokeWidth() / 2f;
        boolean uniform = radii[0] == radii[1] && radii[1] == radii[2] && radii[2] == radii[3];
        if (uniform) {
            RectF r = new RectF(in, in, getWidth() - in, getHeight() - in);
            canvas.drawRoundRect(r, Math.max(0, radii[0] - in), Math.max(0, radii[0] - in), stroke);
        } else {
            canvas.drawPath(shape(in), stroke);
        }
    }
}
