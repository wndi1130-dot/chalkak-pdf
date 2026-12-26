package com.chalkak.pdf;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;

/** A second opinion on the outline, useful when a dark cover contains a high-contrast picture. */
final class ForegroundSession implements AutoCloseable {
    private static final int SIZE = 320;
    private static final float[] MEAN = {.485f, .456f, .406f};
    private static final float[] STD = {.229f, .224f, .225f};
    private final OrtEnvironment env;
    private final OrtSession model;
    private final String inputName;
    private final FloatBuffer input = ByteBuffer.allocateDirect(SIZE*SIZE*12)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    ForegroundSession(byte[] weights) throws OrtException {
        env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(2);
            opts.setInterOpNumThreads(1);
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            model = env.createSession(weights, opts);
            inputName = model.getInputNames().iterator().next();
        }
    }

    private void sample(int w, int h, int[] rgb) {
        int peak = 1;
        for (int pixel : rgb)
            peak = Math.max(peak, Math.max((pixel>>16)&255, Math.max((pixel>>8)&255, pixel&255)));
        input.clear();
        for (int y = 0; y < SIZE; y++) {
            float py = Math.max(0, (y+.5f)*h/SIZE-.5f);
            int top = (int) py, bottom = Math.min(h-1,top+1);
            float fy = py-top;
            for (int x = 0; x < SIZE; x++) {
                float px = Math.max(0, (x+.5f)*w/SIZE-.5f);
                int left = (int) px, right = Math.min(w-1,left+1);
                float fx = px-left;
                int a = rgb[top*w+left], b = rgb[top*w+right];
                int c = rgb[bottom*w+left], d = rgb[bottom*w+right];
                for (int k=0;k<3;k++) {
                    int shift = 16-k*8;
                    float upper = ((a>>shift)&255)*(1-fx) + ((b>>shift)&255)*fx;
                    float lower = ((c>>shift)&255)*(1-fx) + ((d>>shift)&255)*fx;
                    float v = upper+(lower-upper)*fy;
                    input.put(k*SIZE*SIZE+y*SIZE+x, (v/peak-MEAN[k])/STD[k]);
                }
            }
        }
    }

    synchronized PageMask predict(int w, int h, int[] rgb) throws OrtException {
        sample(w,h,rgb);
        try (OnnxTensor data = OnnxTensor.createTensor(env,input,new long[]{1,3,SIZE,SIZE});
                OrtSession.Result outputs = model.run(Collections.singletonMap(inputName,data))) {
            FloatBuffer map = ((OnnxTensor)outputs.get(0)).getFloatBuffer();
            byte[] confidence = new byte[SIZE*SIZE];
            for (int i=0;i<confidence.length;i++)
                confidence[i]=(byte)Math.round(Math.max(0,Math.min(1,map.get(i)))*255);
            return new PageMask(confidence,SIZE);
        } finally {
            input.clear();
            for (int i=0;i<input.capacity();i++) input.put(i,0);
        }
    }

    @Override public synchronized void close() throws OrtException { model.close(); }
}
