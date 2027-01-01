package com.chalkak.pdf;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

/** A single immutable model with a reusable scratch tensor. Never receives document files or paths. */
final class CornerSession implements AutoCloseable {
    private static final int TENSOR_SIZE = PaperCorners.SIDE * PaperCorners.SIDE * 3;
    private static final float[] ZEROS = new float[TENSOR_SIZE];
    private final float[] scratch = new float[TENSOR_SIZE];
    private final OrtEnvironment env;
    private final OrtSession net;
    private final FloatBuffer tensor = ByteBuffer.allocateDirect(TENSOR_SIZE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    CornerSession(byte[] weights) throws OrtException {
        env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            net = env.createSession(weights, options);
        }
    }

    PaperCorners predict(int w, int h, int[] rgb) throws OrtException {
        return predict(w,h,rgb,new InferenceRun());
    }

    private synchronized PaperCorners predict(int w, int h, int[] rgb, InferenceRun run) throws OrtException {
        run.check();
        int side = PaperCorners.SIDE;
        try (OnnxTensor input = OnnxTensor.createTensor(env, PaperCorners.input(w, h, rgb, tensor, scratch),
                new long[]{1, 3, side, side});
                OrtSession.Result result = run.infer(net,"img",input)) {
            OnnxTensor heatmap = (OnnxTensor) result.get(0);
            long[] shape = heatmap.getInfo().getShape();
            if (shape.length != 4 || shape[0] != 1 || shape[1] != 4) return null;
            return PaperCorners.decode(heatmap.getFloatBuffer(), (int) shape[3], (int) shape[2]);
        } finally {
            // One bulk copy clears the tensor; per-element puts cost more than the inference setup.
            tensor.clear();
            tensor.put(ZEROS);
            tensor.clear();
            Arrays.fill(scratch, 0f);
        }
    }

    Quad find(int w, int h, int[] rgb, boolean retry) throws OrtException {
        return candidates(w,h,rgb,retry).best();
    }

    PageBoundary candidates(int w, int h, int[] rgb, boolean retry) throws OrtException {
        return candidates(w, h, rgb, retry, false);
    }

    PageBoundary candidates(int w, int h, int[] rgb, boolean retry, boolean live) throws OrtException {
        return candidates(w,h,rgb,retry,live,new PageBoundary(w,h,rgb,live),new InferenceRun());
    }

    PageBoundary candidates(int w, int h, int[] rgb, boolean retry, boolean live,
                            PageBoundary votes, InferenceRun run) throws OrtException {
        run.check();
        votes.add(predict(w, h, rgb, run));
        run.check();
        if (!retry && votes.settled()) return finish(votes,w,h,rgb,live,run);
        votes.add(predict(w, h, Lighting.balance(rgb, true), run));
        run.check();
        if (!retry && votes.settled()) return finish(votes,w,h,rgb,live,run);
        votes.add(predict(w, h, Lighting.shadows(rgb, w, h), run));
        run.check();
        // The viewfinder stops here: two extra exposures already cost a whole preview frame.
        if (live || (!retry && votes.settled())) return finish(votes,w,h,rgb,live,run);
        int max = Math.max(w, h);
        if (max > 256) {
            int rw = Math.max(24, Math.round(w * 256f / max));
            int rh = Math.max(24, Math.round(h * 256f / max));
            votes.add(predict(rw, rh, Lighting.preview(rgb, w, h, rw, rh), run));
            run.check();
            if (!retry && votes.settled()) return finish(votes,w,h,rgb,false,run);
        }
        if (retry || !votes.settled()) votes.add(predict(w, h, Lighting.brighten(rgb), run));
        run.check();
        // Sideways captures can miss all upright passes. Try the other three orientations only when
        // retrying or when no upright proposal succeeded; rotated-only votes always keep review on.
        if (retry || votes.missing()) {
            int n = rgb.length;
            int[] inverted = new int[n];
            for (int i = 0; i < n; i++) inverted[n - 1 - i] = rgb[i];
            PaperCorners other = predict(w, h, inverted, run);
            if (other != null)
                votes.add(new PaperCorners(votes.align(other.quad.rotated(2)), other.minimum, other.mean), true);
            if (retry || !votes.settled()) {
                int[] turned = new int[n];
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++) turned[x * h + (h - 1 - y)] = rgb[y * w + x];
                other = predict(h, w, turned, run);
                if (other != null && other.minimum >= .54)
                    votes.add(new PaperCorners(votes.align(other.quad.rotated(3)), other.minimum, other.mean), true);
            }
            if (retry || !votes.settled()) {
                int[] turned = new int[n];
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++) turned[(w - 1 - x) * h + y] = rgb[y * w + x];
                other = predict(h, w, turned, run);
                if (other != null && other.minimum >= .54)
                    votes.add(new PaperCorners(votes.align(other.quad.rotated(1)), other.minimum, other.mean), true);
            }
        }
        return finish(votes,w,h,rgb,false,run);
    }

    private PageBoundary finish(PageBoundary votes, int w, int h, int[] rgb, boolean live,
                                InferenceRun run) throws OrtException {
        run.check();
        if (!live && votes.needsContext()) votes.addContext(contextView(w,h,rgb,run));
        return votes;
    }

    // Give the network a neutral margin to distinguish a page edge from the image boundary.
    // Reject corners on artificial pixels. A context-only result always keeps review enabled.
    private PaperCorners contextView(int w, int h, int[] rgb, InferenceRun run) throws OrtException {
        int bx = w/12, by = h/12, pw = w + 2*bx, ph = h + 2*by;
        int[] padded = new int[pw*ph];
        Arrays.fill(padded, 0xff949494);
        for (int y=0;y<h;y++) System.arraycopy(rgb, y*w, padded, (y+by)*pw+bx, w);
        PaperCorners extra = predict(pw,ph,padded,run);
        if (extra == null) return null;
        float[] p = extra.quad.coordinates();
        for (int j=0;j<8;j+=2) {
            p[j] = (p[j]*pw-bx)/w;
            p[j+1] = (p[j+1]*ph-by)/h;
        }
        return Quad.valid(p) ? new PaperCorners(new Quad(p),extra.minimum,extra.mean) : null;
    }

    @Override public synchronized void close() throws OrtException { net.close(); }
}
