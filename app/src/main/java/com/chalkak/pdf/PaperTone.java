package com.chalkak.pdf;

import java.util.Arrays;

/** Estimates the paper white point per tile. The filter never synthesizes strokes. */
final class PaperTone {
    private final int step, cols, rows;
    private final int[] white;

    PaperTone(int width, int height) {
        step = Math.max(24, Math.min(width, height) / 12);
        cols = (width + step - 1) / step;
        rows = (height + step - 1) / step;
        white = new int[cols * rows];
    }

    static int gray(int rgb) {
        return (77 * ((rgb >> 16) & 255) + 150 * ((rgb >> 8) & 255) + 29 * (rgb & 255)) >> 8;
    }

    void sampleStrip(int[] pixels, int width, int length, int top) {
        int[] histogram = new int[256];
        for (int tx = 0; tx < cols; tx++) {
            Arrays.fill(histogram, 0);
            int end = Math.min(width, (tx + 1) * step);
            for (int y = 0; y < length; y += 2)
                for (int x = tx * step; x < end; x += 2)
                    histogram[gray(pixels[y * width + x])]++;
            int remaining = ((end - tx * step + 1) / 2) * ((length + 1) / 2) * 14 / 100;
            int level = 255;
            while (level > 0 && (remaining -= histogram[level]) >= 0) level--;
            white[top / step * cols + tx] = Math.max(114, level);
        }
    }

    int stripHeight() { return step; }

    private static int clamp(int n) { return Math.min(255, Math.max(0, n)); }

    void applyStrip(int[] pixels, int width, int length, int top, Page.Tone tone) {
        if (tone == Page.Tone.COLOR) return;
        for (int y = 0; y < length; y++) {
            int fy = Math.max(0, (top + y) * 256 / step - 128);
            int low = (fy >> 8) * cols, high = Math.min(low + cols, (rows - 1) * cols), dy = fy & 255;
            for (int x = 0; x < width; x++) {
                int fx = Math.max(0, x * 256 / step - 128);
                int l = fx >> 8, r = Math.min(cols - 1, l + 1), dx = fx & 255;
                int a = white[low + l] * (256 - dx) + white[low + r] * dx;
                int b = white[high + l] * (256 - dx) + white[high + r] * dx;
                int level = (a * (256 - dy) + b * dy) >> 16;
                int i = y * width + x, color = pixels[i];
                int red = (color >> 16) & 255, green = (color >> 8) & 255, blue = color & 255;
                int light = gray(color);
                int target = clamp((light * 281 / level) - 27);
                if (tone == Page.Tone.MONO) {
                    int v = clamp((target - 158) * 3 / 2 + 158);
                    pixels[i] = 0xff000000 | (v * 0x10101);
                } else {
                    int change = target - light;
                    pixels[i] = 0xff000000 | (clamp(red + change) << 16) | (clamp(green + change) << 8)
                            | clamp(blue + change);
                }
            }
        }
    }

    static boolean blurry(int[] rgb, int w, int h, Quad q) {
        double energy = 0;
        int samples = 0;
        for (int y = 2; y < h - 2; y += 2) {
            for (int x = 2; x < w - 2; x += 2) {
                boolean inside = true;
                for (int k = 0; k < 4; k++) {
                    int next = (k + 1) & 3;
                    double cross = (q.x(next) - q.x(k)) * ((double) y / h - q.y(k))
                            - (q.y(next) - q.y(k)) * ((double) x / w - q.x(k));
                    if (cross < 0.012) { inside = false; break; }
                }
                if (!inside) continue;
                int i = y * w + x;
                double v = 4 * gray(rgb[i]) - gray(rgb[i - 1]) - gray(rgb[i + 1])
                        - gray(rgb[i - w]) - gray(rgb[i + w]);
                energy += Math.min(v * v, 4000);
                samples++;
            }
        }
        return samples > 100 && energy < 22 * samples;
    }
}
