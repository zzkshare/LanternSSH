package dev.lantern.browser;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class Ui {
    static final int BG = 0xfff4f6f5, INK = 0xff142f2c, MUTED = 0xff5c716c;
    static final int GREEN = 0xff106954, PALE = 0xffe0f4eb, MINT = 0xff9bf3c7;
    static final int WHITE = 0xffffffff, BORDER = 0xffdce5e1, RED = 0xffb23c39;
    static final int FIELD = 0xfff7f9f8;
    final Context ctx;

    Ui(Context ctx) { this.ctx = ctx; }

    int dp(int n) { return Math.round(n * ctx.getResources().getDisplayMetrics().density); }

    GradientDrawable box(int color, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        if (stroke != 0) d.setStroke(Math.max(1, dp(1)), stroke);
        return d;
    }

    void pad(View v, int x, int y) { v.setPadding(dp(x), dp(y), dp(x), dp(y)); }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(ctx);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    LinearLayout card() {
        LinearLayout l = column();
        pad(l, 16, 16);
        l.setBackground(box(WHITE, 20, 0));
        return l;
    }

    void add(LinearLayout parent, View v, int w, int h, float weight) {
        parent.addView(v, new LinearLayout.LayoutParams(w > 0 ? dp(w) : w, h > 0 ? dp(h) : h, weight));
    }

    void fill(LinearLayout row, View v) { add(row, v, 0, WRAP_CONTENT, 1); }

    void gap(LinearLayout l, int n) {
        boolean row = l.getOrientation() == LinearLayout.HORIZONTAL;
        add(l, new View(ctx), row ? n : 1, row ? 1 : n, 0);
    }

    void divider(LinearLayout l, int space) {
        gap(l, space);
        View line = new View(ctx);
        line.setBackgroundColor(0xffe9efec);
        l.addView(line, MATCH_PARENT, Math.max(1, dp(1) / 2));
        gap(l, space);
    }

    ScrollView scroll(LinearLayout items) {
        ScrollView s = new ScrollView(ctx);
        s.setVerticalScrollBarEnabled(false);
        s.addView(items, MATCH_PARENT, WRAP_CONTENT);
        return s;
    }

    TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(value);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(dp(2), 1f);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return t;
    }

    TextView line(String value, int size, int color, boolean bold) {
        TextView t = text(value, size, color, bold);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    void touch(View v, int bg, int radius, Runnable action) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x23115e50),
                box(bg, radius, 0), box(WHITE, radius, 0)));
        v.setFocusable(true);
        v.setOnClickListener(x -> action.run());
    }

    TextView button(String title, int bg, int ink, Runnable onClick) {
        TextView v = line(title, 15, ink, true);
        v.setGravity(Gravity.CENTER);
        pad(v, 16, 0);
        v.setMinHeight(dp(46));
        touch(v, bg, 14, onClick);
        return v;
    }

    ImageView icon(String path, int color, int bg, int padding) {
        ImageView v = new ImageView(ctx);
        v.setImageDrawable(new Glyph(path, color));
        v.setBackground(box(bg, 14, 0));
        pad(v, padding, padding);
        return v;
    }

    ImageView action(String path, String desc, Runnable action) {
        ImageView v = icon(path, INK, 0, 12);
        v.setContentDescription(desc);
        touch(v, 0, 22, action);
        return v;
    }

    LinearLayout bar(String title, Runnable back) {
        LinearLayout l = row();
        pad(l, 6, 5);
        add(l, action(Glyph.BACK, "返回", back), 48, 48, 0);
        gap(l, 4);
        fill(l, line(title, 20, INK, true));
        return l;
    }

    EditText field(LinearLayout parent, String label, String value, String hint, int inputType) {
        TextView t = text(label, 13, MUTED, true);
        parent.addView(t);
        gap(parent, 6);
        EditText e = new EditText(ctx);
        e.setSingleLine();
        e.setTextSize(15);
        e.setTextColor(INK);
        e.setHintTextColor(0xff83968e);
        e.setHint(hint);
        e.setInputType(inputType == 0 ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS : inputType);
        e.setText(value);
        e.setId(View.generateViewId());
        t.setLabelFor(e.getId());
        e.setSaveEnabled(false);
        e.setMinHeight(dp(46));
        e.setBackground(box(FIELD, 12, BORDER));
        e.setOnFocusChangeListener((v, focus) -> v.setBackground(box(focus ? WHITE : FIELD, 12,
                focus ? GREEN : BORDER)));
        pad(e, 12, 8);
        parent.addView(e, MATCH_PARENT, WRAP_CONTENT);
        return e;
    }
}
