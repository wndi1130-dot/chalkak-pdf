package com.chalkak.pdf;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;

import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Separate instrumentation APK. Only generated fixtures are written to disk. */
public final class DeviceChecks extends Instrumentation {
    private String mode;
    private Context ctx;
    private File evidence;
    private final StringBuilder report = new StringBuilder();
    static final Quad PAPER = new Quad(.155f, .102f, .885f, .149f, .814f, .905f, .083f, .849f);

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        mode = arguments == null ? "core" : arguments.getString("mode", "core");
        start();
    }

    @Override public void onStart() {
        Bundle data = new Bundle();
        int code;
        try {
            ctx = getTargetContext();
            evidence = new File(ctx.getExternalFilesDir(null), "chalkak-checks");
            if (!evidence.isDirectory() && !evidence.mkdirs()) throw new IOException("No test space");
            if ("core".equals(mode)) core();
            else if ("archive".equals(mode)) ArchiveChecks.run(this);
            else if ("scan-speed".equals(mode)) ScanPerfChecks.run(this);
            else if ("preview-speed".equals(mode)) ScanPerfChecks.preview(this);
            else if ("import".equals(mode)) ImportChecks.run(this);
            else if ("capture-pdf".equals(mode)) new UiChecks(this).syntheticCapture();
            else if ("tray-ui".equals(mode)) new UiChecks(this).exerciseTray();
            else if ("recovery".equals(mode)) RecoveryChecks.run(this);
            else if ("ui".equals(mode)) new UiChecks(this).exercise(false);
            else if ("large".equals(mode) || "large-tray".equals(mode)) {
                check("ranchu".equals(android.os.Build.HARDWARE) || "goldfish".equals(android.os.Build.HARDWARE),
                        "Large type check requires the test emulator");
                check(ctx.getResources().getConfiguration().fontScale > 1.9f, "Font scale not applied");
                if ("large-tray".equals(mode)) new UiChecks(this).exerciseTray();
                else new UiChecks(this).exercise(false);
                note("Large type 200%: actual bounds and accessible button names verified");
            }
            else if ("camera".equals(mode)) new UiChecks(this).exercise(true);
            else if ("cleanup".equals(mode)) cleanup();
            else throw new IllegalArgumentException("Unknown check");
            report.append("PASS ").append(mode).append('\n');
            code = Activity.RESULT_OK;
        } catch (Throwable error) {
            report.append("FAILED ").append(mode).append(' ').append(error.getClass().getSimpleName());
            if (error instanceof AssertionError) report.append(' ').append(error.getMessage());
            report.append('\n');
            for (StackTraceElement e : error.getStackTrace()) {
                if (e.getClassName().startsWith("com.chalkak.pdf")) report.append(e).append('\n');
            }
            if (error.getCause() != null) report.append("cause ").append(error.getCause().getClass().getSimpleName());
            code = Activity.RESULT_CANCELED;
        }
        data.putString("stream", "\n" + report);
        finish(code, data);
    }

    void note(String message) {
        Bundle data = new Bundle();
        data.putString("stream", "\n" + message + "\n");
        sendStatus(1, data);
    }

    static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); }

    void writeImage(String name, Bitmap b) throws IOException {
        try (OutputStream stream = new BufferedOutputStream(new FileOutputStream(new File(evidence, name)))) {
            check(b.compress(Bitmap.CompressFormat.PNG, 100, stream), "test image");
        }
    }

    private void cleanup() {
        File[] files = evidence.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.getName().matches("(input|render-[01]|review|clean-review|pages|crop|done|capture-layout|permission|large)\\.png|fixture\\.pdf"))
                check(f.delete(), "remove generated evidence");
        }
    }

    static byte[] fixture(int sheet) throws IOException {
        Bitmap b = Bitmap.createBitmap(1500, 2000, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xff5d5850);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int y = 0; y < 2000; y += 15) {
            p.setColor(0xff645e55);
            p.setStrokeWidth(2);
            c.drawLine(0, y, 1500, y + 12, p);
        }
        Matrix m = new Matrix();
        m.setPolyToPoly(new float[]{0,0,1100,0,1100,1556,0,1556}, 0, PAPER.pixels(1500,2000), 0, 4);
        c.concat(m);
        p.setShader(new LinearGradient(0, 0, 860, 530, 0xffd2d1ca, 0xfffbfaf6, Shader.TileMode.CLAMP));
        c.drawRect(0,0,1100,1556,p);
        p.setShader(null);
        p.setColor(0xff185c59);
        p.setTextSize(31);
        p.setFakeBoldText(true);
        c.drawText("PAPER LAB     /     DOCUMENT " + sheet, 88, 112, p);
        c.drawRect(88,145,1012,150,p);
        p.setTextSize(62);
        p.setColor(0xff192f3d);
        c.drawText(sheet == 1 ? "인쇄 품질 점검표" : "문서 보정 시험 기록", 86, 266, p);
        p.setTextSize(29);
        p.setFakeBoldText(false);
        c.drawText("촬영과 원근 보정을 확인하기 위해 만든 예시 문서입니다.", 90, 340, p);
        String[] labels = {"모서리 위치", "가로선과 세로선", "작은 글자", "그림자와 밝기", "도장과 색상"};
        String[] details = {"네 귀퉁이의 여백이 보입니다.", "격자선이 반듯하게 이어집니다.", "1234567890  가나다라  ABCD",
                "종이 전체에 글자가 남습니다.", "문서의 원래 색을 유지합니다."};
        for (int i = 0; i <= 5; i++) {
            int y = 426 + i * 112;
            p.setColor(i == 0 ? 0xff284150 : 0xffc4cdcf);
            c.drawRect(88,y,1012,y + (i == 0 ? 4 : 2),p);
            if (i == 5) continue;
            p.setTextSize(29);
            p.setColor(0xff192f3d);
            c.drawText(labels[i], 102, y + 69, p);
            c.drawText(details[i], 410, y + 69, p);
            p.setColor(0xffc4cdcf);
            c.drawRect(380, y + 4, 382, y + 112, p);
        }
        p.setColor(0xff354953);
        p.setTextSize(26);
        c.drawText("크기 비교   10 pt     선명도 확인     0123456789", 90, 1090, p);
        p.setTextSize(20);
        c.drawText("작은 글자도 확인해 보세요.   Small type and fine lines.", 90, 1150, p);
        c.drawRect(90,1280,1009,1282,p);
        p.setTextSize(24);
        c.drawText("시험용 문서   /   실제 개인정보 없음", 90, 1415, p);
        p.setColor(0xffb5493a);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4);
        c.drawCircle(910,1380,76,p);
        p.setStyle(Paint.Style.FILL);
        p.setTextSize(42);
        c.drawText("확인", 869,1395,p);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        check(b.compress(Bitmap.CompressFormat.JPEG, 95, data), "generate fixture");
        b.recycle();
        return data.toByteArray();
    }

    private void core() throws Exception {
        Shelf shelf = new Shelf(new File(ctx.getNoBackupFilesDir(), "checks"));
        ContentResolver resolver = ctx.getContentResolver();
        Library lib = new Library(resolver, shelf);
        Uri output = null;
        try {
            long started = SystemClock.elapsedRealtime();
            Draft first = shelf.capture(Draft.EMPTY, false, fixture(1));
            Page page = first.current();
            check(page.detected != null && page.detected.distance(PAPER) < 0.025, "actual JPEG corners");
            check(!page.blurry, "text wrongly marked blurry");
            Bitmap source = Imaging.load(shelf.source(page), 1000);
            writeImage("input.png", source);
            source.recycle();
            Draft second = shelf.capture(first, false, fixture(2));
            Draft adjusted = second.replace(second.current().rotate().tone(Page.Tone.MONO));
            shelf.save(adjusted);
            Draft restored = new Shelf(shelf.directory).read();
            check(restored.size() == 2 && restored.index == 1 && restored.current().turns == 1
                    && restored.current().tone == Page.Tone.MONO && restored.pages.get(0).crop.equals(page.crop),
                    "restore original and edits");
            check(restored.move(0).pages.get(1).id.equals(page.id) && restored.remove().size() == 1, "order/delete");
            check(shelf.source(page).isFile(), "lost original");
            note("JPEG max corner error " + page.detected.distance(PAPER) + ", 2 drafts and edits restored");
            boolean failed = false;
            try {
                lib.save(restored, i -> { if (i == 2) throw new IllegalStateException("Injected page failure"); });
            } catch (IllegalStateException expected) { failed = "Injected page failure".equals(expected.getMessage()); }
            check(failed && shelf.read().size() == 2 && lib.recover() == null, "partial write rollback");
            note("injected page 2 failure rolled back; retrying with originals");
            AtomicInteger steps = new AtomicInteger();
            Library.Saved saved = lib.save(restored, steps::set);
            output = saved.uri;
            check(saved.bytes > 20000 && steps.get() == 2 && shelf.read().size() == 0, "wrong PDF size or state");
            check(!shelf.source(page).exists(), "private original not cleared");
            saved = lib.rename(saved, "  시험 문서 01.pdf ");
            check(saved.name.startsWith("시험 문서 01") && saved.name.endsWith(".pdf"), "Korean rename");
            check((ScanActivity.fileIntent(output, true).getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0,
                    "write grant");
            check(ScanActivity.fileIntent(output, true).getClipData().getItemAt(0).getUri().equals(output),
                    "share URI");
            try (android.database.Cursor c = resolver.query(output, new String[]{MediaStore.MediaColumns.IS_PENDING,
                    MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.MIME_TYPE}, null, null, null)) {
                check(c != null && c.moveToFirst() && c.getInt(0) == 0 && Library.FOLDER.equals(c.getString(1))
                        && "application/pdf".equals(c.getString(2)), "publication");
            }
            try (InputStream in = resolver.openInputStream(output);
                    FileOutputStream file = new FileOutputStream(new File(evidence, "fixture.pdf"))) {
                if (in == null) throw new IOException("Missing PDF");
                byte[] block = new byte[32768];
                for (int n; (n = in.read(block)) != -1;) file.write(block, 0, n);
            }
            try (ParcelFileDescriptor f = resolver.openFileDescriptor(output, "r");
                    PdfRenderer pdf = new PdfRenderer(f)) {
                check(pdf.getPageCount() == 2, "wrong page count");
                for (int i = 0; i < 2; i++) {
                    try (PdfRenderer.Page pdfPage = pdf.openPage(i)) {
                        check((pdfPage.getWidth() > pdfPage.getHeight()) == (i == 1), "orientation");
                        Bitmap b = Bitmap.createBitmap(pdfPage.getWidth(), pdfPage.getHeight(), Bitmap.Config.ARGB_8888);
                        b.eraseColor(Color.WHITE);
                        pdfPage.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        int dark = 0;
                        for (int c : Imaging.pixels(b)) if (PaperTone.gray(c) < 135) dark++;
                        check(dark > 2500, "blank output");
                        writeImage("render-" + i + ".png", b);
                        b.recycle();
                    }
                }
            }
            note("MediaStore + PdfRenderer 2 pages, " + saved.bytes + " bytes; rename and read-only share passed; "
                    + (SystemClock.elapsedRealtime() - started) + " ms");
        } finally {
            if (output != null) check(resolver.delete(output, null, null) == 1, "release test PDF");
            shelf.clear();
        }
    }
}
