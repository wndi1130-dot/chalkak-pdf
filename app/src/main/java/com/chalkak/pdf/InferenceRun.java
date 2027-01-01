package com.chalkak.pdf;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Cancellation belongs to one camera or one still. Never terminate another frame's native call. */
final class InferenceRun {
    private static final ThreadPoolExecutor STILLS = new ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), job -> {
                Thread thread = new Thread(job,"scan-inference");
                thread.setDaemon(true);
                return thread;
            });
    static { STILLS.allowCoreThreadTimeOut(true); }

    private volatile boolean stopped;
    private OrtSession.RunOptions active;

    boolean stopped() { return stopped || Thread.currentThread().isInterrupted(); }

    void check() {
        if (stopped()) throw new CancellationException("This image is no longer needed");
    }

    synchronized void cancel() {
        stopped = true;
        if (active != null) {
            try { active.setTerminate(true); }
            catch (OrtException | RuntimeException | LinkageError ignored) {
                // The owner remains responsible for closing the native options when run returns.
            }
        }
    }

    OrtSession.Result infer(OrtSession model, String name, OnnxTensor input) throws OrtException {
        Map<String,OnnxTensor> inputs = Collections.singletonMap(name,input);
        try (OrtSession.RunOptions options = new OrtSession.RunOptions()) {
            synchronized (this) {
                check();
                active = options;
            }
            try { return model.run(inputs,options); }
            finally { synchronized (this) { active = null; } }
        }
    }

    /** Only the caller can publish a result. A cancelled computation has no storage or UI callback. */
    <T> T automatic(Callable<T> engine, T fallback, long millis) {
        FutureTask<T> job = new FutureTask<>(engine);
        try {
            STILLS.execute(job);
            return job.get(millis,TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException | RejectedExecutionException | CancellationException unavailable) {
            // Keep the original and route it through review.
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Error && !(cause instanceof OutOfMemoryError) && !(cause instanceof LinkageError))
                throw (Error)cause;
        }
        cancel();
        job.cancel(true);
        STILLS.remove(job);
        return fallback;
    }
}
