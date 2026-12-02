package app.glassplayer;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** List rows and adapters (built in code, recycled by ListView/GridView). */
final class Rows {
    private Rows() {}

    interface Actions {
        void playTracks(List<Library.Track> list, int index, boolean shuffle);
        void more(Library.Track t, long playlistId);
        void openAlbum(Library.Album a);
        void openArtist(Library.Artist a);
        void openPlaylist(Playlists.Playlist p);
        /** Every touch on a playlist drag handle (the host tracks the dragged track itself). */
        boolean dragTouch(View handle, Library.Track t, android.view.MotionEvent e);
    }

    // ---- mixed list: section titles, tracks, album rows, artist rows ------------------------

    static final class Mixed extends BaseAdapter {
        final Context c; final Actions act;
        List<Object> items = new ArrayList<>();
        boolean numbers;      // album detail: show track numbers instead of covers
        long playlistId = -1; // playlist detail: drag handles + "remove from playlist"
        long dragId = -1;     // track currently being dragged (highlighted)
        Mixed(Context c, Actions act) { this.c = c; this.act = act; }

        void set(List<Object> items) { this.items = items; notifyDataSetChanged(); }

        List<Library.Track> tracks() {
            List<Library.Track> out = new ArrayList<>();
            for (Object o : items) if (o instanceof Library.Track) out.add((Library.Track) o);
            return out;
        }

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 5; }
        @Override public int getItemViewType(int i) {
            Object o = items.get(i);
            return o instanceof Library.Track ? 0 : o instanceof Library.Album ? 1 : o instanceof Library.Artist ? 2
                : o instanceof Playlists.Playlist ? 4 : 3;
        }
        @Override public boolean isEnabled(int i) { return getItemViewType(i) != 3; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Object o = items.get(i);
            switch (getItemViewType(i)) {
                case 0: {
                    TrackRow r = v instanceof TrackRow ? (TrackRow) v : new TrackRow(c);
                    Library.Track t = (Library.Track) o;
                    int number = numbers ? (t.trackNo > 0 ? t.trackNo : indexAmongTracks(i) + 1) : -1;
                    r.bind(t, number);
                    r.setOnClickListener(x -> { Ui.click(x); List<Library.Track> all = tracks(); act.playTracks(all, all.indexOf(t), false); });
                    r.more.setOnClickListener(x -> { Ui.click(x); act.more(t, playlistId); });
                    r.setOnLongClickListener(x -> { act.more(t, playlistId); return true; });
                    boolean drag = playlistId >= 0;
                    r.handle.setVisibility(drag ? View.VISIBLE : View.GONE);
                    r.handle.setOnTouchListener(drag ? (hv, ev) -> act.dragTouch(hv, t, ev) : null);
                    boolean dragged = dragId == t.id;
                    r.setBackground(dragged ? Ui.roundStroke(0x26FFFFFF, 18, 0x40FFFFFF) : Ui.ripple(null, 18, true));
                    r.setTranslationZ(dragged ? Ui.dpf(6) : 0);
                    return r;
                }
                case 1: {
                    EntityRow r = v instanceof EntityRow ? (EntityRow) v : new EntityRow(c, false);
                    Library.Album a = (Library.Album) o;
                    r.bind(a.first(), a.title, a.artist + (a.year > 0 ? " · " + a.year : "") + " · " + Library.tracksWord(a.tracks.size()));
                    r.setOnClickListener(x -> { Ui.click(x); act.openAlbum(a); });
                    return r;
                }
                case 2: {
                    EntityRow r = v instanceof EntityRow ? (EntityRow) v : new EntityRow(c, true);
                    Library.Artist a = (Library.Artist) o;
                    r.bind(a.first(), a.name, Library.albumsWord(a.albums.size()) + " · " + Library.tracksWord(a.tracks.size()));
                    r.setOnClickListener(x -> { Ui.click(x); act.openArtist(a); });
                    return r;
                }
                case 4: {
                    EntityRow r = v instanceof EntityRow ? (EntityRow) v : new EntityRow(c, false);
                    Playlists.Playlist pl = (Playlists.Playlist) o;
                    Playlists store = Playlists.get(c);
                    List<Library.Track> ts = store.tracks(pl);
                    r.bindMosaic(ts, pl.isFavorites(), pl.name,
                        (ts.isEmpty() ? "Пусто" : Library.tracksWord(ts.size()) + " · " + Library.longTime(store.totalMs(pl))));
                    r.setOnClickListener(x -> { Ui.click(x); act.openPlaylist(pl); });
                    return r;
                }
                default: {
                    if (o instanceof View) return (View) o;
                    TextView t = v instanceof TextView ? (TextView) v : section(c);
                    t.setText(String.valueOf(o));
                    return t;
                }
            }
        }

        private int indexAmongTracks(int pos) {
            int k = 0;
            for (int i = 0; i < pos; i++) if (items.get(i) instanceof Library.Track) k++;
            return k;
        }
    }

    static TextView section(Context c) {
        TextView t = Ui.line(c, "", 13, Ui.TEXT3, Ui.semi());
        t.setLetterSpacing(0.1f);
        t.setPadding(Ui.dp(20), Ui.dp(18), Ui.dp(20), Ui.dp(8));
        t.setAllCaps(true);
        t.setLayoutParams(new AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, AbsListView.LayoutParams.WRAP_CONTENT));
        return t;
    }

    /** Track row: cover (or number) with live EQ when playing, title, artist · album, duration, ⋮. */
    static final class TrackRow extends LinearLayout {
        final ImageView cover; final TextView number, title, sub, dur; final ImageView more, handle; final EqBars eq; final FrameLayout art;
        final View scrim;

        TrackRow(Context c) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(14), Ui.dp(7), Ui.dp(4), Ui.dp(7));
            setLayoutParams(new AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, Ui.dp(66)));
            setBackground(Ui.ripple(null, 18, true));
            art = new FrameLayout(c);
            addView(art, new LayoutParams(Ui.dp(50), Ui.dp(50)));
            cover = new ImageView(c);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Ui.clipRound(cover, 13);
            art.addView(cover, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            number = Ui.line(c, "", 15, Ui.TEXT2, Ui.semi());
            number.setGravity(Gravity.CENTER);
            number.setFontFeatureSettings("tnum");
            art.addView(number, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            scrim = new View(c);
            scrim.setBackground(Ui.round(0x8C000000, 13));
            art.addView(scrim, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            eq = new EqBars(c);
            FrameLayout.LayoutParams el = new FrameLayout.LayoutParams(Ui.dp(20), Ui.dp(18), Gravity.CENTER);
            art.addView(eq, el);

            LinearLayout texts = new LinearLayout(c);
            texts.setOrientation(VERTICAL);
            LayoutParams tl = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            tl.leftMargin = Ui.dp(14); tl.rightMargin = Ui.dp(8);
            addView(texts, tl);
            title = Ui.line(c, "", 16, Ui.WHITE, Ui.medium());
            sub = Ui.line(c, "", 13, Ui.TEXT3, Ui.regular());
            texts.addView(title);
            LayoutParams sl = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            sl.topMargin = Ui.dp(5);
            texts.addView(sub, sl);
            dur = Ui.line(c, "", 12, Ui.TEXT3, Ui.medium());
            dur.setFontFeatureSettings("tnum");
            addView(dur);
            more = Ui.icon(c, R.drawable.ic_more, 40, 10, 0x99FFFFFF);
            more.setContentDescription("Действия");
            addView(more, new LayoutParams(Ui.dp(40), Ui.dp(40)));
            handle = new ImageView(c);
            handle.setImageResource(R.drawable.ic_drag);
            handle.setImageTintList(ColorStateList.valueOf(0x99FFFFFF));
            handle.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            handle.setContentDescription("Перетащить");
            handle.setVisibility(GONE);
            addView(handle, new LayoutParams(Ui.dp(40), Ui.dp(48)));
        }

        void bind(Library.Track t, int num) {
            Engine e = Engine.get(getContext());
            Library.Track cur = e.current();
            boolean playing = cur != null && cur.id == t.id;
            title.setText(t.title);
            title.setTextColor(playing ? Ui.lerpColor(Pulse.get(getContext()).palette[0], 0xFFFFFFFF, 0.45f) : Ui.WHITE);
            sub.setText(num >= 0 ? t.artist : t.artist + " · " + t.album);
            dur.setText(Library.time(t.duration));
            if (num >= 0) {
                cover.setVisibility(GONE);
                number.setVisibility(playing ? INVISIBLE : VISIBLE);
                number.setText(String.valueOf(num));
                scrim.setVisibility(GONE);
            } else {
                cover.setVisibility(VISIBLE);
                number.setVisibility(GONE);
                Art.bind(cover, t, 160);
                scrim.setVisibility(playing ? VISIBLE : GONE);
            }
            eq.setVisibility(playing ? VISIBLE : GONE);
        }
    }

    /** Album or artist row: cover/avatar, name, subtitle, chevron. */
    static final class EntityRow extends LinearLayout {
        final ImageView img; final TextView title, sub;
        EntityRow(Context c, boolean circle) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(14), Ui.dp(8), Ui.dp(16), Ui.dp(8));
            setLayoutParams(new AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, Ui.dp(76)));
            setBackground(Ui.ripple(null, 18, true));
            img = new ImageView(c);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (circle) Ui.clipOval(img); else Ui.clipRound(img, 14);
            addView(img, new LayoutParams(Ui.dp(58), Ui.dp(58)));
            LinearLayout texts = new LinearLayout(c);
            texts.setOrientation(VERTICAL);
            LayoutParams tl = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            tl.leftMargin = Ui.dp(14);
            addView(texts, tl);
            title = Ui.line(c, "", 16, Ui.WHITE, Ui.semi());
            sub = Ui.line(c, "", 13, Ui.TEXT3, Ui.regular());
            texts.addView(title);
            LayoutParams sl = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            sl.topMargin = Ui.dp(5);
            texts.addView(sub, sl);
            ImageView chev = new ImageView(c);
            chev.setImageResource(R.drawable.ic_back);
            chev.setRotation(180);
            chev.setImageTintList(ColorStateList.valueOf(0x66FFFFFF));
            addView(chev, new LayoutParams(Ui.dp(18), Ui.dp(18)));
        }
        void bind(Library.Track t, String a, String b) { title.setText(a); sub.setText(b); Art.bind(img, t, 160); }

        void bindMosaic(List<Library.Track> ts, boolean fav, String a, String b) {
            title.setText(a); sub.setText(b);
            Object tag = "mosaic" + a + ts.size();
            img.setTag(tag);
            Art.mosaic(getContext(), ts, fav, 160, (bmp, real) -> { if (tag.equals(img.getTag())) img.setImageBitmap(bmp); });
        }
    }

    // ---- album grid ---------------------------------------------------------------------------

    static final class AlbumGrid extends BaseAdapter {
        final Context c; final Actions act; List<Library.Album> items = new ArrayList<>();
        AlbumGrid(Context c, Actions act) { this.c = c; this.act = act; }
        void set(List<Library.Album> a) { items = a; notifyDataSetChanged(); }
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return items.get(i).id; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            AlbumCard card = v instanceof AlbumCard ? (AlbumCard) v : new AlbumCard(c);
            Library.Album a = items.get(i);
            card.title.setText(a.title);
            card.sub.setText(a.artist);
            Art.bind(card.img, a.first(), 360);
            Library.Track cur = Engine.get(c).current();
            card.playing.setVisibility(cur != null && cur.albumId == a.id ? View.VISIBLE : View.GONE);
            card.setOnClickListener(x -> { Ui.click(x); act.openAlbum(a); });
            card.play.setOnClickListener(x -> { Ui.click(x); act.playTracks(a.tracks, 0, false); });
            return card;
        }
    }

    static final class AlbumCard extends LinearLayout {
        final ImageView img; final TextView title, sub; final ImageView play; final View playing;
        AlbumCard(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(10));
            setBackground(Ui.ripple(null, 24, true));
            FrameLayout box = new FrameLayout(c) {
                @Override protected void onMeasure(int ws, int hs) { super.onMeasure(ws, ws); }
            };
            addView(box, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            img = new ImageView(c);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Ui.clipRound(img, 22);
            box.addView(img, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            View frame = new View(c);
            GradientDrawable fr = Ui.roundStroke(0, 22, 0x2EFFFFFF);
            frame.setBackground(fr);
            box.addView(frame, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            play = new ImageView(c);
            play.setImageResource(R.drawable.ic_play);
            play.setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
            int p = Ui.dp(9);
            play.setPadding(p, p, p, p);
            play.setBackground(Ui.roundStroke(0x59000000, 20, 0x40FFFFFF));
            play.setContentDescription("Слушать альбом");
            Ui.pressScale(play);
            FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(Ui.dp(40), Ui.dp(40), Gravity.END | Gravity.BOTTOM);
            pl.rightMargin = pl.bottomMargin = Ui.dp(10);
            box.addView(play, pl);
            EqBars eq = new EqBars(c);
            FrameLayout eqBox = new FrameLayout(c);
            eqBox.setBackground(Ui.roundStroke(0x59000000, 14, 0x40FFFFFF));
            eqBox.addView(eq, new FrameLayout.LayoutParams(Ui.dp(16), Ui.dp(14), Gravity.CENTER));
            FrameLayout.LayoutParams ql = new FrameLayout.LayoutParams(Ui.dp(32), Ui.dp(28), Gravity.START | Gravity.TOP);
            ql.leftMargin = ql.topMargin = Ui.dp(10);
            box.addView(eqBox, ql);
            playing = eqBox;
            title = Ui.line(c, "", 15, Ui.WHITE, Ui.semi());
            LayoutParams tl = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            tl.topMargin = Ui.dp(10); tl.leftMargin = Ui.dp(4);
            addView(title, tl);
            sub = Ui.line(c, "", 13, Ui.TEXT3, Ui.regular());
            LayoutParams sl = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            sl.topMargin = Ui.dp(4); sl.leftMargin = Ui.dp(4);
            addView(sub, sl);
        }
    }

    // ---- glass pill buttons -------------------------------------------------------------------

    static TextView pill(Context c, int icon, String label, boolean primary, View.OnClickListener l) {
        TextView t = Ui.line(c, label, 15, primary ? 0xFF14141C : Ui.WHITE, Ui.semi());
        t.setGravity(Gravity.CENTER);
        android.graphics.drawable.Drawable d = c.getDrawable(icon).mutate();
        d.setTint(primary ? 0xFF14141C : 0xFFFFFFFF);
        d.setBounds(0, 0, Ui.dp(20), Ui.dp(20));
        t.setCompoundDrawablesRelative(d, null, null, null);
        t.setCompoundDrawablePadding(Ui.dp(8));
        t.setPadding(Ui.dp(18), 0, Ui.dp(20), 0);
        t.setBackground(Ui.ripple(primary ? Ui.round(0xF2FFFFFF, 24) : Ui.roundStroke(0x1FFFFFFF, 24, 0x38FFFFFF), 24, true));
        t.setOnClickListener(v -> { Ui.click(v); l.onClick(v); });
        Ui.pressScale(t);
        return t;
    }

    /** Header with "play all" and "shuffle" pills plus a count line. */
    static View playHeader(Context c, String info, Runnable play, Runnable shuffle) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(16), Ui.dp(6), Ui.dp(16), Ui.dp(8));
        box.setLayoutParams(new AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, AbsListView.LayoutParams.WRAP_CONTENT));
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(row);
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, Ui.dp(48), 1f);
        a.rightMargin = Ui.dp(6);
        row.addView(pill(c, R.drawable.ic_play, "Слушать", true, v -> play.run()), a);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, Ui.dp(48), 1f);
        b.leftMargin = Ui.dp(6);
        row.addView(pill(c, R.drawable.ic_shuffle, "Перемешать", false, v -> shuffle.run()), b);
        TextView t = Ui.line(c, info, 13, Ui.TEXT3, Ui.medium());
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tl.topMargin = Ui.dp(14); tl.leftMargin = Ui.dp(4);
        box.addView(t, tl);
        box.setTag(t);
        return box;
    }
}
