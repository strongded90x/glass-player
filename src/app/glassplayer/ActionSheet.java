package app.glassplayer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Bottom action sheet drawn inside our own window: while it is up, every other layer becomes
 * "under" content, so the sheet frosts the whole app with the same RenderNode blur
 * (cross-window blur is not supported on every device, e.g. this Galaxy A27).
 */
final class ActionSheet {
    interface Owner { GlassHost glassHost(); int bottomInset(); void sheetShown(ActionSheet s); void sheetHidden(ActionSheet s); }

    private final Owner owner;
    private final Context c;
    private final FrameLayout overlay;
    private final View scrim;
    private final GlassPanel card;
    private final LinearLayout box;
    private ImageView art;
    private boolean closing;

    ActionSheet(Context ctx, Owner owner, String title, String subtitle) {
        this.c = ctx; this.owner = owner;
        overlay = new FrameLayout(c);
        scrim = new View(c);
        scrim.setBackgroundColor(0x73000000);
        scrim.setOnClickListener(v -> dismiss());
        overlay.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        card = new GlassPanel(c, 30);
        card.setTint(0x30FFFFFF, 0x18FFFFFF);
        card.setDarken(0x59101018);
        card.setBlurDp(36);
        card.setClickable(true);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        cl.leftMargin = cl.rightMargin = Ui.dp(10);
        cl.bottomMargin = owner.bottomInset() + Ui.dp(10);
        overlay.addView(card, cl);

        box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(10), Ui.dp(16), Ui.dp(10), Ui.dp(10));
        card.addView(box, new FrameLayout.LayoutParams(-1, -2));

        View handle = new View(c);
        handle.setBackground(Ui.round(0x4DFFFFFF, 3));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(Ui.dp(36), Ui.dp(5));
        hl.gravity = Gravity.CENTER_HORIZONTAL; hl.bottomMargin = Ui.dp(12);
        box.addView(handle, hl);

        if (title != null) {
            LinearLayout head = new LinearLayout(c);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(Ui.dp(10), 0, Ui.dp(10), Ui.dp(12));
            box.addView(head);
            art = new ImageView(c);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Ui.clipRound(art, 12);
            art.setVisibility(View.GONE);
            LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(Ui.dp(54), Ui.dp(54));
            al.rightMargin = Ui.dp(14);
            head.addView(art, al);
            LinearLayout texts = new LinearLayout(c);
            texts.setOrientation(LinearLayout.VERTICAL);
            head.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            texts.addView(Ui.line(c, title, 18, Ui.WHITE, Ui.semi()));
            if (subtitle != null) {
                TextView s = Ui.line(c, subtitle, 13, Ui.TEXT2, Ui.regular());
                LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
                sl.topMargin = Ui.dp(5);
                texts.addView(s, sl);
            }
            View div = new View(c);
            div.setBackgroundColor(0x24FFFFFF);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(1)));
            dl.leftMargin = dl.rightMargin = Ui.dp(10); dl.bottomMargin = Ui.dp(6);
            box.addView(div, dl);
        }
    }

    ActionSheet art(Bitmap b) {
        if (art != null && b != null) { art.setImageBitmap(b); art.setVisibility(View.VISIBLE); }
        return this;
    }

    ActionSheet add(int icon, String label, Runnable r) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        row.setBackground(Ui.ripple(null, 16, true));
        ImageView i = new ImageView(c);
        i.setImageResource(icon);
        i.setImageTintList(ColorStateList.valueOf(Ui.WHITE));
        row.addView(i, new LinearLayout.LayoutParams(Ui.dp(22), Ui.dp(22)));
        TextView t = Ui.line(c, label, 16, Ui.WHITE, Ui.medium());
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(18);
        row.addView(t, tl);
        row.setOnClickListener(v -> { Ui.click(v); dismiss(); r.run(); });
        box.addView(row, new LinearLayout.LayoutParams(-1, Ui.dp(56)));
        return this;
    }

    /** Arbitrary content (e.g. the equalizer). */
    ActionSheet content(View v) {
        box.addView(v, new LinearLayout.LayoutParams(-1, -2));
        return this;
    }

    interface OnText { void onText(String s); }
    private android.widget.EditText field;

    /** A text field with a confirm button (create / rename playlist). Opens the keyboard. */
    ActionSheet input(String hint, String initial, String button, OnText done) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(6), Ui.dp(4), Ui.dp(6), Ui.dp(6));
        field = new android.widget.EditText(c);
        field.setHint(hint);
        field.setText(initial);
        field.setSelectAllOnFocus(true);
        field.setSingleLine(true);
        field.setTextColor(Ui.WHITE);
        field.setHintTextColor(Ui.TEXT3);
        field.setTextSize(17);
        field.setTypeface(Ui.medium());
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        field.setPadding(Ui.dp(16), 0, Ui.dp(16), 0);
        field.setBackground(Ui.roundStroke(0x1FFFFFFF, 18, 0x40FFFFFF));
        android.graphics.drawable.GradientDrawable cursor = new android.graphics.drawable.GradientDrawable();
        cursor.setColor(0xFFFFFFFF); cursor.setSize(Ui.dp(2), Ui.dp(20));
        field.setTextCursorDrawable(cursor);
        row.addView(field, new LinearLayout.LayoutParams(0, Ui.dp(52), 1f));
        Runnable submit = () -> {
            String s = field.getText().toString().trim();
            if (s.isEmpty()) { field.setError("Введите название"); return; }
            dismiss();
            done.onText(s);
        };
        TextView ok = Rows.pill(c, R.drawable.ic_add, button, true, v -> submit.run());
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-2, Ui.dp(52));
        ol.leftMargin = Ui.dp(10);
        row.addView(ok, ol);
        field.setOnEditorActionListener((v, id, e) -> { submit.run(); return true; });
        box.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return this;
    }

    /** Keeps the card above the keyboard / navigation bar. */
    void setBottomInset(int px) {
        FrameLayout.LayoutParams cl = (FrameLayout.LayoutParams) card.getLayoutParams();
        int m = px + Ui.dp(10);
        if (cl.bottomMargin != m) { cl.bottomMargin = m; card.setLayoutParams(cl); }
    }

    void show() {
        GlassHost host = owner.glassHost();
        host.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        host.pushModal(overlay);
        owner.sheetShown(this);
        scrim.setAlpha(0f);
        card.setAlpha(0f);
        overlay.post(() -> {
            card.setTranslationY(card.getHeight() * 0.6f);
            card.setScaleX(0.94f); card.setScaleY(0.94f);
            card.setPivotY(card.getHeight());
            scrim.animate().alpha(1f).setDuration(260).start();
            card.animate().alpha(1f).translationY(0).scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(Ui.EASE).start();
            if (field != null) {
                field.requestFocus();
                if (c instanceof android.app.Activity)
                    ((android.app.Activity) c).getWindow().getInsetsController().show(android.view.WindowInsets.Type.ime());
            }
        });
    }

    boolean isShowing() { return overlay.getParent() != null && !closing; }

    void dismiss() {
        if (closing || overlay.getParent() == null) return;
        closing = true;
        if (field != null && c instanceof android.app.Activity) {
            field.clearFocus();
            ((android.app.Activity) c).getWindow().getInsetsController().hide(android.view.WindowInsets.Type.ime());
        }
        scrim.animate().alpha(0f).setDuration(200).start();
        card.animate().alpha(0f).translationY(card.getHeight() * 0.5f).setDuration(220).setInterpolator(Ui.EASE_IN_OUT).withEndAction(() -> {
            GlassHost host = owner.glassHost();
            host.popModal(overlay);
            host.removeView(overlay);
            owner.sheetHidden(this);
        }).start();
    }
}
