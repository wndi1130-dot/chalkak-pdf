package com.chalkak.pdf;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

/** A second opinion on the outline, useful when a dark cover contains a high-contrast picture. */
final class ForegroundSession implements AutoCloseable {
    private static final int SIZE = 320;
    private static final int TENSOR_SIZE = SIZE * SIZE * 3;
    private static final float[] MEAN = {.485f, .456f, .406f};
    private static final float[] STD = {.229f, .224f, .225f};
    private static final float[] ZEROS = new float[TENSOR_SIZE];
    private final float[] scratch = new float[TENSOR_SIZE];
    private final OrtEnvironment env;
    private final OrtSession model;
    private final String inputName;
    private final FloatBuffer input = ByteBuffer.allocateDirect(TENSOR_SIZE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    ForegroundSession(byte[] weights) throws OrtException {
        env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(2);
            opts.setInterOpNumThreads(1);
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            model = env.createSession(weights, opts);
            inputName = model.getInputNames().iterator().next();
        }
    }

    private void sample(int w, int h, int[] rgb) {
        int peak = 1;
        for (int pixel : rgb)
            peak = Math.max(peak, Math.max((pixel>>16)&255, Math.max((pixel>>8)&255, pixel&255)));
        int plane = SIZE * SIZE;
        for (int y = 0; y < SIZE; y++) {
            float py = Math.max(0f, (y+.5f)*h/SIZE-.5f);
            int top = (int) py, bottom = Math.min(h-1,top+1);
            float fy = py-top;
            int row0 = top*w, row1 = bottom*w, base = y*SIZE;
            for (int x = 0; x < SIZE; x++) {
                float px = Math.max(0f, (x+.5f)*w/SIZE-.5f);
                int left = (int) px, right = Math.min(w-1,left+1);
                float fx = px-left;
                int a = rgb[row0+left], b = rgb[row0+right];
                int c = rgb[row1+left], d = rgb[row1+right];
                int at = base+x;
                for (int k=0;k<3;k++) {
                    int shift = 16-k*8;
                    float upper = ((a>>shift)&255)*(1-fx) + ((b>>shift)&255)*fx;
                    float lower = ((c>>shift)&255)*(1-fx) + ((d>>shift)&255)*fx;
                    float v = upper+(lower-upper)*fy;
                    scratch[k*plane+at] = (v/peak-MEAN[k])/STD[k];
                }
            }
        }
        // OnnxTensor.createTensor reads position 0 up to the limit, so rewind instead of flipping.
        input.clear();
        input.put(scratch);
        input.rewind();
    }

    PageMask predict(int w, int h, int[] rgb) throws OrtException {
        return predict(w,h,rgb,new InferenceRun());
    }

    synchronized PageMask predict(int w, int h, int[] rgb, InferenceRun run) throws OrtException {
        run.check();
        try {
            sample(w,h,rgb);
            try (OnnxTensor data = OnnxTensor.createTensor(env,input,new long[]{1,3,SIZE,SIZE});
                    OrtSession.Result outputs = run.infer(model,inputName,data)) {
                FloatBuffer map = ((OnnxTensor)outputs.get(0)).getFloatBuffer();
                byte[] confidence = new byte[SIZE*SIZE];
                for (int i=0;i<confidence.length;i++)
                    confidence[i]=(byte)Math.round(Math.max(0,Math.min(1,map.get(i)))*255);
                return new PageMask(confidence,SIZE);
            }
        } finally {
            input.clear();
            input.put(ZEROS);
            input.clear();
            Arrays.fill(scratch, 0f);
        }
    }

    @Override public synchronized void close() throws OrtException { model.close(); }
}
