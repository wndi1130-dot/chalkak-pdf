package com.chalkak.pdf;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaActionSound;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.OrientationEventListener;
import android.view.Display;
import android.view.Surface;
import android.view.TextureView;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Camera resources belong to one onResume/onPause interval. All callbacks arrive on the main loop. */
final class CameraFeed implements TextureView.SurfaceTextureListener, AutoCloseable {
    interface Events {
        default void aspect(float ratio) {}
        void ready(boolean hasFlash);
        void outline(Quad q);
        default void guidance(ScanQuality.Advice advice) {}
        void captured(byte[] jpeg);
        default void recovered(Bitmap frame, int degrees, Quad outline) { frame.recycle(); failed(); }
        void failed();
    }

    private enum State { WAITING, OPENING, PREVIEW, CAPTURING, CLOSED }

    private final Context context;
    private final TextureView view;
    private final Events events;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService analysis = Executors.newSingleThreadExecutor();
    private final InferenceRun previewRun = new InferenceRun();
    private final PreviewMatch stationary = new PreviewMatch();
    private final MediaActionSound sound = new MediaActionSound();
    private final OrientationEventListener rotation;
    private final Runnable timeout = this::timedOut;
    private final Runnable inspect = this::analyze;
    private volatile State state = State.WAITING;
    private CameraDevice device;
    private CameraCaptureSession session;
    private Surface preview;
    private ImageReader reader;
    private Bitmap shutterFrame;
    private Quad shutterOutline;
    private Quad confirmedAtShutter;
    private int frameRotation, streamLongEdge;
    private long soundReleaseAt;
    private boolean flashAvailable, torch, continuous;
    private int sensorDegrees, holdingDegrees;
    private int displayTurn = -1;
    private float naturalRatio = 0.75f;
    private float bufferRatio;
    private Rect activeArray;
    private boolean focusRegion, exposureRegion, singleFocus;
    private MeteringRectangle[] metering;
    private final Runnable resumeAutomatic = this::resetMetering;
    private final OutlineTracker tracker = new OutlineTracker();

    CameraFeed(Context context, TextureView view, Events events) {
        this.context = context;
        this.view = view;
        this.events = events;
        rotation = new OrientationEventListener(context) {
            @Override public void onOrientationChanged(int angle) {
                if (angle != ORIENTATION_UNKNOWN) {
                    int gap = Math.abs(angle - holdingDegrees);
                    if (Math.min(gap, 360 - gap) > 55) holdingDegrees = (angle + 45) / 90 * 90 % 360;
                }
            }
        };
    }

    void start() {
        if (state != State.WAITING) return;
        view.setSurfaceTextureListener(this);
        deadline(12000);
        if (view.isAvailable()) open(view.getSurfaceTexture());
    }

    private void timedOut() {
        android.util.Log.w("ChalkakCamera", "No camera response: " + state);
        if (state == State.CAPTURING && shutterFrame != null) recoverFrame();
        else fail();
    }

    private void deadline(int milliseconds) {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, milliseconds);
    }

    private Size closest(Size[] sizes, int preferredLong, double ratio) {
        double best = Double.MAX_VALUE;
        Size selected = null;
        for (Size s : sizes) {
            double shape = Math.abs(s.getWidth() / (double) s.getHeight() - ratio);
            double score = 10000 * shape + Math.abs(s.getWidth() - preferredLong);
            if (score < best) { best = score; selected = s; }
        }
        return selected;
    }

    @SuppressLint("MissingPermission")
    private void open(SurfaceTexture texture) {
        if (state != State.WAITING || texture == null) return;
        state = State.OPENING;
        deadline(35000);
        CameraManager manager = context.getSystemService(CameraManager.class);
        try {
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map == null || map.getOutputSizes(ImageFormat.JPEG) == null
                        || map.getOutputSizes(SurfaceTexture.class) == null) continue;
                Size jpeg = closest(map.getOutputSizes(ImageFormat.JPEG), 3264, 4.0 / 3);
                if (jpeg == null) continue;
                double ratio = (double) jpeg.getWidth() / jpeg.getHeight();
                Size stream = closest(map.getOutputSizes(SurfaceTexture.class), 1440, ratio);
                if (stream == null) continue;
                Integer degrees = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
                sensorDegrees = degrees == null ? 90 : degrees;
                flashAvailable = Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
                int[] modes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                if (modes != null) for (int mode : modes) {
                    if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) continuous = true;
                    if (mode == CaptureRequest.CONTROL_AF_MODE_AUTO) singleFocus = true;
                }
                activeArray = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                Integer af = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
                Integer ae = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
                focusRegion = singleFocus && af != null && af > 0;
                exposureRegion = ae != null && ae > 0;
                streamLongEdge = Math.max(stream.getWidth(), stream.getHeight());
                bufferRatio = (float) stream.getWidth() / stream.getHeight();
                naturalRatio = bufferRatio;
                if (sensorDegrees % 180 != 0) naturalRatio = 1f / naturalRatio;
                transform(true);
                texture.setDefaultBufferSize(stream.getWidth(), stream.getHeight());
                preview = new Surface(texture);
                reader = ImageReader.newInstance(jpeg.getWidth(), jpeg.getHeight(), ImageFormat.JPEG, 2);
                reader.setOnImageAvailableListener(this::onPhoto, main);
                rotation.enable();
                sound.load(MediaActionSound.SHUTTER_CLICK);
                // Binder can block during a cold camera service start. Never hold the UI loop.
                analysis.execute(() -> {
                    if (state != State.OPENING) return;
                    try { manager.openCamera(id, context.getMainExecutor(), deviceCallback); }
                    catch (CameraAccessException | RuntimeException e) { main.post(this::fail); }
                });
                return;
            }
            fail();
        } catch (CameraAccessException | RuntimeException e) { fail(); }
    }

    private final CameraDevice.StateCallback deviceCallback = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice camera) {
            if (state != State.OPENING) { camera.close(); return; }
            device = camera;
            deadline(30000);
            try {
                camera.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                        Arrays.asList(new OutputConfiguration(preview), new OutputConfiguration(reader.getSurface())),
                        context.getMainExecutor(), sessionCallback));
            } catch (CameraAccessException | RuntimeException e) { fail(); }
        }
        @Override public void onDisconnected(CameraDevice camera) { camera.close(); fail(); }
        @Override public void onError(CameraDevice camera, int error) { camera.close(); fail(); }
    };

    private final CameraCaptureSession.StateCallback sessionCallback = new CameraCaptureSession.StateCallback() {
        @Override public void onConfigured(CameraCaptureSession captureSession) {
            if (state != State.OPENING) { captureSession.close(); return; }
            session = captureSession;
            try {
                state = State.PREVIEW;
                deadline(24000);
                repeat();
            } catch (CameraAccessException | RuntimeException e) { fail(); }
        }
        @Override public void onConfigureFailed(CameraCaptureSession ignored) { fail(); }
    };

    private CaptureRequest.Builder request(int template, Surface target) throws CameraAccessException {
        CaptureRequest.Builder b = device.createCaptureRequest(template);
        b.addTarget(target);
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        if (metering != null && focusRegion) b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
        else if (continuous) b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        if (metering != null) {
            if (focusRegion) b.set(CaptureRequest.CONTROL_AF_REGIONS, metering);
            if (exposureRegion) b.set(CaptureRequest.CONTROL_AE_REGIONS, metering);
        }
        if (flashAvailable) b.set(CaptureRequest.FLASH_MODE,
                torch ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        return b;
    }

    private boolean firstFrame;

    private void repeat() throws CameraAccessException {
        session.setRepeatingRequest(request(CameraDevice.TEMPLATE_PREVIEW, preview).build(),
                new CameraCaptureSession.CaptureCallback() {
                    @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult result) {
                        if (state != State.PREVIEW || firstFrame) return;
                        firstFrame = true;
                        main.removeCallbacks(timeout);
                        events.ready(flashAvailable);
                        main.postDelayed(inspect, 250);
                    }
                }, main);
    }

    boolean meter(float x, float y) {
        if (state != State.PREVIEW || !firstFrame || activeArray == null || (!focusRegion && !exposureRegion))
            return false;
        int[] r = ScanQuality.meteringBox(x, y, sensorDegrees / 90, Math.max(0, displayTurn),
                activeArray.width(), activeArray.height(), bufferRatio);
        main.removeCallbacks(resumeAutomatic);
        try {
            if (focusRegion && metering != null) {
                CaptureRequest.Builder cancel = request(CameraDevice.TEMPLATE_PREVIEW, preview);
                cancel.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                session.capture(cancel.build(), null, main);
            }
            metering = new MeteringRectangle[]{new MeteringRectangle(r[0], r[1], r[2], r[3], 800)};
            repeat();
            if (focusRegion) {
                CaptureRequest.Builder focus = request(CameraDevice.TEMPLATE_PREVIEW, preview);
                focus.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                session.capture(focus.build(), null, main);
            }
            main.postDelayed(resumeAutomatic, 3000);
            return true;
        } catch (CameraAccessException | RuntimeException e) {
            resetMetering();
            return false;
        }
    }

    private void resetMetering() {
        if (state != State.PREVIEW) { metering = null; return; }
        try {
            if (focusRegion) {
                CaptureRequest.Builder release = request(CameraDevice.TEMPLATE_PREVIEW, preview);
                release.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                session.capture(release.build(), null, main);
            }
            metering = null;
            repeat();
        } catch (CameraAccessException | RuntimeException e) { fail(); }
    }

    boolean toggleTorch() {
        if (state == State.PREVIEW && flashAvailable) {
            torch = !torch;
            try { repeat(); } catch (CameraAccessException | RuntimeException e) { fail(); }
        }
        return torch;
    }

    private void transform(boolean resize) {
        Display display = view.getDisplay();
        if (display == null || state == State.CLOSED) return;
        int turn = display.getRotation();
        if (turn == displayTurn && !resize) return;
        if (turn != displayTurn || resize) tracker.reset();
        displayTurn = turn;
        events.aspect((turn & 1) == 0 ? naturalRatio : 1f / naturalRatio);
        float w = view.getWidth(), h = view.getHeight();
        if (w <= 0 || h <= 0) return;
        Matrix transform = new Matrix();
        if (turn != Surface.ROTATION_0) {
            float[] box = {0, 0, w, 0, w, h, 0, h};
            float[] target = new float[8];
            for (int i = 0; i < 8; i++) target[i] = box[(i + 8 - 2 * turn) % 8];
            transform.setPolyToPoly(box, 0, target, 0, 4);
        }
        view.setTransform(transform);
    }

    private void analyze() {
        if (state != State.PREVIEW || !view.isAvailable()) return;
        Bitmap sample;
        transform(false);
        float ratio = (displayTurn & 1) == 0 ? naturalRatio : 1f / naturalRatio;
        int width = Math.max(24, Math.round(256 * Math.min(1, ratio)));
        int height = Math.max(24, Math.round(256 / Math.max(1, ratio)));
        try { sample = view.getBitmap(width, height); }
        catch (RuntimeException e) { sample = null; }
        if (sample == null) { main.postDelayed(inspect, 450); return; }
        final Bitmap frame = sample;
        final boolean afterMiss = tracker.tryMask();
        final int frameTurn = displayTurn;
        final long sampledAt = android.os.SystemClock.elapsedRealtime();
        final Quad confirmed = tracker.confirmed(sampledAt);
        analysis.execute(() -> {
            Quad q;
            ScanQuality.Advice observation = ScanQuality.Advice.SEARCH;
            try {
                int[] colors = Imaging.pixels(frame);
                int w = frame.getWidth(), h = frame.getHeight();
                q = stationary.match(colors,w,h,frameTurn,sampledAt,confirmed);
                if (q == null) {
                    q = PaperFinder.preview(context.getApplicationContext(), w, h, colors, afterMiss, previewRun);
                    if (!previewRun.stopped()) stationary.observe(colors,w,h,frameTurn,sampledAt,q);
                }
                if (previewRun.stopped()) return;
                observation = ScanQuality.advice(q, colors, frame.getWidth(), frame.getHeight());
            }
            catch (RuntimeException e) { q = null; }
            finally { frame.recycle(); }
            final Quad next = q;
            final ScanQuality.Advice advice = observation;
            main.post(() -> {
                if (state != State.PREVIEW) return;
                if (frameTurn == displayTurn) {
                    Quad shown = tracker.update(next, sampledAt);
                    events.outline(shown);
                    if (shown == null || next != null) events.guidance(advice);
                }
                main.postDelayed(inspect, 200);
            });
        });
    }

    // A JPEG may be delayed by autofocus or device load. Keep exactly the outline that was
    // stable at exposure, then let Imaging verify it against the actual JPEG pixels.
    Quad confirmedPreview() { return confirmedAtShutter; }

    private void saveShutterFrame() {
        // Only retained in memory during this particular shutter request.
        int longest = Math.min(1600, streamLongEdge);
        float ratio = (displayTurn & 1) == 0 ? naturalRatio : 1f / naturalRatio;
        int width = Math.round(longest*Math.min(1f,ratio));
        int height = Math.round(longest/Math.max(1f,ratio));
        frameRotation = (holdingDegrees + 90*Math.max(0,displayTurn))%360;
        long now = android.os.SystemClock.elapsedRealtime();
        confirmedAtShutter = holdingDegrees == 0 && displayTurn == Surface.ROTATION_0
                && Math.abs(naturalRatio - .75f) <= .02f ? tracker.confirmed(now) : null;
        Quad current = tracker.atShutter(now);
        shutterOutline = current == null ? null : current.rotated(frameRotation / 90);
        if (width < 240 || height < 240 || !view.isAvailable()) return;
        try { shutterFrame = view.getBitmap(width, height); }
        catch (RuntimeException | OutOfMemoryError unavailable) { shutterFrame = null; }
    }

    private void click() {
        if (soundReleaseAt != 0) return;
        soundReleaseAt = android.os.SystemClock.uptimeMillis() + 1200;
        sound.play(MediaActionSound.SHUTTER_CLICK);
    }

    private void recoverFrame() {
        if (state != State.CAPTURING) return;
        if (shutterFrame == null) { fail(); return; }
        Bitmap image = shutterFrame;
        shutterFrame = null;
        int rotation = frameRotation;
        click();
        close();
        events.recovered(image, rotation, shutterOutline);
    }

    boolean shoot() {
        if (state != State.PREVIEW || !firstFrame) return false;
        state = State.CAPTURING;
        main.removeCallbacks(inspect);
        previewRun.cancel();
        saveShutterFrame();
        deadline(shutterFrame == null ? 12000 : 5000);
        try {
            CaptureRequest.Builder b = request(CameraDevice.TEMPLATE_STILL_CAPTURE, reader.getSurface());
            b.set(CaptureRequest.JPEG_ORIENTATION, (sensorDegrees + holdingDegrees) % 360);
            b.set(CaptureRequest.JPEG_QUALITY, (byte) 96);
            session.stopRepeating();
            session.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureStarted(CameraCaptureSession s, CaptureRequest r, long timestamp, long frame) {
                    if (state == State.CAPTURING) click();
                }
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure failure) {
                    if (state == State.CAPTURING) {
                        android.util.Log.w("ChalkakCamera", "Still callback reason=" + failure.getReason()
                                + " exposed=" + failure.wasImageCaptured());
                        if (!failure.wasImageCaptured()) recoverFrame();
                        else if (shutterFrame != null) deadline(1500);
                    }
                }
            }, main);
            return true;
        } catch (CameraAccessException | RuntimeException e) {
            android.util.Log.w("ChalkakCamera", "Still request " + e.getClass().getSimpleName());
            fail();
            return false;
        }
    }

    private void onPhoto(ImageReader source) {
        if (state != State.CAPTURING) return;
        byte[] data;
        try (Image image = source.acquireNextImage()) {
            if (image == null) return;
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            data = new byte[buffer.remaining()];
            buffer.get(data);
        } catch (RuntimeException e) {
            android.util.Log.w("ChalkakCamera", "Reader " + e.getClass().getSimpleName());
            recoverFrame();
            return;
        }
        if (data.length < 4 || data[0] != -1 || data[1] != -40) { recoverFrame(); return; }
        click();
        close();
        events.captured(data);
    }

    private void fail() {
        if (state == State.CLOSED) return;
        android.util.Log.w("ChalkakCamera", "Interrupted during " + state);
        close();
        events.failed();
    }

    @Override public void close() {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        main.removeCallbacks(timeout);
        main.removeCallbacks(inspect);
        main.removeCallbacks(resumeAutomatic);
        if (shutterFrame != null) { shutterFrame.recycle(); shutterFrame = null; }
        view.setSurfaceTextureListener(null);
        previewRun.cancel();
        analysis.shutdownNow();
        rotation.disable();
        if (session != null) session.close();
        if (device != null) device.close();
        if (reader != null) reader.close();
        if (preview != null) preview.release();
        // MediaActionSound starts playback asynchronously. Closing the camera should not cut it short.
        if (soundReleaseAt == 0 || !main.postAtTime(sound::release, soundReleaseAt)) sound.release();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) { open(t); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) { transform(true); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { fail(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture t) {}
}
