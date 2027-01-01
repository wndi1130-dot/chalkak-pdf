package com.chalkak.pdf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.Executor;

import static com.chalkak.pdf.Ui.*;

/** Two-column tray. A recycled cell may only show pixels belonging to its current page. */
final class ArchiveGrid extends BaseAdapter {
    interface Actions {
        void toggle(Page page);
        void edit(int index);
    }

    private final Ui ui;
    private final Context context;
    private final Shelf store;
    private final Draft archive;
    private final Actions actions;
    private final Executor worker;
    private final LruCache<String, Bitmap> cache = new LruCache<>(18);
    private final Map<String, Integer> order = new HashMap<>();
    private volatile boolean disposed;

    ArchiveGrid(Context context, Shelf store, Draft archive, Executor worker, Actions actions) {
        this.context = context;
        this.ui = new Ui(context);
        this.store = store;
        this.archive = archive;
        this.worker = worker;
        this.actions = actions;
    }

    void dispose() {
        disposed = true;
        cache.evictAll();
    }

    void refresh(Selection selection) {
        order.clear();
        int position = 0;
        for (Page item : selection.chosen(archive).pages) order.put(item.id, ++position);
        notifyDataSetChanged();
    }

    @Override public int getCount() { return archive.size(); }
    @Override public Page getItem(int index) { return archive.pages.get(index); }
    @Override public long getItemId(int index) { return index; }

    private final class Tile {
        final LinearLayout panel = ui.box(false);
        final FrameLayout thumbnail = new FrameLayout(context);
        final ImageView image = new ImageView(context);
        final TextView badge = ui.text("", 14, INK, true);
        final TextView check = ui.text("! 확인", 12, INK, true);
        final TextView number = ui.text("", 14, TEXT, true);
        final TextView edit = ui.link("편집", null, () -> actions.edit(index()));
        volatile String pageId;
        int item;
        int index() { return item; }

        Tile() {
            panel.setTag(this);
            number.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int scale = context.getResources().getConfiguration().fontScale > 1.4f ? 245 : 224;
            panel.setLayoutParams(new GridView.LayoutParams(MATCH, ui.dp(scale)));
            panel.setBackground(ui.rounded(SURFACE, 16));
            ui.pad(panel, 5, 2);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            thumbnail.addView(image, MATCH, MATCH);
            check.setBackground(ui.rounded(WARN, 9));
            check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            ui.pad(check, 6, 4);
            FrameLayout.LayoutParams flag = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.START | Gravity.TOP);
            flag.topMargin = flag.leftMargin = ui.dp(6);
            thumbnail.addView(check, flag);
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams badgeSize = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.END | Gravity.TOP);
            badge.setMinWidth(ui.dp(31));
            badge.setMinHeight(ui.dp(31));
            ui.pad(badge, 5, 3);
            badgeSize.topMargin = badgeSize.rightMargin = ui.dp(5);
            thumbnail.addView(badge, badgeSize);
            ui.action(thumbnail, Color.TRANSPARENT, 12, () -> actions.toggle(getItem(index())));
            panel.addView(thumbnail, ui.lp(MATCH, 0, 1));
            LinearLayout labels = ui.box(true);
            labels.addView(number, ui.lp(0, WRAP, 1));
            labels.addView(edit, WRAP, WRAP);
            panel.addView(labels, MATCH, WRAP);
        }

        void bind(int index) {
            item = index;
            Page page = getItem(index);
            Integer pos = order.get(page.id);
            boolean selected = pos != null;
            number.setText(context.getString(R.string.page_number,index+1));
            edit.setContentDescription(context.getString(R.string.edit_page,index+1));
            check.setVisibility(page.needsCheck() ? View.VISIBLE : View.GONE);
            thumbnail.setContentDescription((index + 1) + "번 사진, " + (selected ? pos + "번째 선택됨" : "선택 안 됨")
                    + (page.needsCheck() ? ", 테두리나 흐림 확인 필요" : ""));
            thumbnail.setSelected(selected);
            GradientDrawable outline = ui.rounded(Color.TRANSPARENT, 16);
            outline.setStroke(ui.dp(2), selected ? MINT : SURFACE);
            panel.setForeground(outline);
            GradientDrawable dot = ui.rounded(selected ? MINT : 0xa0192a33, 18);
            dot.setStroke(ui.dp(2), selected ? MINT : Color.WHITE);
            badge.setBackground(dot);
            badge.setText(selected ? String.valueOf(pos) : "");
            if (page.id.equals(pageId)) return;
            pageId = page.id;
            Bitmap preview = cache.get(page.id);
            image.setImageBitmap(preview);
            if (preview != null) return;
            worker.execute(() -> {
                if (disposed || !page.id.equals(pageId)) return;
                try {
                    Bitmap b = Imaging.render(store.source(page), page, 360);
                    image.post(() -> {
                        if (disposed) { b.recycle(); return; }
                        cache.put(page.id, b);
                        if (page.id.equals(pageId)) image.setImageBitmap(b);
                    });
                } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
                    image.post(() -> { if (page.id.equals(pageId)) pageId = null; });
                }
            });
        }
    }

    @Override public View getView(int position, View view, ViewGroup parent) {
        Tile tile = view == null ? new Tile() : (Tile) view.getTag();
        tile.bind(position);
        return tile.panel;
    }
}
