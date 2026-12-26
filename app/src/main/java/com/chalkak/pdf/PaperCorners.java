package com.chalkak.pdf;

import java.nio.FloatBuffer;

/** Peaks are in TL, TR, BR, BL order. Missing or ambiguous peaks are safer to leave uncut. */
final class PaperCorners {
    static final int SIDE = 256;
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
        if (!Quad.valid(xy) || Quad.area(xy) < 0.065 || total < 2.48) return null;
        return new PaperCorners(new Quad(xy), weakest, total / 4.0);
    }

    // DocAligner LCNet100 uses a square BGR tensor in channel-first order, scaled to [0, 1].
    static FloatBuffer input(int width, int height, int[] rgb, FloatBuffer dst) {
        if (width < 2 || height < 2 || rgb.length != width * height || dst.capacity() != SIDE * SIDE * 3)
            throw new IllegalArgumentException("Input shape");
        dst.clear();
        int[] histogram = new int[256];
        int n = 0;
        for (int i = 0; i < rgb.length; i += 13) {
            histogram[PaperTone.gray(rgb[i])]++;
            n++;
        }
        int high = 255, tail = n / 20;
        while (high > 0 && (tail -= histogram[high]) >= 0) high--;
        // Normalize only the input tensor. The stored photograph is never changed.
        float gain = high < 216 ? Math.min(2.2f, 248f / Math.max(1, high)) : 1f;
        for (int y = 0; y < SIDE; y++) {
            float py = Math.max(0f, (y + 0.5f) * height / SIDE - 0.5f);
            int y0 = (int) py, y1 = Math.min(y0 + 1, height - 1);
            float dy = py - y0;
            for (int x = 0; x < SIDE; x++) {
                float px = Math.max(0f, (x + 0.5f) * width / SIDE - 0.5f);
                int x0 = (int) px, x1 = Math.min(x0 + 1, width - 1);
                float dx = px - x0;
                int a = rgb[y0 * width + x0], b = rgb[y0 * width + x1];
                int c = rgb[y1 * width + x0], d = rgb[y1 * width + x1];
                for (int channel = 0; channel < 3; channel++) {
                    int shift = channel * 8;
                    float top = ((a >> shift) & 255) * (1-dx) + ((b >> shift) & 255) * dx;
                    float bottom = ((c >> shift) & 255) * (1-dx) + ((d >> shift) & 255) * dx;
                    float sample = (top * (1-dy) + bottom * dy) * gain;
                    dst.put(channel * SIDE * SIDE + y * SIDE + x, Math.min(1f, sample / 255f));
                }
            }
        }
        return dst;
    }
}
