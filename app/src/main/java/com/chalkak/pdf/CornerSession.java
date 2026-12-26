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

    private static double area(Quad q) { return q == null ? 0 : Quad.area(q.coordinates()); }

    private static Quad choose(Quad current, Quad alternative) {
        if (alternative == null) return current;
        if (current == null) return alternative;
        if (current.distance(alternative) < 0.04) return current;
        // A shadow across a sheet can look like the top of a smaller document.
        return Detector.encloses(alternative, current) ? alternative : current;
    }

    Quad find(int w, int h, int[] rgb, boolean retry) throws OrtException {
        PaperCorners raw = predict(w, h, rgb);
        Quad chosen = Detector.combine(w, h, rgb, raw);
        if (!retry && area(chosen) >= 0.30 && (raw == null || raw.minimum > 0.61)) return chosen;
        PaperCorners balanced = predict(w, h, Lighting.balance(rgb, true));
        Quad second = Detector.combine(w, h, rgb, balanced);
        chosen = choose(chosen, second);
        if (!retry && area(chosen) >= 0.30) return chosen;
        PaperCorners local = predict(w, h, Lighting.shadows(rgb, w, h));
        Quad third = Detector.combine(w, h, rgb, local);
        chosen = choose(chosen, third);
        if (chosen != null && !retry) return chosen;
        int max = Math.max(w, h);
        if (max > 256) {
            int rw = Math.max(24, Math.round(w * 256f / max));
            int rh = Math.max(24, Math.round(h * 256f / max));
            int[] reduced = Lighting.preview(rgb, w, h, rw, rh);
            Quad low = Detector.combine(w, h, rgb, predict(rw, rh, reduced));
            chosen = choose(chosen, low);
        }
        if (chosen == null || retry)
            chosen = choose(chosen, Detector.combine(w, h, rgb, predict(w, h, Lighting.brighten(rgb))));
        return chosen;
    }

    @Override public synchronized void close() throws OrtException { net.close(); }
}
