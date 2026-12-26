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

    @Override public synchronized void close() throws OrtException { net.close(); }
}
