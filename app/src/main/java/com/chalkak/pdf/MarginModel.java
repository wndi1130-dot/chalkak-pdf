package com.chalkak.pdf;

/** Classifies a detached strip along a page edge. Only the optional cleanup uses the result. */
final class MarginModel {
    static final class Strip {
        final int depth;
        final double[] features;

        Strip(int depth, double[] features) {
            this.depth = depth;
            this.features = features;
        }

        // The decision tree is trained only on synthetic examples. Its source and the
        // independent holdout check live in TrainMargins.
        boolean predicted() {
            double[] x = features;
            if (x[6] >= .0625) return x[0] >= .140625;
            if (x[4] < .34375) return x[5] < .15625 && x[1] < .796875;
            return x[3] < 1 || x[2] >= .515625 && x[6] >= .015625
                    || x[2] >= .65625 && x[6] < -.015625;
        }
    }

    private MarginModel() {}

    private static int chroma(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        return Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
    }

    // Index from the outside in, omitting corners so a strip from another side cannot vote twice.
    static Strip measure(int[] rgb, int w, int h, int side) {
        return measure(rgb, w, h, side, 0, (side & 1) == 0 ? w : h);
    }

    private static Strip measure(int[] rgb, int w, int h, int side, int begin, int span) {
        int depth = (side & 1) == 0 ? h : w;
        if (Math.min(w, h) < 140) return null;
        int omit = Math.max(3, span / 20), length = span - 2 * omit;
        int max = Math.max(3, depth * 42 / 1000), gap = Math.max(4, depth / 42);
        int origin = side == 0 || side == 3 ? 0 : side == 1 ? w - 1 : w * (h - 1);
        int across = (side & 1) == 0 ? 1 : w;
        int step = side == 0 ? w : side == 1 ? -1 : side == 2 ? -w : 1;
        int[] occupied = new int[length];
        boolean[] touches = new boolean[length];
        int last = -1, hits = 0, color = 0;
        for (int d = 0; d < max + gap; d++) {
            int base = origin + step * d + (begin + omit) * across;
            int row = 0;
            for (int u = 0; u < length; u++) {
                int c = rgb[base + u * across];
                int value = PaperTone.gray(c), saturation = chroma(c);
                if (value > 180 && (saturation < 32 || value > 235)) continue;
                row++;
                hits++;
                if (saturation >= 32) color++;
                if (d <= 1) touches[u] = true;
                occupied[u] = d + 1;
            }
            if (row > Math.max(1, length / 300)) last = d;
            if (d - last >= gap) break;
        }
        // No erasure without a gutter, even for a high model score.
        if (last < 0 || last >= max || hits < 1) return null;
        int first = length, end = 0;
        int active = 0, contact = 0, run = 0, longest = 0;
        for (int u = 0; u < length; u++) {
            if (occupied[u] > 0) {
                first = Math.min(first, u);
                end = u;
                active++;
                if (touches[u]) contact++;
                longest = Math.max(longest, ++run);
            } else run = 0;
        }
        if (active < length / 10 || contact < length / 32) return null;
        double width = last + 1.0;
        double band = end - first + 1.0, spread = active / (double) length;
        int middle = 0, rim = 0;
        for (int u = first; u <= end; u++) {
            if (Math.abs((u-first+.5)/band - .5) < .25) middle += occupied[u];
            else rim += occupied[u];
        }
        double curve = (middle-rim)/(band*width);
        // Longest run, chromatic fraction, occupancy, continuity, spread of coloured
        // material, relative width, and curvature of the inner edge.
        return new Strip(last + 1, new double[]{
                longest / (double) length, color / (double) hits, Math.min(1, hits / (width * active)),
                active / band, spread * color / hits, Math.min(1, width * 55 / depth), curve
        });
    }

    private static int accepted(Strip strip, int extent, boolean partial) {
        if (strip == null || !strip.predicted()) return 0;
        double[] x = strip.features;
        if (x[1] < .62 && (strip.depth > extent * .011 || x[0] > .90)) return 0;
        // A small coloured note or stamp can occupy much of a short window. Require
        // coloured material along at least half of that window before treating it as a rim.
        if (partial && (x[1] < .72 || x[4] < .50)) return 0;
        if (x[1] > .60 && x[4] < .26 && strip.depth > 2) return 0;
        return strip.depth + 1;
    }

    // A printed heading may touch one end of the page while desk colour intrudes at the other.
    // Only split the edge when a clean cross-section separates its halves.
    static void insets(int[] pixels, int w, int h, int side, float[] out) {
        int span = (side & 1) == 0 ? w : h, extent = (side & 1) == 0 ? h : w;
        int full = accepted(measure(pixels, w, h, side), extent, false);
        int a = full, b = full, mid = span/2;
        if (full == 0 && mid >= 110) {
            a = accepted(measure(pixels,w,h,side,0,mid), extent, true);
            b = accepted(measure(pixels,w,h,side,mid,span-mid), extent, true);
            int reach = Math.max(a,b);
            if (reach == 0) return;
            for (int u=mid-4; u<=mid+4; u++) for (int d=0; d<=reach+2; d++) {
                int idx = side==0 ? d*w+u : side==1 ? u*w+(w-1-d)
                        : side==2 ? (h-1-d)*w+u : u*w+d;
                int c = pixels[idx];
                if (PaperTone.gray(c)<194 || chroma(c)>35) return;
            }
        }
        out[side*2] = a/(float)extent;
        out[side*2+1] = b/(float)extent;
    }
}
