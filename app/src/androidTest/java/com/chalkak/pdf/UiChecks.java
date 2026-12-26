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
            Bitmap image = Bitmap.createBitmap(host.getWidth(), host.getHeight(), Bitmap.Config.ARGB_8888);
            host.draw(new Canvas(image));
            return image;
        });
        test.writeImage(name + ".png", b);
        b.recycle();
    }

    void exercise(boolean realCamera) throws Exception {
        check(new Shelf(test.getTargetContext()).read().size() == 0, "An existing draft is open");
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
            isolated = new Shelf(new File(test.getTargetContext().getNoBackupFilesDir(), "ui-checks"));
            ui(() -> {
                invoke("closeFeed");
                field("shelf").set(activity, isolated);
                field("library").set(activity, new Library(activity.getContentResolver(), isolated));
                return null;
            });
            SystemClock.sleep(280);
            shot("capture-layout");
            byte[] first = DeviceChecks.fixture(1);
            ui(() -> { activity.accept(first); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            SystemClock.sleep(200);
            shot("review");
            ui(() -> { invoke("crop"); return null; });
            awaitImage(ScanActivity.Screen.CROP, 1);
            SystemClock.sleep(200);
            shot("crop");
            ui(() -> { invoke("review"); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 1);
            byte[] second = DeviceChecks.fixture(2);
            ui(() -> { activity.accept(second); return null; });
            awaitImage(ScanActivity.Screen.REVIEW, 2);
            await("both thumbnails", () -> loadedImages((View) value("host")) >= 2);
            SystemClock.sleep(180);
            shot("pages");
            ui(() -> {
                Draft d = (Draft) value("draft");
                activity.update(d.move(0));
                return null;
            });
            awaitImage(ScanActivity.Screen.REVIEW, 2);
            ui(() -> {
                Draft d = (Draft) value("draft");
                activity.update(d.select(1));
                return null;
            });
            awaitImage(ScanActivity.Screen.REVIEW, 2);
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
            if (isolated != null) isolated.clear();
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
