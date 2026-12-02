package app.glassplayer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

/** Minimal horizontal pager: full-width pages, angle-aware drag, fling and snap. */
final class Pager extends ViewGroup {
    interface Listener { void onScroll(float position); void onPage(int page); }

    Listener listener;
    private int page;
    private final int slop;
    private float downX, downY, lastX; private int startScroll;
    private boolean dragging;
    private VelocityTracker vt;
    private ValueAnimator anim;

    Pager(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
    }

    int page() { return page; }

    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        for (int i = 0; i < getChildCount(); i++)
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        setMeasuredDimension(w, h);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).layout(i * w, 0, (i + 1) * w, h);
        if (changed) scrollTo(page * w, 0);
    }

    @Override protected void onScrollChanged(int l, int t, int ol, int ot) {
        super.onScrollChanged(l, t, ol, ot);
        if (listener != null && getWidth() > 0) listener.onScroll(l / (float) getWidth());
    }

    void setPage(int p, boolean animate) {
        p = Math.max(0, Math.min(getChildCount() - 1, p));
        boolean changed = p != page;
        page = p;
        int target = p * getWidth();
        if (anim != null) anim.cancel();
        if (!animate || getWidth() == 0) { scrollTo(target, 0); }
        else {
            anim = ValueAnimator.ofInt(getScrollX(), target);
            anim.setDuration(380);
            anim.setInterpolator(Ui.EASE);
            anim.addUpdateListener(a -> scrollTo((int) a.getAnimatedValue(), 0));
            anim.start();
        }
        if (changed && listener != null) listener.onPage(p);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX(); downY = e.getY(); dragging = false;
                startScroll = getScrollX();
                if (anim != null && anim.isRunning()) { anim.cancel(); dragging = true; }
                track(e);
                break;
            case MotionEvent.ACTION_MOVE:
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (!dragging && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    dragging = true;
                    startScroll = getScrollX();
                    downX = e.getX();
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                track(e);
                break;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                if (dragging) settle(0);
                dragging = false;
                break;
            default: break;
        }
        return dragging;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        track(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: return true;
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) {
                    float dx = e.getX() - downX;
                    if (Math.abs(dx) > slop) { dragging = true; startScroll = getScrollX(); downX = e.getX(); }
                    else return true;
                }
                float dx = e.getX() - downX;
                int max = (getChildCount() - 1) * getWidth();
                float s = startScroll - dx;
                if (s < 0) s = s * 0.3f; else if (s > max) s = max + (s - max) * 0.3f;
                scrollTo((int) s, 0);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                vt.computeCurrentVelocity(1000);
                settle(vt.getXVelocity());
                dragging = false;
                return true;
            }
            case MotionEvent.ACTION_CANCEL: settle(0); dragging = false; return true;
            default: return true;
        }
    }

    private void settle(float vx) {
        int w = Math.max(1, getWidth());
        float pos = getScrollX() / (float) w;
        int target = Math.round(pos);
        if (Math.abs(vx) > Ui.dpf(400)) target = vx < 0 ? (int) Math.ceil(pos) : (int) Math.floor(pos);
        if (vt != null) { vt.recycle(); vt = null; }
        setPage(target, true);
    }

    private void track(MotionEvent e) {
        if (vt == null) vt = VelocityTracker.obtain();
        vt.addMovement(e);
    }

    View pageView(int i) { return getChildAt(i); }
}
