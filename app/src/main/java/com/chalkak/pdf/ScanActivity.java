package com.chalkak.pdf;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import android.window.OnBackInvokedDispatcher;

import java.io.IOException;
import java.util.concurrent.*;

import static com.chalkak.pdf.Ui.*;

public final class ScanActivity extends Activity {
    enum Screen { STARTING, CAMERA, PERMISSION, REVIEW, CROP, SAVING, DONE, PROBLEM }
    private static final int CAMERA_PERMISSION = 12;
    private static final ThreadPoolExecutor DOCUMENTS = new ThreadPoolExecutor(0, 1, 20L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), r -> new Thread(r, "document-io"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private Ui ui;
    private FrameLayout host;
    private LinearLayout root;
    private CameraFeed feed;
    private TextureView preview;
    private float lensRatio = 0.75f;
    private DocumentView guide;
    private View shutter;
    private ImageButton light;
    private TextView hint;
    private boolean active, retaking, requesting, capturing, busy, stateCaptured;
    private volatile int version;
    private Shelf shelf;
    private Library library;
    private Library.Saved saved;
    private Draft draft = Draft.EMPTY;
    private Draft undo;
    private long undoUntil;
    private Screen screen = Screen.STARTING;
    private DocumentView document;

    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        shelf = new Shelf(this);
        library = new Library(getContentResolver(), shelf);
        host = new FrameLayout(this);
        host.setBackgroundColor(BG);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        host.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(host);
        if (Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        if (state != null && state.containsKey("result.uri")) {
            saved = new Library.Saved(Uri.parse(state.getString("result.uri")), state.getString("result.name"),
                    state.getInt("result.count"), state.getLong("result.bytes"));
        }
        restore();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        stateCaptured = true;
        if (screen == Screen.DONE && saved != null) {
            out.putString("result.uri", saved.uri.toString());
            out.putString("result.name", saved.name);
            out.putInt("result.count", saved.count);
            out.putLong("result.bytes", saved.bytes);
        }
        super.onSaveInstanceState(out);
    }

    private void acceptResult() {
        if (screen == Screen.DONE && active && !stateCaptured) DOCUMENTS.execute(library::acknowledge);
    }

    private void restore() {
        page(Screen.STARTING);
        root.addView(new ProgressBar(this));
        work(() -> {
            Library.Saved prior = library.recover();
            Draft restored = shelf.read();
            shelf.prune(restored);
            return new Restore(restored, prior);
        }, result -> {
            draft = result.draft;
            if (result.saved != null) { done(result.saved); return; }
            if (draft.size() == 0 && saved != null) { done(saved); return; }
            if (draft.size() == 0) camera(false);
            else {
                review();
                new AlertDialog.Builder(this).setTitle("저장하지 않은 스캔 " + draft.size() + "장")
                        .setMessage("마지막으로 보던 페이지부터 이어서 작업할 수 있어요.")
                        .setPositiveButton("이어서 보기", null)
                        .setNegativeButton("삭제", (d, i) -> discard()).show();
            }
        }, () -> problem("스캔을 불러오지 못했어요", "임시 사진은 보관 중이에요. 저장공간을 확인해 주세요.", this::restore));
    }

    private static final class Restore {
        final Draft draft;
        final Library.Saved saved;
        Restore(Draft draft, Library.Saved saved) { this.draft = draft; this.saved = saved; }
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        stateCaptured = false;
        acceptResult();
        if (screen == Screen.PERMISSION && allowed()) camera(retaking);
        else if (screen == Screen.CAMERA && !busy) connect();
    }

    @Override protected void onPause() {
        active = false;
        closeFeed();
        super.onPause();
    }

    @Override protected void onDestroy() {
        version++;
        closeFeed();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void closeFeed() {
        if (feed != null) { feed.close(); feed = null; }
        capturing = false;
    }

    private boolean allowed() { return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED; }

    private void requestCamera() {
        if (requesting) return;
        requesting = true;
        getPreferences(MODE_PRIVATE).edit().putBoolean("asked", true).apply();
        requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != CAMERA_PERMISSION) return;
        requesting = false;
        if (allowed()) camera(retaking);
        else permission();
    }

    private void permission() {
        page(Screen.PERMISSION);
        welcome(Icon.RETAKE, "카메라로 문서 스캔", "종이를 찍으면 모서리를 찾아 반듯하게 펴요.\n사진 보정은 이 휴대폰에서 끝나요.");
        boolean settings = getPreferences(MODE_PRIVATE).getBoolean("asked", false)
                && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA);
        root.addView(ui.button(settings ? "카메라 설정 열기" : "카메라 허용", null, true, () -> {
            if (!settings) requestCamera();
            else {
                try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null))); }
                catch (ActivityNotFoundException e) { toast("설정에서 카메라 권한을 허용해 주세요."); }
            }
        }), MATCH, WRAP);
        if (draft.size() > 0) root.addView(ui.link("검토로 돌아가기", Icon.BACK, this::review));
        ui.space(root, 20);
    }

    private void page(Screen next) {
        version++;
        closeFeed();
        screen = next;
        document = null;
        preview = null;
        guide = null;
        hint = null;
        light = null;
        shutter = null;
        host.removeAllViews();
        root = ui.box(false);
        root.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(12));
        host.addView(root, MATCH, MATCH);
    }

    private void welcome(Icon icon, String title, String subtitle) {
        LinearLayout box = ui.box(false);
        ImageView mark = new ImageView(this);
        mark.setImageDrawable(ui.glyph(icon, MINT, 46));
        box.addView(mark, ui.dp(54), ui.dp(54));
        ui.space(box, 18);
        box.addView(ui.text(title, 23, TEXT, true));
        ui.space(box, 12);
        box.addView(ui.text(subtitle, 15, MUTED, false));
        root.addView(box, ui.lp(MATCH, 0, 1));
    }

    private void problem(String title, String message, Runnable retry) {
        page(Screen.PROBLEM);
        welcome(Icon.SCAN, title, message);
        root.addView(ui.button("다시 시도", null, true, retry), MATCH, WRAP);
        if (draft.size() > 0) root.addView(ui.link("검토로 돌아가기", Icon.BACK, this::review));
    }

    private LinearLayout top() {
        LinearLayout bar = ui.box(true);
        bar.setMinimumHeight(ui.dp(54));
        root.addView(bar, MATCH, WRAP);
        return bar;
    }

    private void camera(boolean replace) {
        if (busy || capturing) return;
        retaking = replace;
        if (!allowed()) {
            permission();
            if (!getPreferences(MODE_PRIVATE).getBoolean("asked", false)) requestCamera();
            return;
        }
        page(Screen.CAMERA);
        LinearLayout bar = top();
        TextView brand = ui.text("찰칵 PDF", 19, TEXT, true);
        ui.leading(brand, Icon.SCAN, MINT, 24);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(brand, ui.lp(0, WRAP, 1));
        if (draft.size() > 0) bar.addView(ui.text(replace ? (draft.index + 1) + "쪽 재촬영" : draft.size() + "장", 14, MUTED, true));
        light = ui.icon(Icon.FLASH, "조명 켜기", () -> {
            if (feed == null || capturing) return;
            boolean on = feed.toggleTorch();
            if (light == null) return;
            light.setImageDrawable(ui.glyph(Icon.FLASH, on ? MINT : TEXT, 24));
            light.setContentDescription(on ? "조명 끄기" : "조명 켜기");
        });
        light.setVisibility(View.INVISIBLE);
        bar.addView(light, ui.dp(48), ui.dp(48));

        FrameLayout stage = new FrameLayout(this);
        FrameLayout lens = new FrameLayout(this);
        lens.setBackground(ui.rounded(0xff070d12, 22));
        lens.setClipToOutline(true);
        preview = new TextureView(this);
        guide = new DocumentView(this, DocumentView.Use.LIVE);
        lens.addView(preview, MATCH, MATCH);
        lens.addView(guide, MATCH, MATCH);
        stage.addView(lens, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));
        stage.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> fitLens(stage, lens));
        root.addView(stage, ui.lp(MATCH, 0, 1));
        hint = ui.text("카메라 준비 중", 15, MUTED, true);
        ui.pad(hint, 0, 10);
        root.addView(hint, MATCH, WRAP);
        FrameLayout controls = new FrameLayout(this);
        shutter = new View(this);
        GradientDrawable circle = ui.rounded(MINT, 44);
        circle.setStroke(ui.dp(5), BG);
        shutter.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x55000000), circle, ui.rounded(Color.WHITE, 44)));
        shutter.setOnClickListener(v -> takePhoto());
        shutter.setContentDescription("문서 촬영");
        shutter.setFocusable(true);
        shutter.setEnabled(false);
        shutter.setAlpha(0.45f);
        FrameLayout ring = new FrameLayout(this);
        GradientDrawable rim = ui.rounded(Color.TRANSPARENT, 48);
        rim.setStroke(ui.dp(2), MINT);
        ring.setBackground(rim);
        ring.addView(shutter, new FrameLayout.LayoutParams(ui.dp(76), ui.dp(76), Gravity.CENTER));
        controls.addView(ring, new FrameLayout.LayoutParams(ui.dp(80), ui.dp(80), Gravity.CENTER));
        if (draft.size() > 0) {
            TextView review = ui.link("검토로", Icon.BACK, this::review);
            controls.addView(review, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.START | Gravity.CENTER_VERTICAL));
        }
        root.addView(controls, MATCH, ui.dp(98));
        connect();
    }

    private void fitLens(FrameLayout stage, FrameLayout lens) {
        int width = Math.max(1, Math.min(stage.getWidth(), Math.round(stage.getHeight() * lensRatio)));
        int height = Math.max(1, Math.round(width / lensRatio));
        if (lens.getLayoutParams().width != width || lens.getLayoutParams().height != height)
            lens.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
    }

    private void connect() {
        if (!active || feed != null || screen != Screen.CAMERA || busy) return;
        if (!allowed()) { permission(); return; }
        shutter.setEnabled(false);
        shutter.setAlpha(0.45f);
        light.setVisibility(View.INVISIBLE);
        light.setImageDrawable(ui.glyph(Icon.FLASH, TEXT, 24));
        light.setContentDescription("조명 켜기");
        hint.setText("카메라 준비 중");
        feed = new CameraFeed(this, preview, new CameraFeed.Events() {
            @Override public void aspect(float ratio) {
                lensRatio = ratio;
                FrameLayout lens = (FrameLayout) preview.getParent();
                fitLens((FrameLayout) lens.getParent(), lens);
            }
            @Override public void ready(boolean hasFlash) {
                shutter.setEnabled(true);
                shutter.setAlpha(1f);
                light.setVisibility(hasFlash ? View.VISIBLE : View.INVISIBLE);
                hint.setText("종이 전체가 보이게 맞춰 주세요");
            }
            @Override public void outline(Quad quad) {
                guide.outline(quad);
                hint.setText(quad == null ? "종이 전체가 보이게 맞춰 주세요" : "테두리를 찾았어요. 찍어 주세요");
                hint.setTextColor(quad == null ? MUTED : MINT);
            }
            @Override public void captured(byte[] jpeg) {
                capturing = false;
                accept(jpeg);
            }
            @Override public void failed() {
                problem("카메라를 열 수 없어요", "카메라 사용이 가능한지 확인해 주세요.\n앞서 찍은 페이지는 그대로 있어요.", () -> camera(retaking));
            }
        });
        feed.start();
    }

    private void takePhoto() {
        if (feed == null || busy || capturing || !shutter.isEnabled()) return;
        if (!retaking && draft.size() >= Draft.LIMIT) { toast("한 파일에 100장까지 저장할 수 있어요."); return; }
        if (feed.shoot()) {
            capturing = true;
            shutter.setEnabled(false);
            hint.setText("촬영 중");
        }
    }

    void accept(byte[] jpeg) {
        if (busy) return;
        final Draft before = draft;
        final boolean replace = retaking;
        page(Screen.STARTING);
        root.addView(new ProgressBar(this));
        ui.space(root, 16);
        root.addView(ui.text("문서 보정 중", 16, TEXT, true));
        work(() -> shelf.capture(before, replace, jpeg), next -> {
            draft = next;
            retaking = false;
            if (replace) {
                undo = before;
                undoUntil = SystemClock.elapsedRealtime() + 8000;
            }
            review();
        }, () -> problem("사진을 처리하지 못했어요", "저장공간을 확인하고 다시 찍어 주세요.", () -> camera(replace)));
    }

    private void review() {
        if (busy || capturing) return;
        if (draft.size() == 0) { camera(false); return; }
        page(Screen.REVIEW);
        retaking = false;
        LinearLayout bar = top();
        bar.addView(ui.icon(Icon.BACK, "검토 나가기", this::exitDraft), ui.dp(48), ui.dp(48));
        TextView title = ui.text(draft.size() == 1 ? "스캔 확인" : (draft.index + 1) + " / " + draft.size() + "쪽", 18, TEXT, true);
        bar.addView(title, ui.lp(0, WRAP, 1));
        bar.addView(ui.link("재촬영", Icon.RETAKE, () -> camera(true)));
        if (draft.size() > 1) bar.addView(ui.icon(Icon.MORE, "페이지 순서와 삭제", this::pageMenu), ui.dp(48), ui.dp(48));
        document = new DocumentView(this, DocumentView.Use.PREVIEW);
        root.addView(document, ui.lp(MATCH, 0, 1));
        Page selected = draft.current();
        render(selected, document, false);
        if (draft.size() > 1) thumbnails();
        if (undo != null && SystemClock.elapsedRealtime() < undoUntil) {
            TextView revert = ui.link("이전 사진 되돌리기", Icon.BACK, () -> {
                if (undo != null) update(undo);
            });
            root.addView(revert);
            int id = version;
            main.postDelayed(() -> {
                if (id == version) { revert.setVisibility(View.GONE); undo = null; }
            }, Math.max(0, undoUntil - SystemClock.elapsedRealtime()));
        } else {
            undo = null;
            if (selected.detected == null && selected.crop.equals(Quad.FULL)) {
                TextView t = ui.text("테두리를 못 찾아 사진 전체를 표시했어요", 13, WARN, false);
                ui.pad(t, 0, 4);
                root.addView(t, MATCH, WRAP);
            } else if (selected.blurry) {
                root.addView(ui.text("글자가 흐릴 수 있어요. 확대해 확인하세요", 13, WARN, false));
            }
        }
        LinearLayout tools = ui.box(true);
        tools.addView(ui.tool("테두리", Icon.CROP, this::crop), ui.lp(0, WRAP, 1));
        tools.addView(ui.tool("회전", Icon.ROTATE, () -> update(draft.replace(draft.current().rotate()))), ui.lp(0, WRAP, 1));
        TextView tone = ui.tool(selected.tone.title, Icon.TONE, () -> {
            Page current = draft.current();
            Page.Tone[] options = Page.Tone.values();
            update(draft.replace(current.tone(options[(current.tone.ordinal() + 1) % options.length])));
        });
        tone.setContentDescription("색상 변경, 현재 " + selected.tone.title);
        tools.addView(tone, ui.lp(0, WRAP, 1));
        root.addView(tools, MATCH, WRAP);
        ui.space(root, 8);
        ui.pair(root, ui.button("페이지 추가", Icon.ADD, false, () -> camera(false)),
                ui.button("PDF 저장", Icon.SAVE, true, this::export));
    }

    private void render(Page page, DocumentView target, boolean original) {
        int id = version;
        DOCUMENTS.execute(() -> {
            try {
                Bitmap b = original ? Imaging.render(shelf.source(page), page.crop(Quad.FULL).tone(Page.Tone.COLOR), 1600)
                        : Imaging.render(shelf.source(page), page, 1500);
                main.post(() -> {
                    if (!current(id)) { b.recycle(); return; }
                    target.show(b, original ? target.outline() : null);
                });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                main.post(() -> {
                    if (current(id) && !busy) problem("미리보기를 열 수 없어요", "사진은 임시 보관 중이에요.", this::review);
                });
            }
        });
    }

    private void thumbnails() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        LinearLayout strip = ui.box(true);
        scroll.addView(strip, WRAP, WRAP);
        int id = version;
        Runnable[] loaders = new Runnable[draft.size()];
        for (int i = 0; i < draft.size(); i++) {
            int index = i;
            Page page = draft.pages.get(i);
            FrameLayout tile = new FrameLayout(this);
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            tile.addView(image, MATCH, MATCH);
            TextView number = ui.text(String.valueOf(i + 1), 11, TEXT, true);
            number.setBackground(ui.rounded(0xdf132128, 6));
            ui.pad(number, 4, 2);
            tile.addView(number, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.END | Gravity.BOTTOM));
            ui.action(tile, SURFACE, 8, () -> { if (draft.index != index) update(draft.select(index)); });
            tile.setContentDescription((i + 1) + "쪽" + (i == draft.index ? " 선택됨" : ""));
            tile.setSelected(i == draft.index);
            ui.pad(tile, 4, 4);
            if (i == draft.index) {
                GradientDrawable frame = ui.rounded(Color.TRANSPARENT, 8);
                frame.setStroke(ui.dp(2), MINT);
                tile.setForeground(frame);
                tile.post(() -> scroll.scrollTo(Math.max(0, tile.getLeft() - scroll.getWidth()/2), 0));
            }
            strip.addView(tile, ui.dp(50), ui.dp(60));
            ui.space(strip, 6);
            Runnable fill = () -> DOCUMENTS.execute(() -> {
                if (id != version) return;
                try {
                    Bitmap b = Imaging.render(shelf.source(page), page, 164);
                    main.post(() -> { if (current(id)) image.setImageBitmap(b); else b.recycle(); });
                } catch (IOException | RuntimeException | OutOfMemoryError ignored) { /* Keep the number selectable. */ }
            });
            if (Math.abs(index - draft.index) <= 3) fill.run();
            else loaders[index] = fill;
        }
        Runnable refresh = () -> {
            if (!current(id)) return;
            int width = ui.dp(50) + ui.dp(6);
            int from = Math.max(0, scroll.getScrollX() / width - 1);
            int to = Math.min(loaders.length, (scroll.getScrollX() + scroll.getWidth()) / width + 2);
            for (int i = from; i < to; i++) {
                if (loaders[i] == null) continue;
                loaders[i].run();
                loaders[i] = null;
            }
        };
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> refresh.run());
        scroll.post(refresh);
        root.addView(scroll, MATCH, ui.dp(62));
    }

    private void pageMenu() {
        if (busy) return;
        String[] items = {"앞으로 이동", "뒤로 이동", "이 페이지 삭제"};
        new AlertDialog.Builder(this).setTitle((draft.index + 1) + "쪽").setItems(items, (d, i) -> {
            if (i == 2) {
                new AlertDialog.Builder(this).setTitle("이 페이지를 삭제할까요?")
                        .setNegativeButton("취소", null)
                        .setPositiveButton("삭제", (dialog, which) -> update(draft.remove())).show();
            } else {
                int next = draft.index + (i == 0 ? -1 : 1);
                if (next < 0 || next >= draft.size()) toast(i == 0 ? "첫 페이지예요." : "마지막 페이지예요.");
                else update(draft.move(next));
            }
        }).show();
    }

    void update(Draft next) {
        if (busy || capturing) return;
        work(() -> { shelf.save(next); shelf.prune(next); return next; }, savedDraft -> {
            draft = savedDraft;
            undo = null;
            review();
        }, () -> toast("변경을 저장하지 못했어요. 저장공간을 확인해 주세요."));
    }

    private void crop() {
        if (busy) return;
        page(Screen.CROP);
        LinearLayout bar = top();
        bar.addView(ui.link("취소", null, this::review));
        bar.addView(ui.text("테두리 조정", 18, TEXT, true), ui.lp(0, WRAP, 1));
        bar.addView(ui.link("전체", null, () -> document.outline(Quad.FULL)));
        document = new DocumentView(this, DocumentView.Use.CROP);
        root.addView(document, ui.lp(MATCH, 0, 1));
        Page p = draft.current();
        document.outline(p.crop.rotated(p.turns));
        render(p, document, true);
        TextView note = ui.text("네 모서리를 종이 끝에 맞춰 주세요", 14, MUTED, false);
        ui.pad(note, 0, 12);
        root.addView(note, MATCH, WRAP);
        ui.pair(root, ui.button("초기화", null, false, () -> document.outline(p.detected == null ? Quad.FULL : p.detected.rotated(p.turns))),
                ui.button("적용", Icon.CHECK, true, () -> {
                    if (document.loaded()) update(draft.replace(p.crop(document.outline().rotated(4 - p.turns))));
                }));
    }

    void export() {
        if (busy || capturing || draft.size() == 0 || screen != Screen.REVIEW) return;
        page(Screen.SAVING);
        Draft snapshot = draft;
        int id = version;
        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(snapshot.size());
        TextView info = ui.text("PDF 만드는 중", 18, TEXT, true);
        root.addView(info, MATCH, WRAP);
        ui.space(root, 18);
        root.addView(progress, MATCH, ui.dp(12));
        work(() -> library.save(snapshot, step -> main.post(() -> {
            if (current(id)) {
                info.setText("PDF 만드는 중  " + step + " / " + snapshot.size());
                progress.setProgress(step);
            }
        })), this::done, () -> {
            review();
            new AlertDialog.Builder(this).setTitle("PDF를 저장하지 못했어요")
                    .setMessage("스캔은 임시 보관 중이에요. 기기 저장공간과 다운로드 폴더를 확인해 주세요.")
                    .setNegativeButton("검토로", null)
                    .setPositiveButton("다시 시도", (d, i) -> export()).show();
        });
    }

    private void done(Library.Saved result) {
        saved = result;
        draft = Draft.EMPTY;
        undo = null;
        page(Screen.DONE);
        acceptResult();
        LinearLayout card = ui.box(false);
        ImageView check = new ImageView(this);
        check.setImageDrawable(ui.glyph(Icon.CHECK, INK, 30));
        check.setBackground(ui.rounded(MINT, 30));
        card.addView(check, ui.dp(52), ui.dp(52));
        ui.space(card, 18);
        card.addView(ui.text("PDF를 저장했어요", 24, TEXT, true));
        ui.space(card, 10);
        card.addView(ui.text("다운로드 / 찰칵 PDF", 15, MUTED, false));
        ui.space(card, 18);
        ImageView first = new ImageView(this);
        first.setScaleType(ImageView.ScaleType.FIT_CENTER);
        first.setContentDescription("저장한 PDF의 첫 페이지");
        card.addView(first, ui.lp(MATCH, 0, 1));
        int id = version;
        DOCUMENTS.execute(() -> {
            try {
                Bitmap cover = library.cover(result);
                main.post(() -> { if (current(id)) first.setImageBitmap(cover); else cover.recycle(); });
            } catch (IOException | RuntimeException | OutOfMemoryError ignored) { /* Actions remain available. */ }
        });
        ui.space(card, 12);
        TextView title = ui.text(result.name, 17, TEXT, true);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        card.addView(title, MATCH, WRAP);
        ui.space(card, 6);
        card.addView(ui.text(result.count + "장  ·  " + Formatter.formatShortFileSize(this, result.bytes), 14, MUTED, false));
        LinearLayout links = ui.box(true);
        links.addView(ui.link("열기", Icon.OPEN, () -> external(false)));
        ui.space(links, 12);
        links.addView(ui.link("이름 변경", Icon.PEN, this::rename));
        card.addView(links);
        ui.pad(card, 6, 18);
        root.addView(card, ui.lp(MATCH, 0, 1));
        ui.pair(root, ui.button("새 스캔", Icon.ADD, false, this::again),
                ui.button("공유", Icon.SHARE, true, () -> external(true)));
    }

    private void again() {
        if (busy) return;
        saved = null;
        camera(false);
    }

    private void rename() {
        if (busy) return;
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(72)});
        input.setText(saved.name.replaceFirst("(?i)\\.pdf$", ""));
        input.selectAll();
        input.setHint("파일 이름");
        new AlertDialog.Builder(this).setTitle("PDF 이름 변경").setView(input)
                .setNegativeButton("취소", null).setPositiveButton("변경", (d, i) -> {
                    String name = input.getText().toString();
                    Library.Saved old = saved;
                    work(() -> library.rename(old, name), this::done, () -> toast("다른 파일 이름을 입력해 주세요."));
                }).show();
    }

    static Intent fileIntent(Uri uri, boolean share) {
        Intent intent = new Intent(share ? Intent.ACTION_SEND : Intent.ACTION_VIEW);
        if (share) {
            intent.setType("application/pdf");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.setClipData(ClipData.newRawUri("PDF", uri));
        } else intent.setDataAndType(uri, "application/pdf");
        return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private void external(boolean share) {
        if (busy || saved == null) return;
        Intent intent = fileIntent(saved.uri, share);
        try { startActivity(share ? Intent.createChooser(intent, "PDF 공유") : intent); }
        catch (ActivityNotFoundException | SecurityException e) { toast("PDF를 열 수 있는 앱을 확인해 주세요."); }
    }

    private void back() {
        if (busy || capturing) return;
        switch (screen) {
            case CROP: review(); break;
            case REVIEW: exitDraft(); break;
            case CAMERA:
            case PERMISSION:
            case PROBLEM: if (draft.size() > 0) review(); else finish(); break;
            case DONE: again(); break;
            default: finish();
        }
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { back(); }

    private void exitDraft() {
        if (busy) return;
        new AlertDialog.Builder(this).setTitle("스캔을 나갈까요?")
                .setMessage("임시 보관하면 다음에 이어서 작업할 수 있어요.")
                .setNegativeButton("취소", null)
                .setNeutralButton("삭제", (d, i) -> discard())
                .setPositiveButton("임시 보관", (d, i) -> finish()).show();
    }

    private void discard() {
        new AlertDialog.Builder(this).setTitle("저장하지 않은 " + draft.size() + "장을 삭제할까요?")
                .setNegativeButton("취소", null)
                .setPositiveButton("삭제", (d, i) -> update(Draft.EMPTY)).show();
    }

    private interface Job<T> { T run() throws IOException; }
    private interface Done<T> { void accept(T value); }

    private <T> void work(Job<T> operation, Done<T> done, Runnable error) {
        if (busy) return;
        busy = true;
        int id = version;
        DOCUMENTS.execute(() -> {
            try {
                T value = operation.run();
                main.post(() -> {
                    if (current(id)) { busy = false; done.accept(value); }
                });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                main.post(() -> { if (current(id)) { busy = false; error.run(); } });
            }
        });
    }

    private boolean current(int id) { return version == id && !isFinishing() && !isDestroyed(); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
