package com.chalkak.pdf;

import android.content.Context;

import ai.onnxruntime.OrtException;
import java.io.*;

/** Process-wide, lazily opened on a worker. An unavailable neural runtime leaves the edge detector usable. */
final class PaperFinder {
    // The viewfinder must yield to the shutter. A slow inference never blocks manual review.
    private static final long AUTOMATIC_MILLIS = 2800;
    /** A transient allocation failure must not disable the model for the rest of the session. */
    private static final long RETRY_NANOS = 60_000_000_000L;
    private static CornerSession model;
    private static ForegroundSession foreground;
    private static boolean unavailable, noForeground;
    private static long modelRetryAt, foregroundRetryAt;

    static final class Finding {
        final Quad outline;
        final boolean review, limited;
        Finding(Quad outline, boolean review) { this(outline,review,false); }
        Finding(Quad outline, boolean review, boolean limited) {
            this.outline = outline;
            this.review = review;
            this.limited = limited;
        }
    }

    private PaperFinder() {}

    private static byte[] weights(Context context, String name, int length) throws IOException {
        byte[] bytes = new byte[length];
        try (InputStream data = context.getAssets().open(name)) {
            int offset=0;
            while (offset<length) {
                int n=data.read(bytes,offset,length-offset);
                if (n<0) throw new EOFException("Incomplete model");
                offset+=n;
            }
            if (data.read()!=-1) throw new IOException("Unexpected model size");
        }
        return bytes;
    }

    private static boolean cooling(long until) { return until != 0 && System.nanoTime() - until < 0; }

    private static synchronized CornerSession model(Context context) {
        if (model != null || unavailable || cooling(modelRetryAt)) return model;
        try {
            model = new CornerSession(weights(context, "corners.onnx", 4_767_987));
            modelRetryAt = 0;
        } catch (OutOfMemoryError e) {
            // Memory pressure on a busy device: try again after a short cooldown.
            modelRetryAt = System.nanoTime() + RETRY_NANOS;
            android.util.Log.w("ChalkakScanner", "Corner model out of memory, will retry");
        } catch (IOException | OrtException | RuntimeException | LinkageError e) {
            unavailable = !Thread.currentThread().isInterrupted();
            android.util.Log.w("ChalkakScanner", "Native corner model unavailable");
        }
        return model;
    }

    private static synchronized ForegroundSession secondPass(Context context) {
        if (foreground != null || noForeground || cooling(foregroundRetryAt)) return foreground;
        try {
            foreground = new ForegroundSession(weights(context, "u2netp.onnx", 4_574_861));
            foregroundRetryAt = 0;
        } catch (OutOfMemoryError e) {
            foregroundRetryAt = System.nanoTime() + RETRY_NANOS;
            android.util.Log.w("ChalkakScanner", "Foreground model out of memory, will retry");
        } catch (IOException | OrtException | RuntimeException | LinkageError e) {
            noForeground = !Thread.currentThread().isInterrupted();
            android.util.Log.w("ChalkakScanner", "Using corner model without foreground model");
        }
        return foreground;
    }

    static Quad preview(Context context, int w, int h, int[] colors, boolean afterMiss, InferenceRun run) {
        if (run.stopped() || !Detector.supported(w,h,colors)) return null;
        PageBoundary votes = new PageBoundary(w,h,colors,true);
        return evaluate(context,w,h,colors,false,true,afterMiss,votes,run).outline;
    }

    static Finding scan(Context context, int w, int h, int[] colors) {
        if (!Detector.supported(w,h,colors)) return new Finding(null,true);
        PageBoundary votes = new PageBoundary(w,h,colors);
        // Save the purely geometric decision before the worker adds any model votes. A late
        // result cannot change this immutable shape, the draft, or a user's subsequent edit.
        Finding provisional = new Finding(votes.best(),true,true);
        if (context == null || Thread.currentThread().isInterrupted()) return provisional;
        Context app = context.getApplicationContext();
        InferenceRun run = new InferenceRun();
        return run.automatic(() -> evaluate(app,w,h,colors,false,false,false,votes,run),
                provisional, AUTOMATIC_MILLIS);
    }

    static Quad find(Context context, int w, int h, int[] colors, boolean retry) {
        if (!Detector.supported(w,h,colors)) return null;
        // Explicit "Find again" retains the full search even on a slow device.
        return evaluate(context,w,h,colors,retry,false,false,
                new PageBoundary(w,h,colors),new InferenceRun()).outline;
    }

    private static Finding evaluate(Context context, int w, int h, int[] colors, boolean retry,
                                    boolean live, boolean afterMiss, PageBoundary votes, InferenceRun run) {
        if (run.stopped()) return new Finding(null,true);
        CornerSession session = context == null ? null : model(context);
        if (session != null && !run.stopped()) {
            try {
                session.candidates(w,h,colors,retry,live,votes,run);
                boolean extra = live ? afterMiss && votes.missing() : retry || votes.wantsForeground();
                if (extra && !run.stopped()) {
                    ForegroundSession region = secondPass(context);
                    if (region != null && !run.stopped()) {
                        PageMask mask = region.predict(w,h,colors,run);
                        run.check();
                        Quad chosen = votes.withMask(mask);
                        return new Finding(chosen, votes.reviewSuggested(chosen,mask));
                    }
                }
                Quad chosen = votes.best();
                return new Finding(chosen, votes.reviewSuggested(chosen,null));
            } catch (OrtException | RuntimeException | LinkageError | OutOfMemoryError e) {
                if (run.stopped()) return new Finding(null,true);
                android.util.Log.w("ChalkakScanner", "Frame analysis using available evidence");
            }
        }
        return new Finding(votes.best(),true);
    }

    static synchronized boolean ready() { return model != null; }
    static synchronized boolean foregroundReady() { return foreground != null; }

    static synchronized void release() {
        if (foreground != null) {
            try { foreground.close(); } catch (OrtException ignored) { /* Nothing else owns the session. */ }
            foreground = null;
        }
        if (model != null) {
            try { model.close(); } catch (OrtException ignored) { /* Closed by the runtime. */ }
            model = null;
        }
        // Deterministic failures stay latched; only transient allocation failures are forgotten.
        modelRetryAt = 0;
        foregroundRetryAt = 0;
    }
}
