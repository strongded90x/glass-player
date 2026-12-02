package app.glassplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.view.View;
import android.widget.FrameLayout;

import java.util.HashSet;
import java.util.Set;

/**
 * Root that splits its children into "under" layers (backdrop, scrolling content) and "glass"
 * layers (bars, sheets). Under layers are recorded into one RenderNode that glass panels redraw
 * through a blur RenderEffect, which gives real backdrop blur on Android 12+ without copying pixels.
 */
final class GlassHost extends FrameLayout {
    final RenderNode under = new RenderNode("glass-under");
    private final Set<View> glass = new HashSet<>();

    GlassHost(Context c) { super(c); }

    void setGlass(View child, boolean isGlass) {
        Set<View> target = saved != null ? saved : glass;
        boolean changed = isGlass ? target.add(child) : target.remove(child);
        if (changed) { invalidate(); refreshAllGlass(); }
    }

    boolean isGlass(View child) { return glass.contains(child); }

    // ---- event-driven glass refresh -------------------------------------------------------------
    // Nothing redraws the glass every frame any more. A panel is invalidated only when (a) it or one
    // of its ancestors moved/changed (offset into the backdrop changes), or (b) under-content that
    // overlaps it (plus the blur radius) was invalidated — e.g. a list scrolling beneath the header.

    private final java.util.ArrayList<GlassPanel> panels = new java.util.ArrayList<>();
    private final android.graphics.Rect tr = new android.graphics.Rect();
    private final android.graphics.RectF pr = new android.graphics.RectF(), qr = new android.graphics.RectF();
    private boolean refreshing;

    void register(GlassPanel p) { if (!panels.contains(p)) panels.add(p); }
    void unregister(GlassPanel p) { panels.remove(p); }

    @Override public void onDescendantInvalidated(View child, View target) {
        super.onDescendantInvalidated(child, target);
        if (refreshing || panels.isEmpty()) return;
        refreshing = true;
        try {
            boolean underChanged = !glass.contains(child) && child.getVisibility() == VISIBLE && child.getAlpha() > 0.01f;
            boolean haveTargetRect = false;
            for (int i = 0; i < panels.size(); i++) {
                GlassPanel p = panels.get(i);
                if (p == target || isAncestor(target, p)) { p.invalidate(); continue; }
                if (!underChanged || !p.isShown() || !glass.contains(p.hostChild())) continue;
                if (!haveTargetRect) { rectInHost(target, qr); haveTargetRect = true; }
                rectInHost(p, pr);
                float m = p.blurRadiusPx();
                pr.inset(-m, -m);
                if (android.graphics.RectF.intersects(pr, qr)) p.invalidate();
            }
        } finally { refreshing = false; }
    }

    private boolean isAncestor(View maybe, View v) {
        android.view.ViewParent q = v.getParent();
        while (q instanceof View && q != this) { if (q == maybe) return true; q = q.getParent(); }
        return false;
    }

    /** Bounds of a descendant in host coordinates, including translations (ignores scale). */
    void rectInHost(View v, android.graphics.RectF out) {
        float x = 0, y = 0; View cur = v;
        while (cur != null && cur != this) {
            x += cur.getLeft() + cur.getTranslationX();
            y += cur.getTop() + cur.getTranslationY();
            android.view.ViewParent q = cur.getParent();
            if (!(q instanceof View)) break;
            View pv = (View) q;
            if (pv != this) { x -= pv.getScrollX(); y -= pv.getScrollY(); }
            cur = pv;
        }
        out.set(x, y, x + v.getWidth(), y + v.getHeight());
    }

    /** Glass panels must re-sample everything (e.g. a modal sheet appeared). */
    void refreshAllGlass() { for (GlassPanel p : panels) p.invalidate(); }

    private Set<View> saved;

    private final java.util.ArrayList<View> modals = new java.util.ArrayList<>();

    /**
     * Modal layers stack (a sheet can open while the previous one is still animating out): the
     * topmost modal alone is glass, everything else becomes under-content it frosts.
     */
    void pushModal(View v) {
        if (modals.isEmpty()) saved = new HashSet<>(glass);
        modals.remove(v);
        modals.add(v);
        glass.clear();
        glass.add(v);
        invalidate();
        refreshAllGlass();
    }

    void popModal(View v) {
        modals.remove(v);
        glass.clear();
        if (modals.isEmpty()) { if (saved != null) glass.addAll(saved); saved = null; }
        else glass.add(modals.get(modals.size() - 1));
        invalidate();
        refreshAllGlass();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (!canvas.isHardwareAccelerated()) { super.dispatchDraw(canvas); return; }
        int w = getWidth(), h = getHeight();
        long t = getDrawingTime();
        under.setPosition(0, 0, w, h);
        RecordingCanvas rc = under.beginRecording(w, h);
        try {
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                if (!glass.contains(c) && c.getVisibility() == VISIBLE) drawChild(rc, c, t);
            }
        } finally { under.endRecording(); }
        canvas.drawRenderNode(under);
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            if (glass.contains(c) && (c.getVisibility() == VISIBLE || c.getAnimation() != null)) drawChild(canvas, c, t);
        }
    }
}
