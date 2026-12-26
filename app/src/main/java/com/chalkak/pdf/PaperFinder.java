package com.chalkak.pdf;

import android.content.Context;

import ai.onnxruntime.OrtException;
import java.io.*;

/** Process-wide, lazily opened on a worker. An unavailable neural runtime leaves the edge detector usable. */
final class PaperFinder {
    private static CornerSession model;
    private static boolean unavailable;

    private PaperFinder() {}

    private static synchronized CornerSession model(Context context) {
        if (model != null || unavailable) return model;
        try (InputStream data = context.getAssets().open("corners.onnx");
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(4_767_987)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = data.read(buffer)) != -1;) bytes.write(buffer, 0, n);
            model = new CornerSession(bytes.toByteArray());
        } catch (IOException | OrtException | RuntimeException | LinkageError | OutOfMemoryError e) {
            unavailable = !Thread.currentThread().isInterrupted();
            android.util.Log.w("ChalkakScanner", "Native corner model unavailable");
        }
        return model;
    }

    static Quad find(Context context, int w, int h, int[] colors) {
        return find(context, w, h, colors, false);
    }

    static Quad find(Context context, int w, int h, int[] colors, boolean retry) {
        if (!Detector.supported(w, h, colors)) return null;
        CornerSession session = context == null ? null : model(context);
        if (session != null && !Thread.currentThread().isInterrupted()) {
            try { return session.find(w, h, colors, retry); }
            catch (OrtException | RuntimeException | LinkageError | OutOfMemoryError e) {
                android.util.Log.w("ChalkakScanner", "Frame analysis using edges");
            }
        }
        return Detector.find(w, h, colors);
    }

    static synchronized boolean ready() { return model != null; }

    static synchronized void release() {
        if (model == null) return;
        try { model.close(); } catch (OrtException ignored) { /* Closed by the runtime. */ }
        model = null;
    }
}
