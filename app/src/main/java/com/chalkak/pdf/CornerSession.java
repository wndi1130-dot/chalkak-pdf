package com.chalkak.pdf;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;

/** A single immutable model with a reusable scratch tensor. Never receives document files or paths. */
final class CornerSession implements AutoCloseable {
    private final OrtEnvironment env;
    private final OrtSession net;
    private final FloatBuffer tensor = ByteBuffer.allocateDirect(PaperCorners.SIDE * PaperCorners.SIDE * 12)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    CornerSession(byte[] weights) throws OrtException {
        env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            net = env.createSession(weights, options);
        }
    }

    synchronized PaperCorners predict(int w, int h, int[] rgb) throws OrtException {
        int side = PaperCorners.SIDE;
        try (OnnxTensor input = OnnxTensor.createTensor(env, PaperCorners.input(w, h, rgb, tensor),
                new long[]{1, 3, side, side});
                OrtSession.Result result = net.run(Collections.singletonMap("img", input))) {
            OnnxTensor heatmap = (OnnxTensor) result.get(0);
            long[] shape = heatmap.getInfo().getShape();
            if (shape.length != 4 || shape[0] != 1 || shape[1] != 4) return null;
            return PaperCorners.decode(heatmap.getFloatBuffer(), (int) shape[3], (int) shape[2]);
        } finally {
            tensor.clear();
            for (int i = 0; i < tensor.capacity(); i++) tensor.put(i, 0);
        }
    }

    Quad find(int w, int h, int[] rgb, boolean retry) throws OrtException {
        return candidates(w,h,rgb,retry).best();
    }

    PageBoundary candidates(int w, int h, int[] rgb, boolean retry) throws OrtException {
        PageBoundary votes = new PageBoundary(w, h, rgb);
        votes.add(predict(w, h, rgb));
        if (!retry && votes.settled()) return votes;
        votes.add(predict(w, h, Lighting.balance(rgb, true)));
        if (!retry && votes.settled()) return votes;
        votes.add(predict(w, h, Lighting.shadows(rgb, w, h)));
        if (!retry && votes.settled()) return votes;
        int max = Math.max(w, h);
        if (max > 256) {
            int rw = Math.max(24, Math.round(w * 256f / max));
            int rh = Math.max(24, Math.round(h * 256f / max));
            votes.add(predict(rw, rh, Lighting.preview(rgb, w, h, rw, rh)));
        }
        if (retry || !votes.settled()) votes.add(predict(w, h, Lighting.brighten(rgb)));
        if (retry || votes.missing()) {
            int[] inverted = new int[rgb.length];
            for (int i=0;i<rgb.length;i++) inverted[inverted.length-i-1] = rgb[i];
            PaperCorners other = predict(w, h, inverted);
            if (other != null) votes.add(new PaperCorners(other.quad.rotated(2), other.minimum, other.mean));
        }
        return votes;
    }

    @Override public synchronized void close() throws OrtException { net.close(); }
}
