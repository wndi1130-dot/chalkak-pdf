package com.chalkak.pdf;

/** Alternate detection inputs. Never write these pixels into the user's original image. */
final class Lighting {
    private Lighting() {}

    private static int percentile(int[] bins, int target) {
        int n = 0;
        for (int i = 0; i < 256; i++) if ((n += bins[i]) >= target) return i;
        return 255;
    }

    static int[] balance(int[] rgb, boolean liftShadows) {
        int[][] hist = new int[3][256];
        for (int pixel : rgb) {
            hist[0][pixel & 255]++;
            hist[1][(pixel >> 8) & 255]++;
            hist[2][(pixel >> 16) & 255]++;
        }
        int[][] lut = new int[3][256];
        for (int channel = 0; channel < 3; channel++) {
            int lo = Math.max(0, percentile(hist[channel], rgb.length / 100) - 4);
            int hi = percentile(hist[channel], rgb.length * 95 / 100);
            int span = Math.max(54, hi - lo);
            for (int i = 0; i < 256; i++) {
                double v = Math.min(1, Math.max(0, (i - lo) / (double) span));
                if (liftShadows) v = Math.pow(v, 0.49);
                lut[channel][i] = (int) (v * 245 + 5);
            }
        }
        int[] output = new int[rgb.length];
        for (int i = 0; i < rgb.length; i++) {
            int color = rgb[i];
            output[i] = 0xff000000 | (lut[2][(color >> 16) & 255] << 16)
                    | (lut[1][(color >> 8) & 255] << 8) | lut[0][color & 255];
        }
        return output;
    }

    /**
     * Exact sliding-window maximum along one strided line, using a monotonic deque of indices kept
     * in a primitive ring buffer. Runs in O(length) for the whole line instead of O(length*radius).
     */
    private static void lineMax(int[] src, int srcStart, int srcStep, int length,
                               int[] dst, int dstStart, int dstStep, int radius, int[] ring) {
        int capacity = ring.length, head = 0, count = 0, right = -1;
        for (int i = 0; i < length; i++) {
            int want = Math.min(length - 1, i + radius);
            while (right < want) {
                right++;
                int value = src[srcStart + right * srcStep];
                while (count > 0) {
                    int back = head + count - 1;
                    if (back >= capacity) back -= capacity;
                    if (src[srcStart + ring[back] * srcStep] > value) break;
                    count--;
                }
                int slot = head + count;
                if (slot >= capacity) slot -= capacity;
                ring[slot] = right;
                count++;
            }
            int left = Math.max(0, i - radius);
            while (count > 0 && ring[head] < left) {
                head++;
                if (head == capacity) head = 0;
                count--;
            }
            dst[dstStart + i * dstStep] = src[srcStart + ring[head] * srcStep];
        }
    }

    static int[] shadows(int[] rgb, int w, int h) {
        int radius = Math.max(3, Math.min(w, h) / 14);
        int[] gray = new int[rgb.length], horizontal = new int[rgb.length], out = new int[rgb.length];
        for (int i = 0; i < rgb.length; i++) gray[i] = PaperTone.gray(rgb[i]);
        // The deque never holds more than 2*radius+1 live indices.
        int[] ring = new int[2 * radius + 3];
        for (int y = 0; y < h; y++)
            lineMax(gray, y * w, 1, w, horizontal, y * w, 1, radius, ring);
        for (int x = 0; x < w; x++)
            lineMax(horizontal, x, w, h, out, x, w, radius, ring);
        for (int i = 0; i < rgb.length; i++) {
            int high = Math.max(48, out[i]);
            int c = rgb[i], result = 0xff000000;
            for (int shift = 0; shift < 24; shift += 8)
                result |= Math.min(255, ((c >> shift) & 255) * 234 / high) << shift;
            out[i] = result;
        }
        return out;
    }

    static int[] brighten(int[] rgb) {
        int[] table = new int[256], out = new int[rgb.length];
        for (int i = 0; i < 256; i++) table[i] = (int) Math.round(255 * Math.pow(i/255.0, 0.38));
        for (int i = 0; i < rgb.length; i++) {
            int p = rgb[i];
            out[i] = 0xff000000 | (table[(p >> 16) & 255] << 16)
                    | (table[(p >> 8) & 255] << 8) | table[p & 255];
        }
        return out;
    }

    static int[] preview(int[] rgb, int w, int h, int width, int height) {
        if (w == width && h == height) return rgb;
        int[] reduced = new int[width * height];
        for (int y = 0; y < height; y++) {
            int top = y * h / height, end = Math.max(top + 1, (y + 1) * h / height);
            for (int x = 0; x < width; x++) {
                int start = x * w / width, right = Math.max(start + 1, (x + 1) * w / width);
                int red = 0, green = 0, blue = 0;
                for (int a = top; a < end; a++) for (int b = start; b < right; b++) {
                    int color = rgb[a * w + b];
                    red += (color >> 16) & 255;
                    green += (color >> 8) & 255;
                    blue += color & 255;
                }
                int n = (end - top) * (right - start);
                reduced[y*width+x] = 0xff000000 | (red / n << 16) | (green / n << 8) | blue / n;
            }
        }
        return reduced;
    }
}
