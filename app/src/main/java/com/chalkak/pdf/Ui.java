package com.chalkak.pdf;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

final class Ui {
    static final int BG = 0xff101b23, SURFACE = 0xff20313c, OUTLINE = 0xff40515b;
    static final int TEXT = 0xfff2f7fa, MUTED = 0xffb7c9d2, MINT = 0xff80f2cf;
    static final int INK = 0xff07392f, WARN = 0xffffd39c, RED = 0xffffb5ab;
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    enum Icon { SCAN, FLASH, BACK, ADD, SAVE, SHARE, CROP, ROTATE, TONE, RETAKE, CHECK, PEN, MORE, TRASH, OPEN }

    private final Context ctx;
    final float density;

    Ui(Context ctx) {
        this.ctx = ctx;
        density = ctx.getResources().getDisplayMetrics().density;
    }

    int dp(float n) { return Math.round(n * density); }

    LinearLayout box(boolean horizontal) {
        LinearLayout b = new LinearLayout(ctx);
        b.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    LinearLayout.LayoutParams lp(int width, int height, float weight) {
        return new LinearLayout.LayoutParams(width, height, weight);
    }

    void space(LinearLayout parent, int amount) {
        boolean row = parent.getOrientation() == LinearLayout.HORIZONTAL;
        parent.addView(new Space(ctx), row ? dp(amount) : 1, row ? 1 : dp(amount));
    }

    void pad(View v, int x, int y) { v.setPadding(dp(x), dp(y), dp(x), dp(y)); }

    TextView text(String label, int sp, int color, boolean medium) {
        TextView t = new TextView(ctx);
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        t.setLineSpacing(dp(2), 1);
        return t;
    }

    GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    void asButton(View control) {
        control.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName(Button.class.getName());
            }
        });
    }

    void action(View view, int background, int radius, Runnable onClick) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2dffffff),
                rounded(background, radius), rounded(0xffffffff, radius)));
        view.setFocusable(true);
        view.setClickable(true);
        asButton(view);
        view.setOnClickListener(v -> onClick.run());
    }

    View button(String label, Icon icon, boolean primary, Runnable action) {
        int fg = primary ? INK : TEXT;
        LinearLayout button = box(true);
        TextView t = text(label, 16, fg, true);
        if (icon != null) leading(t, icon, fg, 20);
        button.setMinimumHeight(dp(56));
        button.setMinimumWidth(dp(48));
        action(button, primary ? MINT : SURFACE, 18, action);
        pad(button, 10, 10);
        button.addView(t, WRAP, WRAP);
        button.setContentDescription(label);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return button;
    }

    TextView tool(String label, Icon icon, Runnable action) {
        TextView t = text(label, 13, TEXT, true);
        t.setCompoundDrawables(null, glyph(icon, TEXT, 23), null, null);
        t.setCompoundDrawablePadding(dp(5));
        t.setMinHeight(dp(60));
        t.setMinWidth(dp(64));
        action(t, Color.TRANSPARENT, 14, action);
        pad(t, 5, 6);
        return t;
    }

    TextView link(String label, Icon icon, Runnable action) {
        TextView t = text(label, 14, MINT, true);
        if (icon != null) leading(t, icon, MINT, 18);
        t.setMinHeight(dp(48));
        t.setMinWidth(dp(48));
        action(t, Color.TRANSPARENT, 16, action);
        pad(t, 9, 6);
        return t;
    }

    void leading(TextView t, Icon icon, int color, int size) {
        t.setCompoundDrawables(glyph(icon, color, size), null, null, null);
        t.setCompoundDrawablePadding(dp(6));
    }

    ImageButton icon(Icon icon, String description, Runnable action) {
        ImageButton b = new ImageButton(ctx);
        b.setImageDrawable(glyph(icon, TEXT, 24));
        b.setContentDescription(description);
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setMinimumWidth(dp(48));
        b.setMinimumHeight(dp(48));
        action(b, Color.TRANSPARENT, 24, action);
        return b;
    }

    Drawable glyph(Icon icon, int color, int size) {
        Drawable d = new Glyph(icon, color, dp(size));
        d.setBounds(0, 0, dp(size), dp(size));
        return d;
    }

    void pair(LinearLayout parent, View left, View right) {
        float font = ctx.getResources().getConfiguration().fontScale;
        boolean stacked = font > 1.27f || ctx.getResources().getConfiguration().screenWidthDp < 330;
        LinearLayout actions = box(!stacked);
        actions.addView(left, lp(stacked ? MATCH : 0, WRAP, stacked ? 0 : 1));
        space(actions, 10);
        actions.addView(right, lp(stacked ? MATCH : 0, WRAP, stacked ? 0 : 1.14f));
        parent.addView(actions, MATCH, WRAP);
    }

    private static final class Glyph extends Drawable {
        final Icon icon;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int size;

        Glyph(Icon icon, int color, int size) {
            this.icon = icon;
            this.size = size;
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.85f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        private void line(Canvas c, float... xy) {
            Path path = new Path();
            path.moveTo(xy[0], xy[1]);
            for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i+1]);
            c.drawPath(path, p);
        }

        @Override public void draw(Canvas c) {
            c.save();
            Rect bounds = getBounds();
            c.translate(bounds.left, bounds.top);
            c.scale(bounds.width() / 24f, bounds.height() / 24f);
            switch (icon) {
                case SCAN:
                case CROP:
                    for (int k = 0; k < 4; k++) {
                        line(c, 3,8, 3,3, 8,3);
                        c.rotate(90, 12,12);
                    }
                    if (icon == Icon.SCAN) line(c, 6,12, 18,12);
                    else c.drawRect(8,8,16,16,p);
                    break;
                case FLASH: line(c,13,2, 4,14, 11,14, 10,22, 20,9, 13,9, 13,2); break;
                case BACK: line(c,11,5, 4,12, 11,19); line(c,5,12, 21,12); break;
                case ADD: line(c,12,4,12,20); line(c,4,12,20,12); break;
                case SAVE: line(c,12,3,12,15); line(c,7,10,12,15,17,10); line(c,4,16,4,20,20,20,20,16); break;
                case SHARE:
                    c.drawCircle(5,12,2.7f,p); c.drawCircle(18,5,2.7f,p); c.drawCircle(18,19,2.7f,p);
                    line(c,7.5f,10.5f,15.5f,6.5f); line(c,7.5f,13.5f,15.5f,17.5f); break;
                case ROTATE: c.drawArc(4,4,20,20,-91,286,false,p); line(c,17,1.5f,21,5.5f,16.5f,9); line(c,12,4,20,4); break;
                case TONE:
                    c.drawCircle(12,12,9,p); p.setStyle(Paint.Style.FILL);
                    c.drawArc(3,3,21,21,-90,180,true,p); p.setStyle(Paint.Style.STROKE); break;
                case RETAKE:
                    line(c,2,8,7,8,9,5,15,5,17,8,22,8,22,20,2,20,2,8); c.drawCircle(12,13.5f,3.6f,p); break;
                case CHECK: line(c,4,12,10,18,21,6); break;
                case PEN: line(c,4,15,16,3,21,8,9,20,3,21,4,15); line(c,14,5,19,10); break;
                case MORE: for (int i = 5; i < 21; i += 7) c.drawCircle(12,i,1,p); break;
                case TRASH: line(c,3,6,21,6); line(c,6,6,7,21,17,21,18,6); line(c,9,6,9,3,15,3,15,6); break;
                case OPEN: line(c,19,13,19,20,4,20,4,5,11,5); line(c,14,3,21,3,21,10); line(c,21,3,11,13); break;
            }
            c.restore();
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @SuppressWarnings("deprecation")
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
