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
    enum Screen { STARTING, CAMERA, PERMISSION, REVIEW, CROP, TRAY, SAVING, DONE, PROBLEM }
    private static final int CAMERA_PERMISSION = 12;
    private static final int PICK_DOCUMENTS = 13;
    private CancellationSignal importSignal;
    private java.util.List<Uri> queuedImport;
    private boolean continuous;
    private String recoveredPage;
    private ScanQuality.Advice currentHint = ScanQuality.Advice.SEARCH;
    private Draft recentlyRemoved;
    private Runnable retireRemoval;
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
    private int busyId = -1;
    private volatile int version;
    private Shelf shelf, archiveStore;
    private Library archiveLibrary;
    private Draft archive = Draft.EMPTY;
    private final Selection selection = new Selection();
    private ArchiveGrid archiveGrid;
    private int editing = -1;
    private boolean checkingPages;
    private String restoreCheckId;
    private boolean savedFromArchive, returnToArchive;
    private java.util.ArrayList<String> restoreSelection;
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
        archiveStore = shelf.archive();
        archiveLibrary = new Library(getContentResolver(), archiveStore);
        if (state != null) {
            continuous = state.getBoolean("continuous");
            returnToArchive = state.getBoolean("tray.open");
            restoreCheckId = state.getString("tray.check");
            savedFromArchive = state.getBoolean("tray.export");
            restoreSelection = state.getStringArrayList("tray.selection");
            selection.setTapOrder(state.getBoolean("tray.order"));
        }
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
        out.putBoolean("continuous", continuous);
        out.putBoolean("tray.open", screen == Screen.TRAY || editing >= 0 || (screen == Screen.SAVING && savedFromArchive));
        out.putBoolean("tray.export", savedFromArchive);
        if (selection.size() > 0) out.putStringArrayList("tray.selection", selection.ids());
        out.putBoolean("tray.order", selection.tapOrder());
        if (checkingPages && editing >= 0 && draft.size() > 0) out.putString("tray.check", draft.current().id);
        if (screen == Screen.DONE && saved != null) {
            out.putString("result.uri", saved.uri.toString());
            out.putString("result.name", saved.name);
            out.putInt("result.count", saved.count);
            out.putLong("result.bytes", saved.bytes);
        }
        super.onSaveInstanceState(out);
    }

    private void acceptResult() {
        if (screen == Screen.DONE && active && !stateCaptured) {
            Library owner = savedFromArchive ? archiveLibrary : library;
            DOCUMENTS.execute(owner::acknowledge);
        }
    }

    private void restore() {
        page(Screen.STARTING);
        root.addView(new ProgressBar(this));
        work(() -> {
            IncomingPages.clearInterrupted(getApplicationContext());
            Library.Saved prior = library.recover();
            Library.Saved collected = archiveLibrary.recover();
            Draft kept = archiveStore.read();
            archiveStore.prune(kept);
            Draft restored = shelf.restoreWorking(kept);
            return new Restore(restored, kept, prior != null ? prior : collected, prior == null && collected != null);
        }, result -> {
            draft = result.draft;
            archive = result.kept;
            if (restoreSelection != null) selection.restore(archive, restoreSelection);
            restoreSelection = null;
            if (result.saved != null) {
                savedFromArchive = result.fromTray;
                done(result.saved);
                return;
            }
            if (draft.size() == 0 && saved != null) { done(saved); return; }
            if (draft.size() == 0 && queuedImport != null) {
                java.util.List<Uri> files = queuedImport;
                queuedImport = null;
                importFiles(files);
                return;
            }
            if (draft.size() == 0 && returnToArchive) {
                returnToArchive = false;
                int index = restoreCheckId == null ? -1 : archive.position(restoreCheckId);
                restoreCheckId = null;
                if (index >= 0) {
                    editing = index;
                    checkingPages = true;
                    archive = archive.select(index);
                    draft = Draft.EMPTY.add(archive.current());
                    review();
                } else openTray();
                return;
            }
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
        final Draft kept;
        final boolean fromTray;
        Restore(Draft draft, Draft kept, Library.Saved saved, boolean fromTray) {
            this.draft = draft;
            this.kept = kept;
            this.saved = saved;
            this.fromTray = fromTray;
        }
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
        if (importSignal != null) importSignal.cancel();
        version++;
        closeFeed();
        if (archiveGrid != null) archiveGrid.dispose();
        main.removeCallbacksAndMessages(null);
        if (isFinishing()) DOCUMENTS.execute(PaperFinder::release);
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
        else if (archive.size() > 0) root.addView(ui.link("보관함 " + archive.size() + "장", null, this::openTray));
        if (draft.size() == 0) root.addView(ui.link("사진·PDF 가져오기", Icon.ADD, this::pickDocuments));
        ui.space(root, 20);
    }

    private void page(Screen next) {
        if (screen == Screen.TRAY && next != Screen.TRAY) finishRemoval();
        if (next != Screen.REVIEW && next != Screen.CROP) { undo = null; undoUntil = 0; }
        version++;
        closeFeed();
        if (archiveGrid != null) { archiveGrid.dispose(); archiveGrid = null; }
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
        else if (archive.size() > 0) root.addView(ui.link("보관함 " + archive.size() + "장", null, this::openTray));
    }

    private LinearLayout top() {
        LinearLayout bar = ui.box(true);
        bar.setMinimumHeight(ui.dp(54));
        root.addView(bar, MATCH, WRAP);
        return bar;
    }

    private void camera(boolean replace) {
        if (busy || capturing) return;
        if (editing >= 0) return;
        retaking = replace;
        if (!allowed()) {
            permission();
            if (!getPreferences(MODE_PRIVATE).getBoolean("asked", false)) requestCamera();
            return;
        }
        page(Screen.CAMERA);
        LinearLayout bar = top();
        boolean large = getResources().getConfiguration().fontScale > 1.35f;
        TextView brand = ui.text(large ? "찰칵" : "찰칵 PDF", 19, TEXT, true);
        brand.setContentDescription("찰칵 PDF");
        if (!large) ui.leading(brand, Icon.SCAN, MINT, 24);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(brand, ui.lp(0, WRAP, 1));
        if (draft.size() == 0) {
            Switch batch = new Switch(this);
            batch.setText(large ? "연속" : "연속 보관");
            batch.setContentDescription("선명한 문서 연속 보관");
            batch.setTextColor(continuous ? MINT : TEXT);
            batch.setTextSize(14);
            batch.setMinHeight(ui.dp(48));
            batch.setSwitchPadding(ui.dp(5));
            batch.setChecked(continuous);
            batch.setOnCheckedChangeListener((v, enabled) -> {
                continuous = enabled;
                v.setTextColor(enabled ? MINT : TEXT);
                toast(enabled ? "셔터를 누를 때마다 보관해요. 흐린 사진은 먼저 확인해요." : "촬영 후 한 장씩 확인해요.");
            });
            bar.addView(batch, WRAP, WRAP);
        }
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
        guide.meter = (x, y) -> feed != null && feed.meter(x, y);
        lens.addView(preview, MATCH, MATCH);
        lens.addView(guide, MATCH, MATCH);
        stage.addView(lens, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));
        stage.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> fitLens(stage, lens));
        root.addView(stage, ui.lp(MATCH, 0, 1));
        hint = ui.text("카메라 준비 중", 15, MUTED, true);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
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
        ui.asButton(shutter);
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
        if (draft.size() == 0) {
            int pending = archive.checksNeeded();
            String trayLabel = archive.size() == 0 || large ? "보관함" : "보관함 " + archive.size();
            TextView tray = ui.text(trayLabel, 14, pending > 0 ? WARN : MINT, true);
            tray.setMinHeight(ui.dp(52));
            tray.setMinWidth(ui.dp(80));
            tray.setContentDescription("보관함 " + archive.size() + "장 열기, 확인 필요 " + pending + "장");
            ui.action(tray, SURFACE, 18, this::openTray);
            ui.pad(tray, large ? 2 : 8, 6);
            controls.addView(tray, new FrameLayout.LayoutParams(ui.dp(94), WRAP, Gravity.START | Gravity.CENTER_VERTICAL));
        }
        if (draft.size() == 0) {
            TextView pick = ui.text("가져오기", 14, TEXT, true);
            pick.setContentDescription("사진이나 PDF 가져오기");
            pick.setMinHeight(ui.dp(52));
            ui.action(pick, SURFACE, 18, this::pickDocuments);
            ui.pad(pick, large ? 2 : 8, 6);
            controls.addView(pick, new FrameLayout.LayoutParams(ui.dp(94), WRAP, Gravity.END | Gravity.CENTER_VERTICAL));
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
        currentHint = ScanQuality.Advice.SEARCH;
        hint.setText("카메라 준비 중");
        hint.setTextColor(MUTED);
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
            }
            @Override public void guidance(ScanQuality.Advice advice) {
                if (advice == currentHint || capturing) return;
                currentHint = advice;
                hint.setText(advice.text);
                hint.setTextColor(advice == ScanQuality.Advice.READY ? MINT
                        : advice == ScanQuality.Advice.SEARCH ? MUTED : WARN);
            }
            @Override public void captured(byte[] jpeg) {
                capturing = false;
                accept(jpeg, feed == null ? null : feed.confirmedPreview());
            }
            @Override public void recovered(Bitmap frame, int rotation, Quad outline) {
                capturing = false;
                if (!active || busy || screen != Screen.CAMERA) { frame.recycle(); return; }
                Quad visible = guide == null ? null : guide.outline();
                // The viewfinder freezes on the user's shutter press. Its outline is only a
                // proposal: Imaging rechecks alignment against the recovered pixels.
                Quad sourceHint = outline != null ? outline : (visible == null ? null : visible.rotated(rotation / 90));
                acceptFrame(() -> Imaging.encodeRecovery(frame, rotation), sourceHint, true);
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

    void accept(byte[] jpeg) { accept(jpeg, null); }

    private void accept(byte[] jpeg, Quad previewCorners) {
        acceptFrame(() -> jpeg, previewCorners, false);
    }

    private void acceptFrame(Job<byte[]> image, Quad previewCorners, boolean recovered) {
        if (busy) return;
        final Draft before = draft;
        final boolean replace = retaking;
        page(Screen.STARTING);
        root.addView(new ProgressBar(this));
        ui.space(root, 16);
        root.addView(ui.text("문서 보정 중", 16, TEXT, true));
        work(() -> shelf.capture(before, replace, image.run(), previewCorners, recovered), next -> {
            draft = next;
            recoveredPage = recovered ? draft.current().id : null;
            retaking = false;
            undo = null;
            if (replace) {
                undo = before;
                undoUntil = SystemClock.elapsedRealtime() + 8000;
            }
            Page page = draft.current();
            if (continuous && !replace && before.size() == 0 && ScanQuality.canKeep(page)
                    && currentHint == ScanQuality.Advice.READY) {
                storeDraft();
            } else {
                review();
            }
        }, () -> problem("사진을 처리하지 못했어요", "저장공간을 확인하고 다시 찍어 주세요.", () -> camera(replace)));
    }

    private void review() {
        if (busy || capturing) return;
        if (draft.size() == 0) { camera(false); return; }
        // Reordering retains the exact immutable Page. An edit or a different selection
        // creates a different page, so it must get a fresh render.
        DocumentView retained = screen == Screen.REVIEW && document != null && document.loaded()
                && document.getTag() == draft.current() ? document : null;
        if (retained != null) root.removeView(retained);
        page(Screen.REVIEW);
        retaking = false;
        LinearLayout bar = top();
        bar.addView(ui.icon(Icon.BACK, "검토 나가기", this::back), ui.dp(48), ui.dp(48));
        Page selected = draft.current();
        boolean compact = getResources().getConfiguration().fontScale > 1.35f;
        String caption = editing >= 0 ? (editing + 1) + "번" : draft.size() > 1
                ? (draft.index + 1) + "/" + draft.size() : "스캔 확인";
        if (!compact || (!selected.canCompare() && draft.size() == 1)) {
            TextView title = ui.text(caption, 16, TEXT, true);
            title.setSingleLine();
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            bar.addView(title, ui.lp(0, WRAP, 1));
        } else bar.addView(new Space(this), ui.lp(0, 1, 1));
        if (selected.canCompare()) {
            TextView whole = ui.link(selected.priorCrop == null ? "원본 전체" : "보정 복귀", null, this::wholeOrPrevious);
            whole.setContentDescription(selected.priorCrop == null
                    ? "사진 전체와 원래 색으로 변경" : "이전 테두리와 색상으로 되돌리기");
            bar.addView(whole, WRAP, WRAP);
        }
        if (editing < 0) bar.addView(ui.icon(Icon.RETAKE, "재촬영", () -> camera(true)), ui.dp(48), ui.dp(48));
        if (draft.size() > 1) bar.addView(ui.icon(Icon.MORE, "페이지 순서와 삭제", this::pageMenu), ui.dp(48), ui.dp(48));
        document = retained != null ? retained : new DocumentView(this, DocumentView.Use.PREVIEW);
        document.setTag(selected);
        root.addView(document, ui.lp(MATCH, 0, 1));
        if (retained == null) render(selected, document, false);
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
        } else undo = null;
        if (selected.priorCrop != null) {
            root.addView(ui.text(selected.tone == Page.Tone.COLOR ? "원본 전체를 저장해요"
                    : "원본 전체에 " + selected.tone.title + " 보정을 적용해요", 13, MUTED, false));
        } else if (selected.needsCheck()) {
            if (selected.id.equals(recoveredPage)) {
                root.addView(ui.text("촬영 화면으로 복구했어요. 글자를 확대해 확인하세요", 13, WARN, false));
            } else if (selected.detected == null && selected.crop.equals(Quad.FULL)) {
                TextView t = ui.link("원본 전체를 남겼어요 · 테두리 찾기", null, this::crop);
                t.setTextColor(WARN);
                root.addView(t, MATCH, WRAP);
            } else if (selected.review) {
                TextView warning = ui.link("가장자리를 확인해 주세요 · 테두리 조정", null, this::crop);
                warning.setTextColor(WARN);
                root.addView(warning, MATCH, WRAP);
            } else if (selected.blurry) {
                root.addView(ui.text("글자가 흐릴 수 있어요. 확대해 확인하세요", 13, WARN, false));
            }
        }
        if (selected.tone == Page.Tone.CLEAN && selected.priorCrop == null && !selected.needsCheck())
            root.addView(ui.text("가장자리 글자와 서명을 확인해 주세요", 13, MUTED, false));
        LinearLayout tools = ui.box(true);
        tools.addView(ui.tool("테두리", Icon.CROP, this::crop), ui.lp(0, WRAP, 1));
        tools.addView(ui.tool("회전", Icon.ROTATE, () -> update(draft.replace(draft.current().rotate()))), ui.lp(0, WRAP, 1));
        TextView tone = ui.tool(selected.tone.title, Icon.TONE, this::chooseTone);
        tone.setContentDescription("색상과 서류 정리 선택, 현재 " + selected.tone.title);
        tone.setTooltipText("글자 대비, 기울기와 바깥 테두리 보정");
        tools.addView(tone, ui.lp(0, WRAP, 1));
        if (editing < 0 && draft.size() < Draft.LIMIT) tools.addView(ui.tool("장 추가", Icon.ADD, () -> camera(false)), ui.lp(0, WRAP, 1));
        if (compact) {
            HorizontalScrollView barScroll = new HorizontalScrollView(this);
            barScroll.setFillViewport(true);
            for (int i = 0; i < tools.getChildCount(); i++) {
                View child = tools.getChildAt(i);
                child.setLayoutParams(ui.lp(WRAP, WRAP, 1));
                child.setMinimumWidth(ui.dp(80));
            }
            barScroll.addView(tools, WRAP, WRAP);
            root.addView(barScroll, MATCH, WRAP);
        } else root.addView(tools, MATCH, WRAP);
        ui.space(root, 8);
        if (editing >= 0 && checkingPages) {
            ui.pair(root, ui.button("보관함으로", null, false, this::openTray),
                    ui.button("확인 완료", Icon.CHECK, true, this::passReview));
        } else if (editing >= 0) {
            ui.pair(root, ui.button("한 장 PDF", Icon.SAVE, false, this::export),
                    selected.needsCheck() ? ui.button("확인 완료", Icon.CHECK, true, this::passReview)
                            : ui.button("보관함으로", Icon.CHECK, true, this::openTray));
        } else {
            ui.pair(root, ui.button("바로 PDF", Icon.SAVE, false, this::export),
                    ui.button("보관하고 계속", null, true, this::keep));
        }
    }

    private void chooseTone() {
        if (screen != Screen.REVIEW || busy || draft.size() == 0) return;
        Page selected = draft.current();
        int id = version;
        Page.Tone[] modes = {Page.Tone.PAPER, Page.Tone.CLEAN, Page.Tone.COLOR, Page.Tone.MONO};
        String[] labels = {"문서 · 밝기와 글자 대비 보정", "서류 정리 · 기울기와 바깥 띠 보정", "원본색", "흑백"};
        int selectedIndex = java.util.Arrays.asList(modes).indexOf(selected.tone);
        new AlertDialog.Builder(this).setTitle("보정 방식")
                .setSingleChoiceItems(labels, selectedIndex, (dialog, which) -> {
                    dialog.dismiss();
                    if (!current(id) || busy || draft.size() == 0 || draft.current() != selected) return;
                    if (modes[which] != selected.tone) update(draft.replace(selected.tone(modes[which])));
                })
                .setNegativeButton("취소", null).show();
    }

    private void wholeOrPrevious() {
        if (screen != Screen.REVIEW || busy || draft.size() == 0) return;
        update(draft.replace(draft.current().wholeOrPrevious()));
    }

    private Draft outputSelection() { return selection.size() == 0 ? archive : selection.chosen(archive); }

    private void checkNext() {
        if (busy) return;
        for (Page page : outputSelection().pages) {
            if (!page.needsCheck()) continue;
            int index = archive.position(page.id);
            if (index >= 0) {
                editing = index;
                checkingPages = true;
                archive = archive.select(index);
                draft = Draft.EMPTY.add(page);
                review();
                return;
            }
        }
        openTray();
    }

    private void passReview() {
        if (screen != Screen.REVIEW || busy || editing < 0) return;
        Draft next = archive.select(editing).replace(draft.current().checked());
        work(() -> { archiveStore.save(next); return next; }, stored -> {
            archive = stored;
            if (checkingPages) checkNext(); else openTray();
        }, () -> toast("확인 상태를 저장하지 못했어요."));
    }

    private void render(Page page, DocumentView target, boolean original) {
        Shelf source = editing >= 0 ? archiveStore : shelf;
        int id = version;
        DOCUMENTS.execute(() -> {
            if (id != version) return;
            try {
                Bitmap b;
                if (original) {
                    Page full = page.crop(Quad.FULL).tone(Page.Tone.COLOR);
                    try { b = Imaging.render(source.source(page), full, 2400); }
                    catch (OutOfMemoryError memoryPressure) { b = Imaging.render(source.source(page), full, 1600); }
                } else {
                    b = Imaging.render(source.source(page), page, PageResolution.REVIEW);
                }
                final Bitmap rendered = b;
                main.post(() -> {
                    if (!current(id)) { rendered.recycle(); return; }
                    target.show(rendered, original ? target.outline() : null);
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
            tile.setContentDescription((i + 1) + "쪽" + (i == draft.index ? " 선택됨" : "")
                    + (page.needsCheck() ? ", 확인 필요" : ""));
            if (page.needsCheck()) {
                TextView flag = ui.text("!", 12, INK, true);
                flag.setBackground(ui.rounded(WARN, 8));
                ui.pad(flag, 5, 1);
                flag.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                tile.addView(flag, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.START | Gravity.TOP));
            }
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
        if (editing >= 0) {
            int index = editing;
            Draft edited = archive.select(index).replace(next.current());
            work(() -> { archiveStore.save(edited); return edited; }, kept -> {
                archive = kept;
                draft = next;
                review();
            }, () -> toast("수정을 저장하지 못했어요. 원본은 보관 중이에요."));
            return;
        }
        work(() -> { shelf.save(next); shelf.prune(next); return next; }, savedDraft -> {
            draft = savedDraft;
            undo = null;
            review();
        }, () -> toast("변경을 저장하지 못했어요. 저장공간을 확인해 주세요."));
    }

    void keep() {
        if (busy || screen != Screen.REVIEW || draft.size() == 0 || editing >= 0) return;
        storeDraft();
    }

    private void storeDraft() {
        Draft batch = draft;
        page(Screen.STARTING);
        root.addView(new ProgressBar(this));
        ui.space(root, 16);
        root.addView(ui.text("원본 보관 중", 17, TEXT, true));
        work(() -> archiveStore.store(batch, shelf), kept -> {
            archive = kept.select(kept.size() - 1);
            undo = null;
            draft = Draft.EMPTY;
            selection.clear();
            camera(false);
            toast(continuous ? "보관함에 " + archive.size() + "장" : batch.size() + "장 보관했어요. 왼쪽 보관함에서 모아 볼 수 있어요.");
        }, () -> {
            review();
            toast("보관을 마치지 못했어요. 저장공간을 확인해 주세요.");
        });
    }

    @SuppressWarnings("deprecation")
    private void pickDocuments() {
        if (busy || capturing || draft.size() > 0) return;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf"})
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(picker, PICK_DOCUMENTS); }
        catch (ActivityNotFoundException e) { toast("파일 선택기를 열 수 없어요."); }
    }

    @SuppressWarnings("deprecation")
    @Override protected void onActivityResult(int request, int status, Intent data) {
        super.onActivityResult(request, status, data);
        if (request != PICK_DOCUMENTS || status != RESULT_OK || data == null) return;
        java.util.LinkedHashSet<Uri> sources = new java.util.LinkedHashSet<>();
        ClipData clip = data.getClipData();
        if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) {
            Uri selected = clip.getItemAt(i).getUri();
            if (selected != null) sources.add(selected);
            if (sources.size() > Draft.LIMIT) break;
        }
        if (data.getData() != null) sources.add(data.getData());
        if (sources.isEmpty()) return;
        if (sources.size() > Draft.LIMIT) { toast("한 번에 최대 100장까지 가져올 수 있어요."); return; }
        java.util.List<Uri> files = new java.util.ArrayList<>(sources);
        if (busy) { queuedImport = files; return; }
        importFiles(files);
    }

    private void importFiles(java.util.List<Uri> sources) {
        page(Screen.STARTING);
        int id = version;
        CancellationSignal signal = new CancellationSignal();
        importSignal = signal;
        TextView info = ui.text("사진과 PDF 가져오는 중", 18, TEXT, true);
        info.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(new ProgressBar(this));
        ui.space(root, 18);
        root.addView(info);
        root.addView(ui.link("가져오기 취소", null, signal::cancel));
        IncomingPages importer = new IncomingPages(getApplicationContext(), signal, count -> main.post(() -> {
            if (current(id)) info.setText(getString(R.string.import_progress,count));
        }));
        Runnable deadline = signal::cancel;
        main.postDelayed(deadline, 300000);
        work(() -> importer.read(sources, archiveStore), result -> {
            main.removeCallbacks(deadline);
            importSignal = null;
            int first = result.archive.size() - result.added;
            archive = result.archive.select(first);
            selection.clear();
            selection.setTapOrder(false);
            for (int i = first; i < archive.size(); i++) selection.toggle(archive.pages.get(i));
            openTray();
            toast(result.hasPdf ? result.added + "장 가져왔어요. 편집 → 원본색에서 서류 정리를 선택할 수 있어요."
                    : result.added + "장 가져왔어요. 선택한 사진을 확인해 주세요.");
        }, () -> {
            main.removeCallbacks(deadline);
            importSignal = null;
            camera(false);
            if (signal.isCanceled()) toast("가져오기를 취소했어요.");
            else new AlertDialog.Builder(this).setTitle("가져오지 못했어요")
                    .setMessage("잠기지 않은 사진·PDF 파일을 선택해 주세요. 파일당 160MB, 한 번에 100장까지 가져올 수 있어요. 기존 보관함은 그대로예요.")
                    .setPositiveButton("다시 선택", (d, i) -> pickDocuments()).setNegativeButton("닫기", null).show();
        });
    }

    void openTray() {
        if (busy || capturing || (editing < 0 && draft.size() > 0)) return;
        undo = null;
        editing = -1;
        checkingPages = false;
        draft = Draft.EMPTY;
        saved = null;
        savedFromArchive = false;
        page(Screen.TRAY);
        if (recentlyRemoved != null) {
            TextView undoDelete = ui.link("보관 사진 삭제 취소", Icon.BACK, this::undoRemoval);
            root.addView(undoDelete, MATCH, WRAP);
            if (retireRemoval != null) main.removeCallbacks(retireRemoval);
            retireRemoval = () -> { undoDelete.setVisibility(View.GONE); finishRemoval(); };
            android.view.accessibility.AccessibilityManager accessibility =
                    getSystemService(android.view.accessibility.AccessibilityManager.class);
            int timeout = accessibility.getRecommendedTimeoutMillis(10000,
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS);
            main.postDelayed(retireRemoval, timeout);
        }
        if (archive.size() == 0) {
            selection.clear();
            welcome(Icon.SCAN, "보관한 사진이 없어요", "사진을 찍고 ‘보관하고 계속’을 누르면\n여러 장을 모아 PDF로 만들 수 있어요.");
            root.addView(ui.button("촬영하기", Icon.RETAKE, true, this::again), MATCH, WRAP);
            return;
        }
        new TrayScreen().show();
    }

    private void finishRemoval() {
        if (retireRemoval != null) main.removeCallbacks(retireRemoval);
        retireRemoval = null;
        if (recentlyRemoved == null) return;
        recentlyRemoved = null;
        DOCUMENTS.execute(() -> {
            try { archiveStore.prune(archiveStore.read()); }
            catch (IOException ignored) { /* Try cleanup on next launch. */ }
        });
    }

    private void removeSelected() {
        if (screen != Screen.TRAY || selection.size() == 0 || busy) return;
        Draft keep = selection.remaining(archive);
        if (retireRemoval != null) main.removeCallbacks(retireRemoval);
        work(() -> {
            archiveStore.save(keep);
            return keep;
        }, remaining -> {
            recentlyRemoved = archive;
            archive = remaining;
            selection.clear();
            openTray();
        }, () -> { openTray(); toast("삭제하지 못했어요. 다시 시도해 주세요."); });
    }

    private void undoRemoval() {
        if (busy || recentlyRemoved == null) return;
        Draft previous = recentlyRemoved;
        if (retireRemoval != null) main.removeCallbacks(retireRemoval);
        work(() -> { archiveStore.save(previous); return previous; }, original -> {
            recentlyRemoved = null;
            retireRemoval = null;
            archive = original;
            openTray();
        }, () -> toast("보관함을 복원하지 못했어요. 저장공간을 확인해 주세요."));
    }

    private final class TrayScreen implements ArchiveGrid.Actions {
        private final TextView all = ui.link("전체 선택", null, this::allOrNone);
        private final TextView order = ui.link("촬영 순서", null, this::switchOrder);
        private final TextView guidance = ui.text("", 13, MUTED, false);
        private final LinearLayout bottom = ui.box(false);
        private final TextView flags = ui.link("", null, ScanActivity.this::checkNext);
        private final ImageButton remove = ui.icon(Icon.TRASH, "선택한 사진 삭제", this::confirmRemoval);
        private final GridView grid = new GridView(ScanActivity.this);

        void show() {
            LinearLayout bar = top();
            bar.addView(ui.icon(Icon.BACK, "촬영으로", ScanActivity.this::again), ui.dp(48), ui.dp(48));
            bar.addView(ui.text("보관함  " + archive.size(), 18, TEXT, true), ui.lp(0, WRAP, 1));
            android.content.res.Configuration config = getResources().getConfiguration();
            if (config.screenWidthDp >= 360 && config.fontScale <= 1.2f)
                bar.addView(ui.link("서류 정리", null, this::cleanCopy), WRAP, WRAP);
            else bar.addView(ui.icon(Icon.TONE, "서류 정리 PDF 만들기", this::cleanCopy), ui.dp(48), ui.dp(48));
            bar.addView(remove, ui.dp(48), ui.dp(48));
            LinearLayout row = ui.box(true);
            row.addView(all, WRAP, WRAP);
            row.addView(new Space(ScanActivity.this), ui.lp(0, 1, 1));
            row.addView(order, WRAP, WRAP);
            root.addView(row, MATCH, WRAP);
            flags.setTextColor(WARN);
            root.addView(flags, MATCH, WRAP);
            grid.setNumColumns(getResources().getConfiguration().fontScale > 1.55f ? 1 : 2);
            grid.setVerticalSpacing(ui.dp(10));
            grid.setHorizontalSpacing(ui.dp(10));
            grid.setVerticalScrollBarEnabled(false);
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            archiveGrid = new ArchiveGrid(ScanActivity.this, archiveStore, archive, DOCUMENTS, this);
            grid.setAdapter(archiveGrid);
            root.addView(grid, ui.lp(MATCH, 0, 1));
            ui.pad(guidance, 0, 9);
            root.addView(guidance, MATCH, WRAP);
            root.addView(bottom, MATCH, WRAP);
            refresh();
            grid.setSelection(Math.min(archive.index, archive.size() - 1));
        }

        @Override public void toggle(Page page) {
            if (busy || screen != Screen.TRAY) return;
            if (!selection.toggle(page)) { toast("한 번에 100장까지 선택할 수 있어요."); return; }
            refresh();
        }

        @Override public void edit(int index) {
            if (busy || screen != Screen.TRAY) return;
            editing = index;
            archive = archive.select(index);
            draft = Draft.EMPTY.add(archive.current());
            review();
        }

        private void switchOrder() {
            if (busy) return;
            selection.setTapOrder(!selection.tapOrder());
            refresh();
        }

        private void allOrNone() {
            if (busy) return;
            if (selection.size() > 0) selection.clear();
            else if (archive.size() <= Draft.LIMIT) selection.all(archive);
            else { toast("원하는 사진을 100장까지 선택해 주세요."); return; }
            refresh();
        }

        private void refresh() {
            int n = selection.size();
            int flagged = outputSelection().checksNeeded();
            flags.setVisibility(flagged > 0 ? View.VISIBLE : View.GONE);
            flags.setText(getString(n > 0 ? R.string.review_selected : R.string.review_all, flagged));
            all.setText(n > 0 ? "선택 해제" : "전체 선택");
            order.setText(selection.tapOrder() ? "누른 순서 ⇄" : "촬영 순서 ⇄");
            order.setContentDescription(selection.tapOrder() ? "누른 순서로 저장. 촬영 순서로 바꾸기" : "촬영 순서로 저장. 누른 순서로 바꾸기");
            remove.setVisibility(n == 0 ? View.INVISIBLE : View.VISIBLE);
            guidance.setText(n == 0 ? "사진을 누르면 원하는 장만 묶을 수 있어요"
                    : n + "장 선택 · 사진에 표시된 번호 순서로 저장해요");
            archiveGrid.refresh(selection);
            bottom.removeAllViews();
            String label = n > 0 ? n + "장 PDF 만들기" : archive.size() <= Draft.LIMIT
                    ? "전체 " + archive.size() + "장 PDF 만들기" : "사진을 선택해 주세요";
            View exportButton = ui.button(label, Icon.SAVE, true, () -> {
                Draft chosen = outputSelection();
                if (chosen.size() > Draft.LIMIT) { toast("한 번에 100장까지 저장할 수 있어요."); return; }
                if (chosen.checksNeeded() == 0) {
                    exportPages(chosen, true);
                    return;
                }
                new AlertDialog.Builder(ScanActivity.this)
                        .setTitle("확인이 필요한 사진 " + chosen.checksNeeded() + "장")
                        .setMessage("테두리나 글자 선명도를 확인할 수 있어요. 선택한 사진과 순서는 그대로 유지돼요.")
                        .setNegativeButton("취소", null)
                        .setNeutralButton("그대로 저장", (d, i) -> exportPages(chosen, true))
                        .setPositiveButton("한 장씩 확인", (d, i) -> checkNext()).show();
            });
            bottom.addView(exportButton, MATCH, WRAP);
        }

        private void cleanCopy() {
            if (screen != Screen.TRAY || busy) return;
            Draft chosen = outputSelection();
            if (chosen.size() == 0 || chosen.size() > Draft.LIMIT) {
                toast("정리할 사진을 100장까지 선택해 주세요.");
                return;
            }
            int id = version;
            int flagged = chosen.checksNeeded();
            String title = (selection.size() == 0 ? "전체 " : "선택한 ") + chosen.size() + "장 서류 정리";
            String alert = flagged > 0 ? "확인이 필요한 사진이 " + flagged + "장 있어요.\n\n" : "";
            AlertDialog.Builder dialog = new AlertDialog.Builder(ScanActivity.this).setTitle(title)
                    .setMessage(alert + "기울기와 종이 밖의 띠를 보정해 새 PDF를 만들어요. 보관함 원본과 편집은 그대로예요."
                            + "\n\n가장자리에 글자나 서명이 있다면 편집에서 먼저 확인해 주세요.")
                    .setNegativeButton("취소", null)
                    .setPositiveButton("정리본 저장", (d,i) -> {
                        if (current(id) && screen == Screen.TRAY && !busy) exportPages(chosen.cleanCopy(), true);
                    });
            if (flagged > 0) dialog.setNeutralButton("한 장씩 확인", (d,i) -> {
                if (current(id) && screen == Screen.TRAY && !busy) checkNext();
            });
            dialog.show();
        }

        private void confirmRemoval() {
            if (busy || selection.size() == 0) return;
            new AlertDialog.Builder(ScanActivity.this).setTitle("보관함에서 " + selection.size() + "장을 삭제할까요?")
                    .setMessage("선택한 원본과 편집 내용이 삭제돼요. 이미 저장한 PDF는 남아요.")
                    .setNegativeButton("취소", null)
                    .setPositiveButton("삭제", (d, i) -> removeSelected()).show();
        }
    }

    private void crop() {
        if (busy) return;
        page(Screen.CROP);
        LinearLayout bar = top();
        bar.addView(ui.link("취소", null, this::review));
        bar.addView(ui.text("테두리 조정", 18, TEXT, true), ui.lp(0, WRAP, 1));
        bar.addView(ui.link("전체", null, () -> { if (!busy) document.outline(Quad.FULL); }));
        document = new DocumentView(this, DocumentView.Use.CROP);
        root.addView(document, ui.lp(MATCH, 0, 1));
        Page p = draft.current();
        document.outline(p.crop.rotated(p.turns));
        render(p, document, true);
        TextView note = ui.text("모서리나 변의 가운데를 끌어 맞추세요", 14, MUTED, false);
        note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        document.onAdjustment = () -> note.setText("다시 찾기를 누르면 이 주변만 확인해요");
        ui.pad(note, 0, 12);
        root.addView(note, MATCH, WRAP);
        ui.pair(root, ui.button("다시 찾기", Icon.SCAN, false, () -> {
                    if (busy || !document.loaded()) return;
                    Shelf owner = editing >= 0 ? archiveStore : shelf;
                    note.setText("다른 밝기와 색상으로 테두리를 찾는 중");
                    Quad focus = document.adjusted() ? document.outline().rotated(4 - p.turns) : null;
                    Quad starting = document.outline();
                    work(() -> Imaging.search(getApplicationContext(), owner.source(p), focus), q -> {
                        if (!starting.equals(document.outline())) {
                            note.setText("직접 맞춘 테두리를 유지했어요");
                            return;
                        }
                        if (q != null) document.outline(q.rotated(p.turns));
                        note.setText(q == null ? "현재 테두리를 유지했어요. 모서리를 직접 맞춰 주세요"
                                : "새 테두리를 확인하고 적용해 주세요");
                    }, () -> note.setText("자동 조정을 할 수 없어요. 모서리를 직접 맞춰 주세요"));
                }),
                ui.button("적용", Icon.CHECK, true, () -> {
                    if (document.loaded() && !busy) update(draft.replace(p.crop(document.outline().rotated(4 - p.turns))));
                }));
    }

    void export() {
        if (busy || capturing || draft.size() == 0 || screen != Screen.REVIEW) return;
        exportPages(draft, editing >= 0);
    }

    private void exportPages(Draft snapshot, boolean keepOriginals) {
        if (busy || snapshot.size() == 0 || snapshot.size() > Draft.LIMIT) return;
        final boolean fromGrid = screen == Screen.TRAY;
        savedFromArchive = keepOriginals;
        Library writer = keepOriginals ? archiveLibrary : library;
        page(Screen.SAVING);
        int id = version;
        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(snapshot.size());
        TextView info = ui.text("PDF 만드는 중", 18, TEXT, true);
        info.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(info, MATCH, WRAP);
        ui.space(root, 18);
        root.addView(progress, MATCH, ui.dp(12));
        work(() -> writer.save(snapshot, step -> main.post(() -> {
            if (current(id)) {
                info.setText(getString(R.string.pdf_progress,step,snapshot.size()));
                progress.setProgress(step);
            }
        })), this::done, () -> {
            if (fromGrid) openTray(); else review();
            new AlertDialog.Builder(this).setTitle("PDF를 저장하지 못했어요")
                    .setMessage("스캔은 임시 보관 중이에요. 기기 저장공간과 다운로드 폴더를 확인해 주세요.")
                    .setNegativeButton("돌아가기", null)
                    .setPositiveButton("다시 시도", (d, i) -> exportPages(snapshot, keepOriginals)).show();
        });
    }

    private void done(Library.Saved result) {
        saved = result;
        editing = -1;
        checkingPages = false;
        selection.clear();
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
        final Library owner = savedFromArchive ? archiveLibrary : library;
        DOCUMENTS.execute(() -> {
            try {
                Bitmap cover = owner.cover(result);
                main.post(() -> { if (current(id)) first.setImageBitmap(cover); else cover.recycle(); });
            } catch (IOException | RuntimeException | OutOfMemoryError ignored) { /* Actions remain available. */ }
        });
        ui.space(card, 12);
        TextView title = ui.text(result.name, 17, TEXT, true);
        title.setContentDescription(result.name);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        card.addView(title, MATCH, WRAP);
        ui.space(card, 6);
        card.addView(ui.text(result.count + "장  ·  " + Formatter.formatShortFileSize(this, result.bytes), 14, MUTED, false));
        LinearLayout links = ui.box(true);
        links.addView(ui.link("열기", Icon.OPEN, () -> external(false)));
        ui.space(links, 12);
        links.addView(ui.link("이름 변경", Icon.PEN, this::rename));
        card.addView(links);
        if (savedFromArchive) card.addView(ui.link("보관함 열기", null, this::openTray));
        ui.pad(card, 6, 18);
        root.addView(card, ui.lp(MATCH, 0, 1));
        ui.pair(root, ui.button("새 스캔", Icon.ADD, false, this::again),
                ui.button("공유", Icon.SHARE, true, () -> external(true)));
    }

    private void again() {
        if (busy) return;
        saved = null;
        savedFromArchive = false;
        selection.clear();
        camera(false);
    }

    private void rename() {
        if (busy || saved == null) return;
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(72)});
        input.setText(saved.name.replaceFirst("(?i)\\.pdf$", ""));
        input.selectAll();
        input.setHint("파일 이름");
        new AlertDialog.Builder(this).setTitle("PDF 이름 변경").setView(input)
                .setNegativeButton("취소", null).setPositiveButton("변경", (d, i) -> {
                    if (busy || saved == null) return;
                    String name = input.getText().toString();
                    Library.Saved old = saved;
                    Library owner = savedFromArchive ? archiveLibrary : library;
                    work(() -> owner.rename(old, name), this::done, () -> toast("다른 파일 이름을 입력해 주세요."));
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
        if (importSignal != null) { importSignal.cancel(); return; }
        if (busy || capturing) return;
        switch (screen) {
            case CROP: review(); break;
            case REVIEW: if (editing >= 0) openTray(); else exitDraft(); break;
            case TRAY:
                if (selection.size() > 0) { selection.clear(); openTray(); }
                else again();
                break;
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
        busyId = id;
        DOCUMENTS.execute(() -> {
            try {
                T value = operation.run();
                main.post(() -> {
                    if (busyId == id) busy = false;
                    if (current(id)) done.accept(value);
                    resumeQueuedImport();
                });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                android.util.Log.w("ChalkakCamera", "Document operation " + e.getClass().getSimpleName());
                main.post(() -> {
                    if (busyId == id) busy = false;
                    if (current(id)) error.run();
                    resumeQueuedImport();
                });
            }
        });
    }

    /** A picker result that arrived while work was running must not be dropped on the floor. */
    private void resumeQueuedImport() {
        if (busy || isFinishing() || isDestroyed() || queuedImport == null || draft.size() != 0) return;
        if (screen != Screen.CAMERA && screen != Screen.PERMISSION && screen != Screen.TRAY) return;
        java.util.List<Uri> files = queuedImport;
        queuedImport = null;
        importFiles(files);
    }

    private boolean current(int id) { return version == id && !isFinishing() && !isDestroyed(); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
