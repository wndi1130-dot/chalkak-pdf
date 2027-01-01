package com.chalkak.pdf;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import android.widget.FrameLayout;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static com.chalkak.pdf.DeviceChecks.check;

/** Exercises app methods on the main loop, without injecting taps or reading other windows. */
final class UiChecks {
    private final DeviceChecks test;
    private ScanActivity activity;
    private Shelf isolated;

    UiChecks(DeviceChecks test) { this.test = test; }

    private <T> T ui(Callable<T> operation) throws Exception {
        FutureTask<T> task = new FutureTask<>(operation);
        test.runOnMainSync(task);
        try { return task.get(8, TimeUnit.SECONDS); }
        catch (ExecutionException e) { throw new AssertionError("UI operation " + e.getCause().getClass().getSimpleName(), e); }
    }

    private Field field(String name) throws Exception {
        Field f = ScanActivity.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private Object value(String name) throws Exception { return field(name).get(activity); }

    private void invoke(String name) throws Exception {
        Method method = ScanActivity.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(activity);
    }

    private void await(String title, Callable<Boolean> check) throws Exception {
        long end = SystemClock.elapsedRealtime() + 20000;
        while (SystemClock.elapsedRealtime() < end) {
            if (ui(check)) return;
            SystemClock.sleep(80);
        }
        throw new AssertionError("Timeout " + title + " screen=" + ui(() -> value("screen")));
    }

    private boolean at(ScanActivity.Screen screen) throws Exception {
        return value("screen") == screen && !(Boolean) value("busy");
    }

    private void awaitImage(ScanActivity.Screen screen, int pages) throws Exception {
        await("preview " + screen, () -> at(screen) && ((DocumentView) value("document")).loaded()
                && ((Draft) value("draft")).size() == pages);
    }

    private int loadedImages(View view) {
        if (view instanceof android.widget.ImageView && !(view instanceof android.widget.ImageButton))
            return ((android.widget.ImageView) view).getDrawable() == null ? 0 : 1;
        if (!(view instanceof ViewGroup)) return 0;
        ViewGroup group = (ViewGroup) view;
        int count = 0;
        for (int i = 0; i < group.getChildCount(); i++) count += loadedImages(group.getChildAt(i));
        return count;
    }

    private void shot(String name) throws Exception {
        Bitmap b = ui(() -> {
            FrameLayout host = (FrameLayout) value("host");
            if (value("screen") == ScanActivity.Screen.CAMERA) {
                invoke("closeFeed");
                ((TextureView) value("preview")).setVisibility(View.INVISIBLE);
                ((DocumentView) value("guide")).outline(null);
            }
            if (host.getWidth() < 10 || host.getHeight() < 10 || !host.isShown()) {
                int w = 1080, h = 2130;
                host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                host.layout(0, 0, w, h);
            }
            if (host.isShown()) LayoutChecks.verify(host, name);
            Bitmap image = Bitmap.createBitmap(host.getWidth(), host.getHeight(), Bitmap.Config.ARGB_8888);
            host.draw(new Canvas(image));
            return image;
        });
        test.writeImage(name + ".png", b);
        b.recycle();
    }

    void exerciseTray() throws Exception { exercise(false, true); }

    void exercise(boolean realCamera) throws Exception { exercise(realCamera, false); }

    private void exercise(boolean realCamera, boolean trayOnly) throws Exception {
        check(new Shelf(test.getTargetContext()).read().size() == 0, "An existing draft is open");
        check(new Shelf(test.getTargetContext()).archive().read().size() == 0, "User archive is not empty");
        Intent start = new Intent(test.getTargetContext(), ScanActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Instrumentation.ActivityMonitor monitor = test.addMonitor(ScanActivity.class.getName(), null, false);
        test.getTargetContext().startActivity(start);
        Activity launched = test.waitForMonitorWithTimeout(monitor, 15000);
        test.removeMonitor(monitor);
        check(launched instanceof ScanActivity, "Application has not resumed");
        activity = (ScanActivity) launched;
        try {
            await("camera screen", () -> at(ScanActivity.Screen.CAMERA));
            if (realCamera) { camera(); return; }
            isolated = new Shelf(test.getTargetContext(), new File(test.getTargetContext().getNoBackupFilesDir(), "ui-checks"));
            Shelf dedicatedArchive = isolated.archive();
            dedicatedArchive.clear();
            ui(() -> {
                invoke("closeFeed");
                field("shelf").set(activity, isolated);
                field("archiveStore").set(activity, dedicatedArchive);
                field("archiveLibrary").set(activity, new Library(activity.getContentResolver(), dedicatedArchive));
                field("library").set(activity, new Library(activity.getContentResolver(), isolated));
                return null;
            });
            if (trayOnly) { tray(dedicatedArchive); return; }
            SystemClock.sleep(280);
            shot("capture-layout");
            byte[] first = DeviceChecks.fixture(1);
            ui(() -> { activity.accept(first); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            SystemClock.sleep(200);
            shot("review");
            Page prior = ui(() -> ((Draft) value("draft")).current());
            ui(() -> { invoke("wholeOrPrevious"); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            check(isolated.read().current().crop.equals(Quad.FULL) && isolated.read().current().priorCrop!=null,
                    "One-tap original did not save");
            ui(() -> { invoke("wholeOrPrevious"); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            check(isolated.read().current().crop.equals(prior.crop) && isolated.read().current().tone==prior.tone,
                    "One-tap correction did not restore");
            ui(() -> {
                Draft current = (Draft)value("draft");
                activity.update(current.replace(current.current().tone(Page.Tone.CLEAN)));
                return null;
            });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            shot("clean-review");
            check(isolated.read().current().tone == Page.Tone.CLEAN, "Cleanup setting not stored");
            ui(() -> { invoke("wholeOrPrevious"); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            check(isolated.read().current().tone == Page.Tone.COLOR, "Original view is still processed");
            ui(() -> { invoke("wholeOrPrevious"); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            check(isolated.read().current().tone == Page.Tone.CLEAN
                    && isolated.read().current().crop.equals(prior.crop), "Cleanup comparison lost the crop");
            ui(() -> {
                Draft current = (Draft)value("draft");
                activity.update(current.replace(prior));
                return null;
            });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            ui(() -> { invoke("crop"); return null; });
            awaitImage(ScanActivity.Screen.CROP, 1);
            SystemClock.sleep(200);
            shot("crop");
            ui(() -> { invoke("review"); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            ui(() -> { field("retaking").setBoolean(activity, true); activity.accept(first); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            check(ui(() -> value("undo") != null), "Retake undo missing");
            byte[] second = DeviceChecks.fixture(2);
            ui(() -> { activity.accept(second); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 2);
            check(ui(() -> value("undo") == null), "Prior retake could remove an appended page");
            await("both thumbnails", () -> loadedImages((View) value("host")) >= 2);
            SystemClock.sleep(180);
            shot("pages");
            DocumentView displayed = ui(() -> (DocumentView)value("document"));
            ui(() -> {
                Draft d = (Draft) value("draft");
                activity.update(d.move(0));
                return null;
            });
            awaitImage(ScanActivity.Screen.REVIEW, 2);
            check(ui(() -> value("document")==displayed && ((Draft)value("draft")).index==0),
                    "Moving an unchanged page discarded its preview");
            ui(() -> {
                Draft d = (Draft) value("draft");
                activity.update(d.select(1));
                return null;
            });
            awaitImage(ScanActivity.Screen.REVIEW, 2);
            check(ui(() -> value("document")!=displayed), "Selection kept another page's preview");
            ui(() -> { activity.export(); activity.export(); return null; });
            await("PDF saved", () -> at(ScanActivity.Screen.DONE));
            Library.Saved saved = ui(() -> (Library.Saved) value("saved"));
            check(saved.count == 2, "double save");
            try {
                await("PDF cover", () -> loadedImages((View) value("host")) >= 2);
                SystemClock.sleep(180);
                shot("done");
                android.os.Bundle state = new android.os.Bundle();
                ui(() -> { test.callActivityOnSaveInstanceState(activity, state); return null; });
                check(saved.uri.toString().equals(state.getString("result.uri")), "lost result after configuration change");
                test.note("Activity: camera layout, review, crop, 2 pages, reorder, double-save guard and result");
            } finally {
                check(test.getTargetContext().getContentResolver().delete(saved.uri, null, null) == 1, "release generated UI PDF");
            }
        } finally {
            ui(() -> { invoke("closeFeed"); activity.finish(); return null; });
            if (isolated != null) { isolated.archive().clear(); isolated.clear(); }
        }
    }

    private void tray(Shelf store) throws Exception {
        for (int i = 0; i < 3; i++) {
            byte[] fixture = DeviceChecks.fixture(i + 1);
            boolean quick = i == 1;
            ui(() -> {
                invoke("closeFeed");
                field("continuous").setBoolean(activity, quick);
                field("currentHint").set(activity, ScanQuality.Advice.READY);
                activity.accept(fixture);
                return null;
            });
            if (!quick) {
                awaitImage(ScanActivity.Screen.REVIEW, 1);
                ui(() -> { activity.keep(); activity.keep(); return null; });
            }
            int expected = i + 1;
            await("kept", () -> at(ScanActivity.Screen.CAMERA) && ((Draft) value("archive")).size() == expected);
        }
        ui(() -> { activity.openTray(); return null; });
        await("tray grid", () -> at(ScanActivity.Screen.TRAY) && loadedImages((View) value("host")) >= 1);
        test.waitForIdleSync();
        ui(() -> { LayoutChecks.verify((View)value("host"), "tray"); return null; });
        Draft selected = ui(() -> {
            Selection selection = (Selection) value("selection");
            Draft kept = (Draft) value("archive");
            selection.toggle(kept.pages.get(2));
            selection.toggle(kept.pages.get(0));
            selection.setTapOrder(true);
            ((ArchiveGrid) value("archiveGrid")).refresh(selection);
            return selection.chosen(kept);
        });
        check(selected.size() == 2, "Selection count");
        ui(() -> {
            Method export = ScanActivity.class.getDeclaredMethod("exportPages", Draft.class, boolean.class);
            export.setAccessible(true);
            export.invoke(activity, selected, true);
            return null;
        });
        await("tray PDF", () -> at(ScanActivity.Screen.DONE));
        Library.Saved result = ui(() -> (Library.Saved) value("saved"));
        try {
            check(result.count == 2 && store.read().size() == 3, "Tray export lost pages");
            ui(() -> { activity.openTray(); return null; });
            await("retained", () -> at(ScanActivity.Screen.TRAY) && ((Selection) value("selection")).size() == 0);
            check(store.read().size() == 3, "Return to tray");
            ui(() -> {
                Selection active = (Selection) value("selection");
                active.toggle(((Draft) value("archive")).current());
                invoke("removeSelected");
                return null;
            });
            await("remove", () -> at(ScanActivity.Screen.TRAY) && ((Draft) value("archive")).size() == 2);
            ui(() -> { invoke("undoRemoval"); return null; });
            await("restore", () -> at(ScanActivity.Screen.TRAY) && ((Draft) value("archive")).size() == 3);
            check(store.read().size() == 3, "Undo did not restore archive");
            Draft actual = store.read();
            java.util.ArrayList<Page> flagged = new java.util.ArrayList<>();
            for (Page p : actual.pages) flagged.add(new Page(p.id,p.detected,p.crop,p.turns,p.tone,false,true));
            Draft reminders = new Draft(flagged, 0);
            store.save(reminders);
            ui(() -> {
                field("archive").set(activity,reminders);
                Selection active = (Selection) value("selection");
                active.setTapOrder(true);
                active.toggle(reminders.pages.get(2));
                active.toggle(reminders.pages.get(0));
                activity.openTray();
                invoke("checkNext");
                return null;
            });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            check(ui(() -> (Integer) value("editing") == 2), "Review order 3");
            ui(() -> { invoke("passReview"); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            check(ui(() -> (Integer) value("editing") == 0), "Review order 1");
            ui(() -> { invoke("passReview"); return null; });
            await("tray after verification", () -> at(ScanActivity.Screen.TRAY));
            check(store.read().checksNeeded() == 1 && store.read().pages.get(1).needsCheck(),
                    "Skipped or unrelated page marked checked");
            check(ui(() -> ((Selection) value("selection")).size() == 2), "Lost selection during review");
            test.note("UI: manual + continuous, undo delete, review selected 3-1, retain unrelated warning");
        } finally {
            check(test.getTargetContext().getContentResolver().delete(result.uri, null, null) == 1, "release tray PDF");
        }
    }

    void syntheticCapture() throws Exception {
        if (!"ranchu".equals(android.os.Build.HARDWARE) && !"goldfish".equals(android.os.Build.HARDWARE))
            throw new SecurityException("Only a disposable Android emulator may capture the generated target");
        check(new Shelf(test.getTargetContext()).read().size() == 0, "Unexpected draft");
        check(new Shelf(test.getTargetContext()).archive().read().size() == 0, "Unexpected archive");
        Intent start = new Intent(test.getTargetContext(), ScanActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Instrumentation.ActivityMonitor monitor = test.addMonitor(ScanActivity.class.getName(), null, false);
        test.getTargetContext().startActivity(start);
        activity = (ScanActivity) test.waitForMonitorWithTimeout(monitor, 30000);
        test.removeMonitor(monitor);
        check(activity != null, "Camera activity");
        try {
            await("camera", () -> at(ScanActivity.Screen.CAMERA) && ((View) value("shutter")).isEnabled());
            long until = SystemClock.elapsedRealtime() + 7000;
            while (SystemClock.elapsedRealtime() < until && !ui(() -> ((DocumentView) value("guide")).outline() != null))
                SystemClock.sleep(180);
            boolean overlay = ui(() -> ((DocumentView) value("guide")).outline() != null);
            Quad hint = ui(() -> ((DocumentView) value("guide")).outline());
            CameraFeed activeFeed = ui(() -> (CameraFeed) value("feed"));
            long shotAt = SystemClock.elapsedRealtime();
            Quad selectedAtShutter = ui(() -> {
                invoke("takePhoto");
                return activeFeed.confirmedPreview();
            });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            check(selectedAtShutter == activeFeed.confirmedPreview(), "JPEG latency invalidated the shutter hint");
            test.note("Shutter to loaded review: " + (SystemClock.elapsedRealtime() - shotAt) + " ms");
            Field feedback = CameraFeed.class.getDeclaredField("soundReleaseAt");
            feedback.setAccessible(true);
            check(feedback.getLong(activeFeed)>0, "A delivered photo missed shutter feedback");
            Draft d = ui(() -> (Draft) value("draft"));
            boolean cropped = d.current().detected != null;
            BitmapFactory.Options dimensions = new BitmapFactory.Options();
            dimensions.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(new Shelf(test.getTargetContext()).source(d.current()).getPath(), dimensions);
            test.note("Synthetic image size " + dimensions.outWidth + "x" + dimensions.outHeight
                    + ", guide coverage " + (hint == null ? 0 : (int)Math.round(Quad.area(hint.coordinates())*100)));
            boolean fallback = ui(() -> value("recoveredPage") != null);
            if (fallback) {
                check(d.current().needsCheck(), "Recovered image bypassed review");
                Bitmap measured = Imaging.load(new Shelf(test.getTargetContext()).source(d.current()), 560);
                try {
                    int w = measured.getWidth(), h = measured.getHeight();
                    int[] pixels = Imaging.pixels(measured);
                    int lo = w, hi = -1, top = h, bottom = -1, light = 0;
                    for (int i=0;i<pixels.length;i++) if (PaperTone.gray(pixels[i])>190) {
                        int x = i%w, y=i/w;
                        lo = Math.min(lo,x); hi=Math.max(hi,x);
                        top=Math.min(top,y); bottom=Math.max(bottom,y);
                        light++;
                    }
                    int matches=0;
                    if (hint != null) for (int turn=0;turn<4;turn++)
                        if (Detector.verifySameFrame(w,h,pixels,null,hint.rotated(turn))!=null) matches++;
                    if (matches == 1) check(cropped, "A verifiable shutter outline was ignored");
                    int detectedSizes=0;
                    for(int longest : new int[]{192,256,384,480}) {
                        Bitmap preview = Bitmap.createScaledBitmap(measured, w*longest/Math.max(w,h),
                                h*longest/Math.max(w,h),true);
                        if (Detector.find(preview.getWidth(),preview.getHeight(),Imaging.pixels(preview))!=null)
                            detectedSizes++;
                        if (preview != measured) preview.recycle();
                    }
                    test.note("Generated target: white fraction=" + light*100/pixels.length
                            + " bounds=" + lo + "," + top + "-" + hi + "," + bottom
                            + " frame=" + w + "x" + h + " aligned rotations=" + matches
                            + " reliable scales=" + detectedSizes);
                } finally { measured.recycle(); }
            }
            check(PaperFinder.ready(), "On-device detection session");
            ui(() -> { activity.export(); return null; });
            await("export", () -> at(ScanActivity.Screen.DONE));
            Library.Saved saved = ui(() -> (Library.Saved) value("saved"));
            try (android.os.ParcelFileDescriptor fd = test.getTargetContext().getContentResolver()
                    .openFileDescriptor(saved.uri, "r"); android.graphics.pdf.PdfRenderer pdf = new android.graphics.pdf.PdfRenderer(fd)) {
                check(pdf.getPageCount() == 1 && saved.bytes > 1000, "Camera file");
                try (android.graphics.pdf.PdfRenderer.Page first = pdf.openPage(0)) {
                    Bitmap proof = Bitmap.createBitmap(first.getWidth(),first.getHeight(),Bitmap.Config.ARGB_8888);
                    proof.eraseColor(Color.WHITE);
                    first.render(proof,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    int dark=0, light=0;
                    for (int color : Imaging.pixels(proof)) {
                        if (PaperTone.gray(color)<110) dark++;
                        if (PaperTone.gray(color)>225) light++;
                    }
                    proof.recycle();
                    check(dark > 1200 && light > 10000, "Camera result lost text contrast");
                }
                test.note("Camera2 to PDF: 1 page, " + saved.bytes + " bytes; preview=" + overlay
                        + ", cropped=" + cropped + ", recovered=" + fallback);
            } finally {
                test.getTargetContext().getContentResolver().delete(saved.uri, null, null);
            }
        } finally {
            ui(() -> { invoke("closeFeed"); activity.finish(); return null; });
        }
    }

    private void camera() throws Exception {
        await("first preview frame", () -> ((View) value("shutter")).isEnabled());
        final CountDownLatch end = new CountDownLatch(1);
        final AtomicReference<String> result = new AtomicReference<>("No still frame");
        ui(() -> {
            invoke("closeFeed");
            TextureView preview = (TextureView) value("preview");
            CameraFeed checkFeed = new CameraFeed(activity, preview, new CameraFeed.Events() {
                @Override public void ready(boolean hasFlash) { }
                @Override public void outline(Quad q) {
                    try { ((CameraFeed) value("feed")).shoot(); }
                    catch (Exception error) { end.countDown(); }
                }
                @Override public void captured(byte[] jpeg) {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
                    if (bounds.outWidth > 1000 && bounds.outHeight > 1000)
                        result.set("JPEG " + bounds.outWidth + "x" + bounds.outHeight + ", memory only");
                    java.util.Arrays.fill(jpeg, (byte) 0);
                    end.countDown();
                }
                @Override public void failed() { result.set("Camera callback failed"); end.countDown(); }
            });
            field("feed").set(activity, checkFeed);
            checkFeed.start();
            return null;
        });
        check(end.await(24, TimeUnit.SECONDS), "still image timeout");
        check(result.get().startsWith("JPEG"), result.get());
        test.note("Real Camera2 preview, analysis and capture: " + result.get());
    }
}
