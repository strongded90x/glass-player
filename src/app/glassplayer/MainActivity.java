package app.glassplayer;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import android.window.OnBackInvokedDispatcher;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements Engine.Listener, Library.Listener, Rows.Actions,
        MiniPlayer.Host, NowPlayingView.Host, QueueSheet.Host, ActionSheet.Owner, Playlists.Listener {

    static final String EXTRA_OPEN_PLAYER = "open_player";
    private static final int REQ_PERMS = 7;

    private Engine engine;
    private Library lib;
    private Pulse pulse;

    private GlassHost host;
    private FrameLayout content;
    private Pager pager;
    private ListView tracksList, artistsList, detailList, searchList, playlistsList;
    private Rows.Mixed playlistsAdapter;
    private Playlists playlists;
    private ImageView eqHeaderBtn;
    // playlist drag-to-reorder
    private long dragPlaylist = -1, dragTrack = -1;
    private final int[] listLoc = new int[2];
    private GridView albumsGrid;
    private Rows.Mixed tracksAdapter, artistsAdapter, detailAdapter, searchAdapter;
    private Rows.AlbumGrid albumsAdapter;
    private View tracksHeader;
    private FrameLayout detailLayer, searchLayer;
    private LinearLayout emptyView;
    private TextView emptyTitle, emptyText, emptyButton, searchHint;

    private GlassPanel header;
    private TextView headerTitle, detailTitle;
    private ImageView backBtn, searchBtn, widgetsBtn, clearBtn;
    private EditText searchField;
    private TabBar tabs;

    private MiniPlayer mini;
    private NowPlayingView np;
    private QueueSheet queue;

    private int insetTop, insetBottom, imeBottom;
    private float npP, qP;
    private ValueAnimator npAnim, qAnim;
    private boolean searching;
    private final List<Object[]> detailStack = new ArrayList<>();   // {title, items, numbers}
    private long paletteFor = Long.MIN_VALUE;
    private boolean pendingOpenPlayer;

    private ActionSheet sheet;
    private boolean backRegistered;
    private float backProgress;
    private final OnBackAnimationCallback backCb = new OnBackAnimationCallback() {
        @Override public void onBackStarted(BackEvent e) { backProgress = 0; }
        @Override public void onBackProgressed(BackEvent e) { backProgress = e.getProgress(); previewBack(backProgress); }
        @Override public void onBackCancelled() { previewBack(0); }
        @Override public void onBackInvoked() { previewBack(0); goBack(); }
    };

    // =========================================================================================

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.density = getResources().getDisplayMetrics().density;
        engine = Engine.get(this);
        lib = Library.get(this);
        pulse = Pulse.get(this);
        playlists = Playlists.get(this);
        getWindow().setNavigationBarContrastEnforced(false);
        getWindow().setStatusBarContrastEnforced(false);

        host = new GlassHost(this);
        host.addView(new BackdropView(this), new FrameLayout.LayoutParams(-1, -1));
        buildContent();
        buildHeader();
        buildMini();
        buildNowPlaying();
        buildQueue();
        setContentView(host);

        host.setOnApplyWindowInsetsListener((v, ins) -> {
            Insets sb = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets ime = ins.getInsets(WindowInsets.Type.ime());
            insetTop = sb.top; insetBottom = sb.bottom; imeBottom = ime.bottom;
            applyInsets();
            if (sheet != null) sheet.setBottomInset(Math.max(insetBottom, imeBottom));
            return WindowInsets.CONSUMED;
        });
        host.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
            if (bt - t != ob - ot) { setNp(npP); setQueue(qP); }
        });

        engine.addListener(this);
        lib.addListener(this);
        playlists.addListener(this);
        pendingOpenPlayer = getIntent().getBooleanExtra(EXTRA_OPEN_PLAYER, false);
        if (lib.hasPermission()) {
            lib.loadAsync();
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS + 1);
        } else {
            showEmpty();
            requestMediaPermission();
        }
        onTrackChanged(engine.current());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false) && engine.current() != null) openPlayer();
    }

    @Override protected void onStart() { super.onStart(); pulse.start(this); }
    @Override protected void onStop() { pulse.stop(this); engine.savePosition(); super.onStop(); }

    @Override protected void onDestroy() {
        pulse.stop(this);
        engine.removeListener(this);
        lib.removeListener(this);
        playlists.removeListener(this);
        super.onDestroy();
    }

    // ---- permissions ------------------------------------------------------------------------

    private void requestMediaPermission() {
        requestPermissions(new String[]{Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code == REQ_PERMS && lib.hasPermission()) { emptyTitle.setText("Ищем музыку…"); emptyText.setText(""); emptyButton.setVisibility(View.GONE); lib.loadAsync(); }
        else if (code == REQ_PERMS) showEmpty();
    }

    // ---- building ---------------------------------------------------------------------------

    private ListView newList() { ListView l = new ListView(this); styleList(l); return l; }

    private void styleList(ListView l) {
        l.setDivider(null);
        l.setSelector(Ui.clear());
        l.setCacheColorHint(0);
        l.setClipToPadding(false);
        l.setVerticalScrollBarEnabled(false);
        l.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    }

    private void buildContent() {
        content = new FrameLayout(this);
        host.addView(content, new FrameLayout.LayoutParams(-1, -1));

        pager = new Pager(this);
        content.addView(pager, new FrameLayout.LayoutParams(-1, -1));

        tracksList = newList();
        tracksAdapter = new Rows.Mixed(this, this);
        tracksHeader = Rows.playHeader(this, "", () -> playTracks(lib.tracks(), 0, false), () -> playTracks(lib.tracks(), -1, true));
        tracksList.addHeaderView(tracksHeader, null, false);
        tracksList.setAdapter(tracksAdapter);
        pager.addView(tracksList);

        albumsGrid = new GridView(this);
        albumsGrid.setNumColumns(2);
        albumsGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        albumsGrid.setHorizontalSpacing(Ui.dp(4));
        albumsGrid.setVerticalSpacing(Ui.dp(6));
        albumsGrid.setSelector(Ui.clear());
        albumsGrid.setClipToPadding(false);
        albumsGrid.setVerticalScrollBarEnabled(false);
        albumsAdapter = new Rows.AlbumGrid(this, this);
        albumsGrid.setAdapter(albumsAdapter);
        pager.addView(albumsGrid);

        artistsList = newList();
        artistsAdapter = new Rows.Mixed(this, this);
        artistsList.setAdapter(artistsAdapter);
        pager.addView(artistsList);

        playlistsList = newList();
        playlistsAdapter = new Rows.Mixed(this, this);
        LinearLayout plHead = new LinearLayout(this);
        plHead.setOrientation(LinearLayout.VERTICAL);
        plHead.setPadding(Ui.dp(16), Ui.dp(6), Ui.dp(16), Ui.dp(6));
        plHead.addView(Rows.pill(this, R.drawable.ic_add, "Новый плейлист", false, v -> newPlaylist(null)),
            new LinearLayout.LayoutParams(-1, Ui.dp(48)));
        playlistsList.addHeaderView(plHead, null, false);
        playlistsList.setAdapter(playlistsAdapter);
        pager.addView(playlistsList);

        searchLayer = new FrameLayout(this);
        searchLayer.setVisibility(View.GONE);
        searchList = newList();
        searchAdapter = new Rows.Mixed(this, this);
        searchList.setAdapter(searchAdapter);
        searchLayer.addView(searchList, new FrameLayout.LayoutParams(-1, -1));
        searchHint = Ui.text(this, "Ищите по названию трека,\nисполнителю или альбому", 15, Ui.TEXT3, Ui.medium());
        searchHint.setGravity(Gravity.CENTER);
        searchHint.setLineSpacing(Ui.dp(4), 1f);
        searchLayer.addView(searchHint, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        searchList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) { if (s == SCROLL_STATE_TOUCH_SCROLL) hideKeyboard(); }
            @Override public void onScroll(AbsListView v, int a, int b, int c) { }
        });
        content.addView(searchLayer, new FrameLayout.LayoutParams(-1, -1));

        detailLayer = new FrameLayout(this);
        detailLayer.setVisibility(View.GONE);
        detailList = new ListView(this) {
            @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
                if (dragTrack >= 0 && e.getActionMasked() != android.view.MotionEvent.ACTION_DOWN) { handleDrag(e); return true; }
                return super.dispatchTouchEvent(e);
            }
        };
        styleList(detailList);
        detailAdapter = new Rows.Mixed(this, this);
        detailList.setAdapter(detailAdapter);
        detailLayer.addView(detailList, new FrameLayout.LayoutParams(-1, -1));
        content.addView(detailLayer, new FrameLayout.LayoutParams(-1, -1));

        emptyView = new LinearLayout(this);
        emptyView.setOrientation(LinearLayout.VERTICAL);
        emptyView.setGravity(Gravity.CENTER_HORIZONTAL);
        emptyView.setPadding(Ui.dp(28), Ui.dp(28), Ui.dp(28), Ui.dp(24));
        emptyView.setBackground(Ui.roundStroke(0x1FFFFFFF, 30, 0x33FFFFFF));
        ImageView note = new ImageView(this);
        note.setImageResource(R.drawable.ic_note);
        note.setImageTintList(android.content.res.ColorStateList.valueOf(Ui.WHITE));
        int p = Ui.dp(18);
        note.setPadding(p, p, p, p);
        note.setBackground(Ui.roundStroke(0x26FFFFFF, 40, 0x40FFFFFF));
        emptyView.addView(note, new LinearLayout.LayoutParams(Ui.dp(80), Ui.dp(80)));
        emptyTitle = Ui.text(this, "", 21, Ui.WHITE, Ui.bold());
        emptyTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams etl = new LinearLayout.LayoutParams(-2, -2);
        etl.topMargin = Ui.dp(18);
        emptyView.addView(emptyTitle, etl);
        emptyText = Ui.text(this, "", 14, Ui.TEXT2, Ui.regular());
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setLineSpacing(Ui.dp(3), 1f);
        LinearLayout.LayoutParams ett = new LinearLayout.LayoutParams(-2, -2);
        ett.topMargin = Ui.dp(10);
        emptyView.addView(emptyText, ett);
        emptyButton = Rows.pill(this, R.drawable.ic_note, "Разрешить доступ", true, v -> requestMediaPermission());
        LinearLayout.LayoutParams ebl = new LinearLayout.LayoutParams(-2, Ui.dp(48));
        ebl.topMargin = Ui.dp(22);
        emptyView.addView(emptyButton, ebl);
        FrameLayout.LayoutParams el = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        el.leftMargin = el.rightMargin = Ui.dp(24);
        emptyView.setVisibility(View.GONE);
        content.addView(emptyView, el);
    }

    private void buildHeader() {
        header = new GlassPanel(this, 28);
        header.setTint(0x2BFFFFFF, 0x14FFFFFF);
        header.setDarken(0x1F000000);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(10));
        col.setLayoutTransition(new android.animation.LayoutTransition());
        header.addView(col, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        col.addView(row, new LinearLayout.LayoutParams(-1, Ui.dp(52)));

        backBtn = Ui.icon(this, R.drawable.ic_back, 44, 10, Ui.WHITE);
        backBtn.setContentDescription("Назад");
        backBtn.setOnClickListener(v -> { Ui.click(v); goBack(); });
        row.addView(backBtn, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));

        headerTitle = Ui.line(this, "Музыка", 30, Ui.WHITE, Ui.bold());
        headerTitle.setPadding(Ui.dp(10), 0, 0, 0);
        row.addView(headerTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        detailTitle = Ui.line(this, "", 19, Ui.WHITE, Ui.semi());
        detailTitle.setPadding(Ui.dp(6), 0, Ui.dp(8), 0);
        row.addView(detailTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        searchField = new EditText(this);
        searchField.setBackground(null);
        searchField.setHint("Поиск в библиотеке");
        searchField.setHintTextColor(Ui.TEXT3);
        searchField.setTextColor(Ui.WHITE);
        searchField.setTextSize(17);
        searchField.setTypeface(Ui.medium());
        searchField.setSingleLine(true);
        searchField.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchField.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        GradientDrawable cursor = new GradientDrawable();
        cursor.setColor(0xFFFFFFFF);
        cursor.setSize(Ui.dp(2), Ui.dp(20));
        searchField.setTextCursorDrawable(cursor);
        searchField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { runSearch(s.toString()); clearBtn.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE); }
        });
        searchField.setOnEditorActionListener((v, id, e) -> { hideKeyboard(); return true; });
        row.addView(searchField, new LinearLayout.LayoutParams(0, -1, 1f));

        clearBtn = Ui.icon(this, R.drawable.ic_close, 40, 10, Ui.TEXT2);
        clearBtn.setContentDescription("Очистить");
        clearBtn.setOnClickListener(v -> searchField.setText(""));
        row.addView(clearBtn, new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(40)));

        searchBtn = Ui.icon(this, R.drawable.ic_search, 44, 10, Ui.WHITE);
        searchBtn.setContentDescription("Поиск");
        searchBtn.setOnClickListener(v -> { Ui.click(v); startSearch(); });
        row.addView(searchBtn, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));

        eqHeaderBtn = Ui.icon(this, R.drawable.ic_eq, 44, 11, Ui.WHITE);
        eqHeaderBtn.setContentDescription("Эквалайзер");
        eqHeaderBtn.setOnClickListener(v -> { Ui.click(v); openEq(); });
        row.addView(eqHeaderBtn, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));

        widgetsBtn = Ui.icon(this, R.drawable.ic_widgets, 44, 11, Ui.WHITE);
        widgetsBtn.setContentDescription("Виджеты на рабочий стол");
        widgetsBtn.setOnClickListener(v -> { Ui.click(v); widgetMenu(); });
        row.addView(widgetsBtn, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));

        tabs = new TabBar(this, "Треки", "Альбомы", "Исполнители", "Плейлисты");
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, Ui.dp(44));
        tl.topMargin = Ui.dp(6);
        col.addView(tabs, tl);
        tabs.listener = i -> pager.setPage(i, true);
        pager.listener = new Pager.Listener() {
            @Override public void onScroll(float pos) { tabs.setPosition(pos); }
            @Override public void onPage(int page) { }
        };

        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        hl.leftMargin = hl.rightMargin = Ui.dp(12);
        host.addView(header, hl);
        host.setGlass(header, true);
        header.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateListPadding());
        applyHeaderMode();
    }

    private void buildMini() {
        mini = new MiniPlayer(this);
        mini.host = this;
        FrameLayout.LayoutParams ml = new FrameLayout.LayoutParams(-1, Ui.dp(72), Gravity.BOTTOM);
        ml.leftMargin = ml.rightMargin = Ui.dp(12);
        host.addView(mini, ml);
        host.setGlass(mini, true);
    }

    private void buildNowPlaying() {
        np = new NowPlayingView(this);
        np.host = this;
        np.setVisibility(View.INVISIBLE);
        host.addView(np, new FrameLayout.LayoutParams(-1, -1));
        host.setGlass(np, true);
    }

    private void buildQueue() {
        queue = new QueueSheet(this);
        queue.host = this;
        queue.setVisibility(View.INVISIBLE);
        host.addView(queue, new FrameLayout.LayoutParams(-1, (int) (getResources().getDisplayMetrics().heightPixels * 0.8f), Gravity.BOTTOM));
        host.setGlass(queue, true);
    }

    private void applyInsets() {
        FrameLayout.LayoutParams hl = (FrameLayout.LayoutParams) header.getLayoutParams();
        hl.topMargin = insetTop + Ui.dp(6);
        header.setLayoutParams(hl);
        FrameLayout.LayoutParams ml = (FrameLayout.LayoutParams) mini.getLayoutParams();
        ml.bottomMargin = Math.max(insetBottom, imeBottom) + Ui.dp(10);
        mini.setLayoutParams(ml);
        np.setInsets(insetTop, insetBottom);
        queue.setBottomInset(insetBottom);
        updateListPadding();
    }

    private void updateListPadding() {
        int top = header.getBottom() + Ui.dp(8);
        if (header.getHeight() == 0) top = insetTop + Ui.dp(130);
        int bottom = Math.max(insetBottom, imeBottom) + Ui.dp(72 + 26);
        for (AbsListView l : new AbsListView[]{tracksList, artistsList, detailList, searchList, playlistsList}) {
            if (l.getPaddingTop() != top || l.getPaddingBottom() != bottom) l.setPadding(Ui.dp(4), top, Ui.dp(4), bottom);
        }
        if (albumsGrid.getPaddingTop() != top || albumsGrid.getPaddingBottom() != bottom) albumsGrid.setPadding(Ui.dp(10), top, Ui.dp(10), bottom);
        searchHint.setTranslationY((top - bottom) / 2f);
    }

    // ---- data -------------------------------------------------------------------------------

    @Override public void onLibraryChanged() {
        List<Object> t = new ArrayList<>(lib.tracks());
        tracksAdapter.set(t);
        ((TextView) tracksHeader.getTag()).setText(Library.tracksWord(lib.tracks().size()) + " · " + Library.albumsWord(lib.albums().size()));
        albumsAdapter.set(new ArrayList<>(lib.albums()));
        artistsAdapter.set(new ArrayList<>(lib.artists()));
        refreshPlaylists();
        engine.restoreIfNeeded();
        Widgets.updateAll(this);
        if (lib.tracks().isEmpty()) showEmpty(); else emptyView.setVisibility(View.GONE);
        if (searching) runSearch(searchField.getText().toString());
        onTrackChanged(engine.current());
        if (pendingOpenPlayer && engine.current() != null) { pendingOpenPlayer = false; host.post(this::openPlayer); }
    }

    private void showEmpty() {
        emptyView.setVisibility(View.VISIBLE);
        if (!lib.hasPermission()) {
            emptyTitle.setText("Нужен доступ к музыке");
            emptyText.setText("Glass Player читает только аудио из памяти телефона.\nНичего не отправляется в сеть.");
            emptyButton.setVisibility(View.VISIBLE);
        } else {
            emptyTitle.setText("Музыка не найдена");
            emptyText.setText("Скопируйте треки в папку Music —\nони появятся здесь сами.");
            emptyButton.setVisibility(View.GONE);
        }
    }

    @Override public void onTrackChanged(Library.Track t) {
        tracksAdapter.notifyDataSetChanged();
        albumsAdapter.notifyDataSetChanged();
        detailAdapter.notifyDataSetChanged();
        searchAdapter.notifyDataSetChanged();
        long key = t == null ? -1 : t.albumId;
        if (key == paletteFor) return;
        paletteFor = key;
        if (t == null) { pulse.setPalette(Art.DEFAULT_PALETTE); return; }
        Art.load(this, t, 360, (bmp, real) -> {
            if (paletteFor != key) return;
            pulse.setPalette(Art.palette(t, real ? bmp : Art.generated(t, 160)));
        });
    }

    // ---- Rows.Actions -----------------------------------------------------------------------

    @Override public void playTracks(List<Library.Track> list, int index, boolean shuffle) {
        if (list.isEmpty()) return;
        engine.playQueue(list, index, shuffle);
    }

    @Override public void more(Library.Track t, long playlistId) { trackMenu(t, playlistId); }

    @Override public void openAlbum(Library.Album a) {
        List<Object> items = new ArrayList<>();
        items.add(albumHeader(a));
        items.addAll(a.tracks);
        pushDetail(a.title, items, true);
    }

    @Override public void openArtist(Library.Artist a) {
        List<Object> items = new ArrayList<>();
        items.add(artistHeader(a));
        if (!a.albums.isEmpty()) { items.add("Альбомы"); items.addAll(a.albums); }
        items.add("Треки");
        items.addAll(a.tracks);
        pushDetail(a.name, items, false);
    }

    private View albumHeader(Library.Album a) {
        LinearLayout box = detailHeaderBox();
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Ui.clipRound(img, 28);
        img.setElevation(Ui.dpf(8));
        Art.bind(img, a.first(), 720);
        box.addView(img, new LinearLayout.LayoutParams(Ui.dp(232), Ui.dp(232)));
        TextView title = Ui.text(this, a.title, 25, Ui.WHITE, Ui.bold());
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2); tl.topMargin = Ui.dp(20);
        box.addView(title, tl);
        TextView artist = Ui.line(this, a.artist, 17, Ui.lerpColor(pulse.palette[0], 0xFFFFFFFF, 0.5f), Ui.semi());
        artist.setOnClickListener(v -> { Library.Artist ar = lib.artist(a.artist); if (ar != null) openArtist(ar); });
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-2, -2); al.topMargin = Ui.dp(8);
        box.addView(artist, al);
        String info = (a.year > 0 ? a.year + " · " : "") + Library.tracksWord(a.tracks.size()) + " · " + Library.longTime(a.totalMs());
        TextView meta = Ui.line(this, info, 13, Ui.TEXT3, Ui.medium());
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, -2); ml.topMargin = Ui.dp(6);
        box.addView(meta, ml);
        addPills(box, a.tracks);
        return box;
    }

    private View artistHeader(Library.Artist a) {
        LinearLayout box = detailHeaderBox();
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Ui.clipOval(img);
        Art.bind(img, a.first(), 360);
        box.addView(img, new LinearLayout.LayoutParams(Ui.dp(168), Ui.dp(168)));
        TextView title = Ui.text(this, a.name, 27, Ui.WHITE, Ui.bold());
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2); tl.topMargin = Ui.dp(18);
        box.addView(title, tl);
        long total = 0; for (Library.Track t : a.tracks) total += t.duration;
        TextView meta = Ui.line(this, Library.albumsWord(a.albums.size()) + " · " + Library.tracksWord(a.tracks.size()) + " · " + Library.longTime(total), 13, Ui.TEXT3, Ui.medium());
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, -2); ml.topMargin = Ui.dp(8);
        box.addView(meta, ml);
        addPills(box, a.tracks);
        return box;
    }

    private LinearLayout detailHeaderBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(Ui.dp(20), Ui.dp(12), Ui.dp(20), Ui.dp(12));
        box.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
        return box;
    }

    private void addPills(LinearLayout box, List<Library.Track> tracks) { addPills(box, tracks, true); }

    private void addPills(LinearLayout box, List<Library.Track> tracks, boolean addToPlaylist) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, Ui.dp(48)); rl.topMargin = Ui.dp(20);
        box.addView(row, rl);
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, -1, 1f); a.rightMargin = Ui.dp(6);
        row.addView(Rows.pill(this, R.drawable.ic_play, "Слушать", true, v -> playTracks(tracks, 0, false)), a);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, -1, 1f); b.leftMargin = Ui.dp(6);
        row.addView(Rows.pill(this, R.drawable.ic_shuffle, "Перемешать", false, v -> playTracks(tracks, -1, true)), b);
        if (addToPlaylist) {
            ImageView add = Ui.icon(this, R.drawable.ic_playlist_add, 48, 12, Ui.WHITE);
            add.setBackground(Ui.ripple(Ui.roundStroke(0x1FFFFFFF, 24, 0x38FFFFFF), 24, true));
            add.setContentDescription("Добавить всё в плейлист");
            add.setOnClickListener(v -> { Ui.click(v); addToPlaylist(tracks, Library.tracksWord(tracks.size())); });
            LinearLayout.LayoutParams c = new LinearLayout.LayoutParams(Ui.dp(48), -1); c.leftMargin = Ui.dp(12);
            row.addView(add, c);
        }
    }

    // ---- detail stack ---------------------------------------------------------------------

    private void pushDetail(String title, List<Object> items, boolean numbers) { pushDetail(title, items, numbers, -1); }

    private void pushDetail(String title, List<Object> items, boolean numbers, long playlistId) {
        hideKeyboard();
        boolean first = detailStack.isEmpty();
        detailStack.add(new Object[]{title, items, numbers, playlistId});
        showDetailTop();
        if (first) {
            detailLayer.setVisibility(View.VISIBLE);
            detailLayer.setTranslationX(host.getWidth());
            detailLayer.animate().translationX(0).setDuration(420).setInterpolator(Ui.EASE).start();
            View under = searching ? searchLayer : pager;
            under.animate().translationX(-host.getWidth() * 0.25f).alpha(0f).setDuration(420).setInterpolator(Ui.EASE).start();
        } else {
            detailList.setAlpha(0f); detailList.setTranslationX(Ui.dpf(60));
            detailList.animate().alpha(1f).translationX(0).setDuration(360).setInterpolator(Ui.EASE).start();
        }
        applyHeaderMode();
    }

    @SuppressWarnings("unchecked")
    private void showDetailTop() {
        Object[] top = detailStack.get(detailStack.size() - 1);
        detailAdapter.numbers = (Boolean) top[2];
        detailAdapter.playlistId = (Long) top[3];
        detailAdapter.set((List<Object>) top[1]);
        detailTitle.setText((String) top[0]);
        detailList.setSelection(0);
    }

    private void popDetail() {
        if (detailStack.isEmpty()) return;
        detailStack.remove(detailStack.size() - 1);
        if (!detailStack.isEmpty()) {
            showDetailTop();
            detailList.setAlpha(0f); detailList.setTranslationX(-Ui.dpf(60));
            detailList.animate().alpha(1f).translationX(0).setDuration(320).setInterpolator(Ui.EASE).start();
        } else {
            detailLayer.animate().translationX(host.getWidth()).setDuration(340).setInterpolator(Ui.EASE_IN_OUT)
                .withEndAction(() -> { if (detailStack.isEmpty()) detailLayer.setVisibility(View.GONE); }).start();
            View under = searching ? searchLayer : pager;
            under.setVisibility(View.VISIBLE);
            under.animate().translationX(0).alpha(1f).setDuration(340).setInterpolator(Ui.EASE_IN_OUT).start();
        }
        applyHeaderMode();
    }

    // ---- search -----------------------------------------------------------------------------

    private void startSearch() {
        if (searching) return;
        searching = true;
        searchLayer.setVisibility(View.VISIBLE);
        searchLayer.setAlpha(0f);
        searchLayer.animate().alpha(1f).setDuration(220).start();
        pager.animate().alpha(0f).setDuration(200).withEndAction(() -> { if (searching) pager.setVisibility(View.INVISIBLE); }).start();
        searchField.setText("");
        runSearch("");
        applyHeaderMode();
        searchField.requestFocus();
        searchField.post(() -> getWindow().getInsetsController().show(WindowInsets.Type.ime()));
    }

    private void endSearch() {
        searching = false;
        hideKeyboard();
        searchLayer.animate().alpha(0f).setDuration(200).withEndAction(() -> { if (!searching) searchLayer.setVisibility(View.GONE); }).start();
        pager.setVisibility(View.VISIBLE);
        pager.setTranslationX(0);
        pager.animate().alpha(1f).setDuration(240).start();
        applyHeaderMode();
    }

    private void runSearch(String q) {
        List<Object> items = new ArrayList<>();
        if (!q.trim().isEmpty()) {
            List<Library.Artist> ar = lib.searchArtists(q);
            List<Library.Album> al = lib.searchAlbums(q);
            List<Library.Track> tr = lib.searchTracks(q);
            if (!ar.isEmpty()) { items.add("Исполнители"); items.addAll(ar); }
            if (!al.isEmpty()) { items.add("Альбомы"); items.addAll(al); }
            if (!tr.isEmpty()) { items.add("Треки"); items.addAll(tr); }
            searchHint.setText(items.isEmpty() ? "Ничего не нашлось\nпо запросу «" + q.trim() + "»" : "");
        } else searchHint.setText("Ищите по названию трека,\nисполнителю или альбому");
        searchHint.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        searchAdapter.set(items);
    }

    private void hideKeyboard() {
        if (searchField != null) searchField.clearFocus();
        getWindow().getInsetsController().hide(WindowInsets.Type.ime());
    }

    // ---- header -----------------------------------------------------------------------------

    private void applyHeaderMode() {
        boolean detail = !detailStack.isEmpty();
        boolean main = !detail && !searching;
        backBtn.setVisibility(main ? View.GONE : View.VISIBLE);
        headerTitle.setVisibility(main ? View.VISIBLE : View.GONE);
        detailTitle.setVisibility(detail ? View.VISIBLE : View.GONE);
        searchField.setVisibility(!detail && searching ? View.VISIBLE : View.GONE);
        clearBtn.setVisibility(!detail && searching && searchField.length() > 0 ? View.VISIBLE : View.GONE);
        searchBtn.setVisibility(main ? View.VISIBLE : View.GONE);
        widgetsBtn.setVisibility(main ? View.VISIBLE : View.GONE);
        eqHeaderBtn.setVisibility(main ? View.VISIBLE : View.GONE);
        tabs.setVisibility(main ? View.VISIBLE : View.GONE);
        updateBack();
    }

    private void widgetMenu() {
        new ActionSheet(this, this, "Виджет на рабочий стол", "Стеклянные виджеты с обложкой текущего трека")
            .add(R.drawable.ic_play, "Плитка 2 × 2 — обложка и пауза", () -> pin(Widgets.SMALL))
            .add(R.drawable.ic_next, "Полоса 4 × 1 — трек и кнопки", () -> pin(Widgets.WIDE))
            .add(R.drawable.ic_queue, "Плеер 4 × 2 — всё управление", () -> pin(Widgets.LARGE))
            .show();
    }

    private void pin(int type) {
        if (!Widgets.requestPin(this, type))
            Toast.makeText(this, "Лаунчер не поддерживает добавление — долгое нажатие на рабочем столе → Виджеты → Glass Player", Toast.LENGTH_LONG).show();
    }

    // ---- track menu -------------------------------------------------------------------------

    @Override public void trackMenu(Library.Track t) { trackMenu(t, -1); }

    private void trackMenu(Library.Track t, long playlistId) {
        ActionSheet s = new ActionSheet(this, this, t.title, t.artist + " · " + t.album);
        s.art(Art.cached(t, 160) != null ? Art.cached(t, 160) : Art.generated(t, 160));
        s.add(R.drawable.ic_playnext, "Играть следующим", () -> { engine.playNext(t); toast("Будет следующим"); });
        s.add(R.drawable.ic_add_queue, "Добавить в очередь", () -> { engine.enqueue(t); toast("Добавлено в очередь"); });
        boolean fav = playlists.isFavorite(t);
        s.add(fav ? R.drawable.ic_heart : R.drawable.ic_heart_outline, fav ? "Убрать из любимых" : "В любимые", () -> {
            boolean on = playlists.toggleFavorite(t);
            toast(on ? "Добавлено в «Любимые»" : "Убрано из «Любимых»");
        });
        s.add(R.drawable.ic_playlist_add, "Добавить в плейлист…", () -> addToPlaylist(java.util.Collections.singletonList(t), t.title));
        if (playlistId >= 0) {
            Playlists.Playlist pl = playlists.get(playlistId);
            if (pl != null) s.add(R.drawable.ic_remove, "Убрать из «" + pl.name + "»", () -> playlists.remove(playlistId, t.id));
        }
        s.add(R.drawable.ic_album, "Альбом «" + t.album + "»", () -> {
            Library.Album a = lib.album(t.albumId);
            if (a != null) { closePlayer(); closeQueue(); openAlbum(a); }
        });
        s.add(R.drawable.ic_person, t.artist, () -> {
            Library.Artist a = lib.artist(t.artist);
            if (a != null) { closePlayer(); closeQueue(); openArtist(a); }
        });
        s.show();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    // ---- playlists ----------------------------------------------------------------------------

    private void refreshPlaylists() { playlistsAdapter.set(new ArrayList<>(playlists.all())); }

    @Override public void openPlaylist(Playlists.Playlist p) { pushDetail(p.name, playlistItems(p), false, p.id); }

    private List<Object> playlistItems(Playlists.Playlist p) {
        List<Object> items = new ArrayList<>();
        List<Library.Track> ts = playlists.tracks(p);
        items.add(playlistHeader(p, ts));
        items.addAll(ts);
        return items;
    }

    private View playlistHeader(Playlists.Playlist p, List<Library.Track> ts) {
        LinearLayout box = detailHeaderBox();
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Ui.clipRound(img, 28);
        img.setElevation(Ui.dpf(8));
        Art.mosaic(this, ts, p.isFavorites(), 720, (b, real) -> img.setImageBitmap(b));
        box.addView(img, new LinearLayout.LayoutParams(Ui.dp(220), Ui.dp(220)));
        TextView title = Ui.text(this, p.name, 25, Ui.WHITE, Ui.bold());
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2); tl.topMargin = Ui.dp(20);
        box.addView(title, tl);
        long total = 0; for (Library.Track t : ts) total += t.duration;
        String info = ts.isEmpty() ? (p.isFavorites() ? "Нажмите ♥ в плеере, чтобы добавить трек" : "Пока пусто — добавьте треки через меню ⋮")
            : Library.tracksWord(ts.size()) + " · " + Library.longTime(total);
        TextView meta = Ui.text(this, info, 13, Ui.TEXT3, Ui.medium());
        meta.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, -2); ml.topMargin = Ui.dp(8);
        box.addView(meta, ml);
        if (!ts.isEmpty()) addPills(box, ts, false);
        if (!p.isFavorites()) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, Ui.dp(40)); rl.topMargin = Ui.dp(12);
            box.addView(row, rl);
            LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(-2, -1); a.rightMargin = Ui.dp(8);
            row.addView(Rows.pill(this, R.drawable.ic_edit, "Переименовать", false, v -> renamePlaylist(p)), a);
            row.addView(Rows.pill(this, R.drawable.ic_delete, "Удалить", false, v -> deletePlaylist(p)), new LinearLayout.LayoutParams(-2, -1));
        }
        if (ts.size() > 1) {
            TextView hint = Ui.text(this, "Потяните ≡, чтобы поменять порядок", 12, Ui.TEXT3, Ui.regular());
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, -2); hl.topMargin = Ui.dp(14);
            box.addView(hint, hl);
        }
        return box;
    }

    @SuppressWarnings("unchecked")
    @Override public void onPlaylistsChanged() {
        refreshPlaylists();
        if (detailStack.isEmpty()) return;
        Object[] top = detailStack.get(detailStack.size() - 1);
        long pid = (Long) top[3];
        if (pid < 0) return;
        Playlists.Playlist p = playlists.get(pid);
        if (p == null) { popDetail(); return; }
        top[0] = p.name;
        top[1] = playlistItems(p);
        detailTitle.setText(p.name);
        detailAdapter.set((List<Object>) top[1]);
    }

    private void newPlaylist(List<Library.Track> initial) {
        new ActionSheet(this, this, "Новый плейлист", initial == null ? null : "Добавим " + Library.tracksWord(initial.size()))
            .input("Название", "", "Создать", name -> {
                long id = playlists.create(name, initial);
                toast("Плейлист «" + playlists.get(id).name + "» создан");
            }).show();
    }

    private void renamePlaylist(Playlists.Playlist p) {
        new ActionSheet(this, this, "Переименовать", null).input("Название", p.name, "Готово", name -> playlists.rename(p.id, name)).show();
    }

    private void deletePlaylist(Playlists.Playlist p) {
        new ActionSheet(this, this, "Удалить «" + p.name + "»?", "Сами треки останутся на телефоне")
            .add(R.drawable.ic_delete, "Удалить плейлист", () -> { playlists.delete(p.id); toast("Плейлист удалён"); })
            .add(R.drawable.ic_close, "Отмена", () -> { })
            .show();
    }

    private void addToPlaylist(List<Library.Track> ts, String what) {
        ActionSheet s = new ActionSheet(this, this, "Добавить в плейлист", what);
        s.add(R.drawable.ic_add, "Новый плейлист…", () -> newPlaylist(new ArrayList<>(ts)));
        for (Playlists.Playlist p : playlists.all()) {
            int n = p.ids.size();
            s.add(p.isFavorites() ? R.drawable.ic_heart : R.drawable.ic_playlist, p.name + "  ·  " + n, () -> {
                int added = playlists.add(p.id, ts);
                toast(added == 0 ? "Уже есть в «" + p.name + "»" : "Добавлено в «" + p.name + "»");
            });
        }
        s.show();
    }

    @Override public void saveQueue() {
        List<Library.Track> q = new ArrayList<>(engine.queue());
        if (q.isEmpty()) { toast("Очередь пуста"); return; }
        String name = "Очередь " + new java.text.SimpleDateFormat("d MMM, HH:mm", new java.util.Locale("ru")).format(new java.util.Date());
        new ActionSheet(this, this, "Сохранить очередь", Library.tracksWord(q.size()))
            .input("Название", name, "Сохранить", n -> { playlists.create(n, q); toast("Сохранено в плейлисты"); }).show();
    }

    /**
     * Drag-to-reorder inside a playlist. The handle only starts the drag; from then on the list's
     * dispatchTouchEvent routes the gesture straight here, so re-binding rows while swapping
     * (which detaches/re-attaches children) cannot cancel it.
     */
    @Override public boolean dragTouch(View handle, Library.Track t, android.view.MotionEvent e) {
        if (e.getActionMasked() != android.view.MotionEvent.ACTION_DOWN || detailAdapter.playlistId < 0) return true;
        dragPlaylist = detailAdapter.playlistId;
        dragTrack = t.id;
        detailAdapter.dragId = t.id;
        detailAdapter.notifyDataSetChanged();
        Ui.click(handle);
        return true;
    }

    /** Called by the detail list for every event while a drag is active; returns false when it ended. */
    private void handleDrag(android.view.MotionEvent e) {
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_MOVE: {
                detailList.getLocationOnScreen(listLoc);
                float y = e.getRawY() - listLoc[1];
                int edge = Ui.dp(90);
                if (y < detailList.getPaddingTop() + edge) detailList.smoothScrollBy(-Ui.dp(14), 16);
                else if (y > detailList.getHeight() - detailList.getPaddingBottom() - edge) detailList.smoothScrollBy(Ui.dp(14), 16);
                int pos = detailList.pointToPosition(Ui.dp(40), (int) y);
                if (pos == AbsListView.INVALID_POSITION) return;
                Object o = detailAdapter.getItem(pos);
                if (!(o instanceof Library.Track) || ((Library.Track) o).id == dragTrack) return;
                Playlists.Playlist p = playlists.get(dragPlaylist);
                if (p == null) return;
                int from = p.ids.indexOf(dragTrack), to = p.ids.indexOf(((Library.Track) o).id);
                if (from >= 0 && to >= 0) { Ui.tick(detailList); playlists.move(dragPlaylist, from, to); }
                return;
            }
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL:
                dragPlaylist = -1; dragTrack = -1;
                detailAdapter.dragId = -1;
                detailAdapter.notifyDataSetChanged();
                return;
            default:
        }
    }

    // ---- equalizer ----------------------------------------------------------------------------

    @Override public void openEq() {
        AudioFx fx = AudioFx.get(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(8), 0, Ui.dp(8), Ui.dp(6));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        head.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        texts.addView(Ui.line(this, "Эквалайзер", 24, Ui.WHITE, Ui.bold()));
        TextView sub = Ui.line(this, "", 13, Ui.TEXT3, Ui.medium());
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2); sl.topMargin = Ui.dp(5);
        texts.addView(sub, sl);
        GlassControls.Switch sw = new GlassControls.Switch(this);
        head.addView(sw, new LinearLayout.LayoutParams(Ui.dp(54), Ui.dp(32)));
        sw.listener = (v, user) -> fx.setEnabled(v > 0.5f);

        android.widget.HorizontalScrollView chipsScroll = new android.widget.HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        chipsScroll.addView(chips);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, Ui.dp(40)); cl.topMargin = Ui.dp(16);
        col.addView(chipsScroll, cl);
        TextView[] chipViews = new TextView[AudioFx.PRESET_NAMES.length];
        for (int i = 0; i < chipViews.length; i++) {
            final int idx = i;
            TextView chip = Ui.line(this, AudioFx.PRESET_NAMES[i], 14, Ui.WHITE, Ui.semi());
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(16), 0, Ui.dp(16), 0);
            chip.setOnClickListener(v -> { Ui.click(v); fx.setPreset(idx); if (!fx.isEnabled()) fx.setEnabled(true); });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -1); l.rightMargin = Ui.dp(8);
            chips.addView(chip, l);
            chipViews[i] = chip;
        }

        EqCurveView curve = new EqCurveView(this);
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-1, Ui.dp(236)); vl.topMargin = Ui.dp(10);
        col.addView(curve, vl);

        TextView bassVal = Ui.line(this, "", 13, Ui.TEXT2, Ui.medium());
        GlassControls.Slider bass = new GlassControls.Slider(this, 0, 100, 5, false);
        bass.listener = (v, user) -> fx.setBass(v / 100f);
        col.addView(sliderRow("Бас", bassVal, bass));
        TextView preVal = Ui.line(this, "", 13, Ui.TEXT2, Ui.medium());
        GlassControls.Slider pre = new GlassControls.Slider(this, -6, 6, 0.5f, true);
        pre.listener = (v, user) -> fx.setPreamp(v);
        col.addView(sliderRow("Предусиление", preVal, pre));

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(Ui.dp(4), 0, Ui.dp(8), 0);
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-1, Ui.dp(44)); fl.topMargin = Ui.dp(10);
        col.addView(foot, fl);
        TextView reset = Rows.pill(this, R.drawable.ic_close, "Сбросить", false, v -> fx.reset());
        foot.addView(reset, new LinearLayout.LayoutParams(-2, -1));
        TextView engineInfo = Ui.line(this, fx.backend(), 11, Ui.TEXT3, Ui.regular());
        engineInfo.setGravity(Gravity.END);
        foot.addView(engineInfo, new LinearLayout.LayoutParams(0, -2, 1f));

        AudioFx.Listener sync = () -> {
            boolean on = fx.isEnabled();
            sub.setText(on ? "Пресет: " + fx.presetName() : "Выключен — звук без обработки");
            if (sw.isOn() != on) sw.setOn(on, true);
            for (int i = 0; i < chipViews.length; i++) {
                boolean sel = i == fx.preset();
                chipViews[i].setTextColor(sel ? 0xFF14141C : Ui.WHITE);
                chipViews[i].setBackground(sel ? Ui.round(0xF2FFFFFF, 20) : Ui.ripple(Ui.roundStroke(0x1AFFFFFF, 20, 0x33FFFFFF), 20, true));
            }
            bass.setValue(fx.bass() * 100); bassVal.setText(Math.round(fx.bass() * 100) + "%");
            pre.setValue(fx.preamp());
            float pa = fx.preamp();
            preVal.setText((pa > 0 ? "+" : pa < 0 ? "−" : "") + String.format(java.util.Locale.ROOT, "%.1f", Math.abs(pa)).replace('.', ',') + " дБ");
        };
        sync.onFxChanged();
        sw.setOn(fx.isEnabled(), false);
        fx.addListener(sync);
        col.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) { fx.removeListener(sync); }
        });
        new ActionSheet(this, this, null, null).content(col).show();
        int sel = Math.max(0, fx.preset());
        chipsScroll.post(() -> chipsScroll.smoothScrollTo(Math.max(0, chipViews[sel].getLeft() - Ui.dp(40)), 0));
    }

    private View sliderRow(String name, TextView value, GlassControls.Slider slider) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(4), Ui.dp(10), Ui.dp(4), 0);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        top.addView(Ui.line(this, name, 15, Ui.WHITE, Ui.semi()), new LinearLayout.LayoutParams(0, -2, 1f));
        top.addView(value);
        box.addView(top);
        box.addView(slider, new LinearLayout.LayoutParams(-1, Ui.dp(40)));
        return box;
    }


    // ---- now playing sheet --------------------------------------------------------------------

    private void setNp(float p) {
        npP = Ui.clamp(p, 0f, 1f);
        float h = host.getHeight();
        np.setTranslationY((1 - npP) * h);
        np.setVisibility(npP > 0.001f ? View.VISIBLE : View.INVISIBLE);
        np.openness = npP;
        float s = 1f - 0.06f * npP;
        content.setScaleX(s); content.setScaleY(s);
        content.setAlpha(1f - Math.min(1f, npP * 1.3f));
        header.setAlpha(1f - Math.min(1f, npP * 1.6f));
        header.setTranslationY(-npP * Ui.dp(30));
        mini.setAlpha(1f - Math.min(1f, npP * 2.5f));
        mini.setTranslationY(-npP * Ui.dp(90));
        header.setVisibility(npP > 0.98f ? View.INVISIBLE : View.VISIBLE);
        mini.setVisibility(npP > 0.98f ? View.INVISIBLE : View.VISIBLE);
    }

    private void animateNp(float to, float velocity) {
        if (npAnim != null) npAnim.cancel();
        npAnim = ValueAnimator.ofFloat(npP, to);
        float dist = Math.abs(to - npP);
        long d = (long) (Math.max(220, Math.min(520, 520 * dist)) * (Math.abs(velocity) > Ui.dpf(1500) ? 0.7f : 1f));
        npAnim.setDuration(d);
        npAnim.setInterpolator(Ui.EASE);
        npAnim.addUpdateListener(a -> setNp((float) a.getAnimatedValue()));
        npAnim.start();
        if (to == 0f && queue.getVisibility() == View.VISIBLE) closeQueue();
        host.postDelayed(this::updateBack, d + 20);
    }

    @Override public void openPlayer() {
        if (engine.current() == null) { toast("Сначала выберите трек"); return; }
        hideKeyboard();
        Ui.click(host);
        animateNp(1f, 0);
    }

    @Override public void closePlayer() { if (npP > 0) animateNp(0f, 0); }

    @Override public void dragPlayer(float dy) {
        if (engine.current() == null) return;
        if (npAnim != null) npAnim.cancel();
        setNp(-dy / (host.getHeight() * 0.75f));
    }

    @Override public void releasePlayer(float vy) {
        if (engine.current() == null) return;
        animateNp(vy < -Ui.dpf(800) || (npP > 0.25f && vy < Ui.dpf(800)) ? 1f : 0f, vy);
    }

    @Override public void dragSheet(float dy) {
        if (npAnim != null) npAnim.cancel();
        setNp(1f - dy / host.getHeight());
    }

    @Override public void releaseSheet(float vy) {
        animateNp(vy > Ui.dpf(800) || (npP < 0.75f && vy > -Ui.dpf(800)) ? 0f : 1f, vy);
    }

    // ---- queue sheet --------------------------------------------------------------------------

    private void setQueue(float p) {
        qP = Ui.clamp(p, 0f, 1f);
        float h = queue.getHeight() == 0 ? host.getHeight() * 0.8f : queue.getHeight();
        queue.setTranslationY((1 - qP) * (h + Ui.dp(20)));
        boolean vis = qP > 0.001f;
        queue.setVisibility(vis ? View.VISIBLE : View.INVISIBLE);
        // while the queue is up, the player becomes an "under" layer so the sheet blurs the cover too
        host.setGlass(np, !vis);
        np.card.setAlpha(1f - 0.4f * qP);
    }

    private void animateQueue(float to) {
        if (qAnim != null) qAnim.cancel();
        qAnim = ValueAnimator.ofFloat(qP, to);
        qAnim.setDuration(to > qP ? 440 : 300);
        qAnim.setInterpolator(Ui.EASE);
        qAnim.addUpdateListener(a -> setQueue((float) a.getAnimatedValue()));
        qAnim.start();
        host.postDelayed(this::updateBack, 460);
    }

    @Override public void openQueue() { queue.refresh(); queue.scrollToCurrent(); animateQueue(1f); }
    @Override public void closeQueue() { if (qP > 0) animateQueue(0f); }
    @Override public void dragQueue(float dy) { if (qAnim != null) qAnim.cancel(); setQueue(1f - dy / Math.max(1, queue.getHeight())); }
    @Override public void releaseQueue(float vy) { animateQueue(vy > Ui.dpf(700) || qP < 0.7f ? 0f : 1f); }

    // ---- ActionSheet.Owner --------------------------------------------------------------------

    @Override public GlassHost glassHost() { return host; }
    @Override public int bottomInset() { return insetBottom; }
    @Override public void sheetShown(ActionSheet s) { sheet = s; updateBack(); }
    @Override public void sheetHidden(ActionSheet s) { if (sheet == s) sheet = null; updateBack(); }

    // ---- back navigation (predictive back aware) -------------------------------------------

    private boolean canGoBack() { return sheet != null || qP > 0.5f || npP > 0.5f || !detailStack.isEmpty() || searching; }

    private void updateBack() {
        boolean need = canGoBack();
        if (need == backRegistered) return;
        OnBackInvokedDispatcher d = getOnBackInvokedDispatcher();
        if (need) d.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCb);
        else d.unregisterOnBackInvokedCallback(backCb);
        backRegistered = need;
    }

    private void previewBack(float p) {
        if (sheet != null) return;
        if (qP > 0.5f) { queue.setTranslationY(p * Ui.dp(80)); return; }
        if (npP > 0.5f) { np.setTranslationY(p * Ui.dp(120)); np.setScaleX(1f - 0.06f * p); np.setScaleY(1f - 0.06f * p); return; }
        if (!detailStack.isEmpty()) { detailLayer.setTranslationX(p * Ui.dp(90)); return; }
        if (searching) searchLayer.setTranslationX(p * Ui.dp(60));
    }

    private void goBack() {
        np.setScaleX(1f); np.setScaleY(1f);
        if (sheet != null) sheet.dismiss();
        else if (qP > 0.5f) closeQueue();
        else if (npP > 0.5f) closePlayer();
        else if (!detailStack.isEmpty()) popDetail();
        else if (searching) { searchLayer.setTranslationX(0); endSearch(); }
        host.post(this::updateBack);
    }
}
