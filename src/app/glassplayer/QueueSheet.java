package app.glassplayer;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.List;

/** Glass bottom sheet with the play queue: tap to jump, × to remove, drag the header down to close. */
final class QueueSheet extends GlassPanel implements Engine.Listener {
    interface Host { void closeQueue(); void dragQueue(float dy); void releaseQueue(float vy); void saveQueue(); }

    Host host;
    private final Engine engine;
    private final TextView sub;
    private final ListView list;
    private final Adapter adapter = new Adapter();
    private float downY; private boolean dragging;
    private android.view.VelocityTracker vt;

    QueueSheet(Context c) {
        super(c, 32);
        engine = Engine.get(c);
        setCorners(32, 32, 0, 0);
        setTint(0x2EFFFFFF, 0x14FFFFFF);
        setDarken(0x8C0C0C16);
        setBlurDp(40);
        setClickable(true);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout header = new LinearLayout(c) {
            @Override public boolean onInterceptTouchEvent(MotionEvent e) { return handleDrag(e, true); }
            @Override public boolean onTouchEvent(MotionEvent e) { return handleDrag(e, false); }
        };
        header.setOrientation(LinearLayout.VERTICAL);
        col.addView(header);
        View handle = new View(c);
        handle.setBackground(Ui.round(0x59FFFFFF, 3));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(5));
        hl.gravity = Gravity.CENTER_HORIZONTAL; hl.topMargin = Ui.dp(10);
        header.addView(handle, hl);
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(22), Ui.dp(10), Ui.dp(12), Ui.dp(10));
        header.addView(row);
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(Ui.line(c, "Очередь", 24, Ui.WHITE, Ui.bold()));
        sub = Ui.line(c, "", 13, Ui.TEXT3, Ui.medium());
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sl.topMargin = Ui.dp(5);
        texts.addView(sub, sl);
        ImageView save = Ui.icon(c, R.drawable.ic_playlist_add, 42, 10, Ui.WHITE);
        save.setContentDescription("Сохранить очередь как плейлист");
        save.setBackground(Ui.roundStroke(0x1AFFFFFF, 21, 0x33FFFFFF));
        save.setOnClickListener(v -> { Ui.click(v); if (host != null) host.saveQueue(); });
        LinearLayout.LayoutParams svl = new LinearLayout.LayoutParams(Ui.dp(42), Ui.dp(42));
        svl.rightMargin = Ui.dp(10);
        row.addView(save, svl);
        ImageView close = Ui.icon(c, R.drawable.ic_close, 42, 10, Ui.WHITE);
        close.setContentDescription("Закрыть очередь");
        close.setBackground(Ui.roundStroke(0x1AFFFFFF, 21, 0x33FFFFFF));
        close.setOnClickListener(v -> { Ui.click(v); if (host != null) host.closeQueue(); });
        row.addView(close, new LinearLayout.LayoutParams(Ui.dp(42), Ui.dp(42)));

        list = new ListView(c);
        list.setDivider(null);
        list.setSelector(Ui.clear());
        list.setCacheColorHint(0);
        list.setVerticalScrollBarEnabled(false);
        list.setClipToPadding(false);
        list.setPadding(Ui.dp(6), 0, Ui.dp(6), Ui.dp(24));
        list.setAdapter(adapter);
        col.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    void setBottomInset(int b) { list.setPadding(Ui.dp(6), 0, Ui.dp(6), b + Ui.dp(16)); }

    private boolean handleDrag(MotionEvent e, boolean intercept) {
        if (vt == null) vt = android.view.VelocityTracker.obtain();
        MotionEvent ev = MotionEvent.obtain(e); ev.setLocation(e.getRawX(), e.getRawY()); vt.addMovement(ev); ev.recycle();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downY = e.getRawY(); dragging = false; return !intercept;
            case MotionEvent.ACTION_MOVE:
                float dy = e.getRawY() - downY;
                if (!dragging && Math.abs(dy) > Ui.dp(6)) dragging = true;
                if (dragging && host != null) host.dragQueue(Math.max(0, dy));
                return dragging;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                vt.computeCurrentVelocity(1000);
                if (dragging && host != null) host.releaseQueue(vt.getYVelocity());
                boolean was = dragging; dragging = false;
                vt.recycle(); vt = null;
                return was;
            default: return dragging;
        }
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); engine.addListener(this); refresh(); }
    @Override protected void onDetachedFromWindow() { engine.removeListener(this); super.onDetachedFromWindow(); }
    @Override public void onQueueChanged() { refresh(); }
    @Override public void onTrackChanged(Library.Track t) { refresh(); }

    void refresh() {
        List<Library.Track> q = engine.queue();
        long total = 0; for (Library.Track t : q) total += t.duration;
        sub.setText(Library.tracksWord(q.size()) + " · " + Library.longTime(total) + (engine.isShuffle() ? " · перемешано" : ""));
        adapter.notifyDataSetChanged();
    }

    void scrollToCurrent() { int i = engine.index(); if (i >= 0) list.setSelectionFromTop(i, Ui.dp(8)); }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return engine.queue().size(); }
        @Override public Object getItem(int i) { return engine.queue().get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            Rows.TrackRow r = v instanceof Rows.TrackRow ? (Rows.TrackRow) v : new Rows.TrackRow(getContext());
            Library.Track t = engine.queue().get(i);
            r.bind(t, -1);
            r.sub.setText(t.artist);
            r.setAlpha(i < engine.index() ? 0.5f : 1f);
            r.more.setImageResource(R.drawable.ic_close);
            r.more.setContentDescription("Убрать из очереди");
            r.more.setOnClickListener(x -> { Ui.click(x); engine.removeAt(i); });
            r.setOnClickListener(x -> { Ui.click(x); engine.jumpTo(i); });
            r.setOnLongClickListener(null);
            return r;
        }
    }
}
