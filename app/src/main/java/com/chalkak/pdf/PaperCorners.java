package com.chalkak.pdf;

import java.nio.FloatBuffer;

/** Peaks are in TL, TR, BR, BL order. Missing or ambiguous peaks are safer to leave uncut. */
final class PaperCorners {
    static final int SIDE = 256;
    private static final int TENSOR_SIZE = SIDE * SIDE * 3;
    final Quad quad;
    final double minimum;
    final double mean;

    PaperCorners(Quad quad, double minimum, double mean) {
        this.quad = quad;
        this.minimum = minimum;
        this.mean = mean;
    }

    static PaperCorners decode(FloatBuffer maps, int width, int height) {
        if (maps == null || width < 8 || height < 8 || width > 512 || height > 512
                || maps.limit() != width * height * 4) return null;
        int plane = width * height;
        double weakest = 1, total = 0;
        float[] xy = new float[8];
        for (int corner = 0; corner < 4; corner++) {
            int offset = corner * plane, peak = -1;
            float confidence = 0;
            for (int i = 0; i < plane; i++) {
                float v = maps.get(i + offset);
                if (!Float.isFinite(v)) return null;
                if (v > confidence) { confidence = v; peak = i; }
            }
            if (confidence < 0.31f) return null;
            int cx = peak % width, cy = peak / width;
            double mx = 0, my = 0, mass = 0;
            for (int y = Math.max(0, cy - 6); y <= Math.min(height - 1, cy + 6); y++) {
                for (int x = Math.max(0, cx - 6); x <= Math.min(width - 1, cx + 6); x++) {
                    double value = maps.get(offset + y * width + x);
                    if (value < Math.max(0.22, confidence * 0.38)) continue;
                    double wt = value * value;
                    mass += wt;
                    mx += wt * (x + 0.5);
                    my += wt * (y + 0.5);
                }
            }
            if (mass < 0.18) return null;
            xy[2 * corner] = (float) (mx / (mass * width));
            xy[2 * corner + 1] = (float) (my / (mass * height));
            total += confidence;
            weakest = Math.min(weakest, confidence);
        }
        if (!Quad.valid(xy) || total < 2.48) return null;
        double area = Quad.area(xy);
        if (area < .020 || (area < .065 && (weakest < .56 || total < 2.67))) return null;
        return new PaperCorners(new Quad(xy), weakest, total / 4.0);
    }

    // DocAligner LCNet100 uses a square BGR tensor in channel-first order, scaled to [0, 1].
    static FloatBuffer input(int width, int height, int[] rgb, FloatBuffer dst) {
        return input(width, height, rgb, dst, new float[TENSOR_SIZE]);
    }

    /**
     * Same tensor, but the caller owns the heap scratch so a preview frame does not allocate.
     * Values are filled in memory first and copied once; per-element JNI puts cost a frame budget.
     */
    static FloatBuffer input(int width, int height, int[] rgb, FloatBuffer dst, float[] scratch) {
        if (width < 2 || height < 2 || rgb.length != width * height || dst.capacity() != TENSOR_SIZE)
            throw new IllegalArgumentException("Input shape");
        float[] buf = scratch != null && scratch.length == TENSOR_SIZE ? scratch : new float[TENSOR_SIZE];
        // A 2D stride samples the whole frame. A flat stride only lands on a few columns per row.
        int stepY = Math.max(1, height / 64), stepX = Math.max(1, width / 64);
        int[] histogram = new int[256];
        int n = 0;
        for (int y = 0; y < height; y += stepY) {
            int row = y * width;
            for (int x = 0; x < width; x += stepX) {
                histogram[PaperTone.gray(rgb[row + x])]++;
                n++;
            }
        }
        int high = 255, tail = n / 20;
        while (high > 0 && (tail -= histogram[high]) >= 0) high--;
        // Normalize only the input tensor. The stored photograph is never changed.
        float gain = high < 216 ? Math.min(2.2f, 248f / Math.max(1, high)) : 1f;
        int plane = SIDE * SIDE;
        for (int y = 0; y < SIDE; y++) {
            float py = Math.max(0f, (y + 0.5f) * height / SIDE - 0.5f);
            int y0 = (int) py, y1 = Math.min(y0 + 1, height - 1);
            float dy = py - y0;
            int row0 = y0 * width, row1 = y1 * width, base = y * SIDE;
            for (int x = 0; x < SIDE; x++) {
                float px = Math.max(0f, (x + 0.5f) * width / SIDE - 0.5f);
                int x0 = (int) px, x1 = Math.min(x0 + 1, width - 1);
                float dx = px - x0;
                int a = rgb[row0 + x0], b = rgb[row0 + x1];
                int c = rgb[row1 + x0], d = rgb[row1 + x1];
                int at = base + x;
                for (int channel = 0; channel < 3; channel++) {
                    int shift = channel * 8;
                    float top = ((a >> shift) & 255) * (1-dx) + ((b >> shift) & 255) * dx;
                    float bottom = ((c >> shift) & 255) * (1-dx) + ((d >> shift) & 255) * dx;
                    float sample = (top * (1-dy) + bottom * dy) * gain;
                    buf[channel * plane + at] = Math.min(1f, sample / 255f);
                }
            }
        }
        // OnnxTensor.createTensor reads the whole buffer between position 0 and the limit.
        dst.clear();
        dst.put(buf);
        dst.rewind();
        return dst;
    }
}
