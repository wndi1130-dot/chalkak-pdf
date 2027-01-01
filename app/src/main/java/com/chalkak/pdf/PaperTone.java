package com.chalkak.pdf;

import java.util.Arrays;

/** Estimates the paper white point per tile. The filter never synthesizes strokes. */
final class PaperTone {
    private final int step, cols, rows;
    private final int[] white, rWhite, gWhite, bWhite;
    /** Tiles that really collected neutral paper samples, so their white point is trustworthy. */
    private final boolean[] hasPaper;
    /** Fixed point reciprocals, prepared once: the pixel loop divides by nothing. */
    private final int[] invWhite, invR, invG, invB;
    private final boolean transparentMargins;
    private boolean prepared, mostlyPaper;
    private final int[] leftCol, rightCol, fractions;
    private int[] hWhite, hRed, hGreen, hBlue;
    private static final int[] PAPER_CURVE = response(false), CLEAN_CURVE = response(true);

    // A monotone shoulder suppresses sensor noise on white paper. Keep pale pencil marks distinct.
    private static int[] response(boolean clean) {
        int[] x = {0, 48, 124, 184, 218, 232, 241, 249, 255};
        int[] y = clean ? new int[]{0, 33, 101, 170, 214, 234, 246, 255, 255}
                : new int[]{0, 43, 115, 178, 216, 233, 244, 253, 255};
        int[] curve = new int[256];
        for (int k = 1; k < x.length; k++) {
            int span = x[k] - x[k-1];
            for (int i = x[k-1]; i <= x[k]; i++)
                curve[i] = y[k-1] + ((i-x[k-1])*(y[k]-y[k-1]) + span/2) / span;
        }
        return curve;
    }

    PaperTone(int width, int height) {
        this(width,height,false);
    }

    PaperTone(int width, int height, boolean transparentMargins) {
        this.transparentMargins = transparentMargins;
        step = Math.max(24, Math.min(width, height) / 26);
        cols = (width + step - 1) / step;
        rows = (height + step - 1) / step;
        leftCol = new int[width];
        rightCol = new int[width];
        fractions = new int[width];
        for (int x = 0; x < width; x++) {
            int fx = Math.max(0, x*256/step - 128);
            leftCol[x] = Math.min(cols - 1, fx >> 8);
            rightCol[x] = Math.min(cols - 1, leftCol[x] + 1);
            fractions[x] = fx & 255;
        }
        int tiles = cols * rows;
        white = new int[tiles];
        rWhite = new int[tiles];
        gWhite = new int[tiles];
        bWhite = new int[tiles];
        hasPaper = new boolean[tiles];
        invWhite = new int[tiles];
        invR = new int[tiles];
        invG = new int[tiles];
        invB = new int[tiles];
    }

    static int gray(int rgb) {
        return (77 * ((rgb >> 16) & 255) + 150 * ((rgb >> 8) & 255) + 29 * (rgb & 255)) >> 8;
    }

    void sampleStrip(int[] pixels, int width, int length, int top) {
        int[] histogram = new int[256];
        for (int tx = 0; tx < cols; tx++) {
            Arrays.fill(histogram, 0);
            int end = Math.min(width, (tx + 1) * step);
            int samples = 0;
            for (int y = 0; y < length; y += 2)
                for (int x = tx * step; x < end; x += 2) {
                    int color = pixels[y * width + x];
                    if (transparentMargins && (color >>> 24) != 255) continue;
                    histogram[gray(color)]++;
                    samples++;
                }
            int remaining = samples * 14 / 100;
            int level = 255;
            while (level > 0 && (remaining -= histogram[level]) >= 0) level--;
            int tile = top / step * cols + tx;
            if (samples == 0) {
                white[tile] = 255;
                rWhite[tile] = gWhite[tile] = bWhite[tile] = 256;
                hasPaper[tile] = false;
                continue;
            }
            white[tile] = Math.max(94, level);
            int red = 0, green = 0, blue = 0, total = 0, bright = 0, neutral = 0;
            for (int y = 0; y < length; y += 2) {
                for (int x = tx * step; x < end; x += 2) {
                    int p = pixels[y*width+x], light = gray(p);
                    if (transparentMargins && (p >>> 24) != 255) continue;
                    if (light < level - 6) continue;
                    bright++;
                    int rr = (p >> 16) & 255, gg = (p >> 8) & 255, bb = p & 255;
                    // Deeply saturated ink is not a sample of the paper.
                    if (Math.min(rr, Math.min(gg, bb)) * 3 < Math.max(rr, Math.max(gg, bb))) continue;
                    neutral++;
                    if (light < 70) continue;
                    red += rr;
                    green += gg;
                    blue += bb;
                    total += light;
                }
            }
            // A tile is paper only when at least half of its bright pixels are neutral; a few white
            // text pixels on a coloured banner must not mark the whole tile as paper.
            hasPaper[tile] = bright > 0 && neutral * 2 >= bright;
            rWhite[tile] = channelRatio(red, total);
            gWhite[tile] = channelRatio(green, total);
            bWhite[tile] = channelRatio(blue, total);
        }
    }

    private static int channelRatio(long sum, long level) {
        if (level == 0) return 256;
        return (int) Math.max(105, Math.min(390, (sum * 256 + level / 2) / level));
    }

    private static int median(int[] values, int count) {
        if (count <= 0) return 256;
        int[] sorted = Arrays.copyOf(values, count);
        Arrays.sort(sorted);
        return sorted[count / 2];
    }

    private static int percentile(int[] values, int count, int percent) {
        if (count <= 0) return 256;
        int[] sorted = Arrays.copyOf(values, count);
        Arrays.sort(sorted);
        return sorted[Math.min(count - 1, count * percent / 100)];
    }

    /** {@code round(scale * 32768 / value)}, the reciprocal every per pixel divide is replaced by. */
    private static int reciprocal(int scale, int value) {
        int level = Math.max(1, value);
        return (scale * 32768 + level / 2) / level;
    }

    /**
     * Gives tiles that saw no paper (dark headers, photos, logos) the white point of the paper
     * around them, so they are neither lifted to grey nor tinted, and precomputes the fixed point
     * reciprocals {@link #applyStrip} multiplies with.
     */
    private void prepare() {
        prepared = true;
        int tiles = cols * rows;

        // (a) Page wide paper reference, from tiles that really sampled paper.
        int[] paperWhite = new int[tiles], paperR = new int[tiles];
        int[] paperG = new int[tiles], paperB = new int[tiles];
        int paperCount = 0;
        for (int t = 0; t < tiles; t++) {
            if (!hasPaper[t]) continue;
            paperWhite[paperCount] = white[t];
            paperR[paperCount] = rWhite[t];
            paperG[paperCount] = gWhite[t];
            paperB[paperCount] = bWhite[t];
            paperCount++;
        }
        int medianWhite = paperCount == 0 ? 255 : median(paperWhite, paperCount);
        int medianR = median(paperR, paperCount);
        int medianG = median(paperG, paperCount);
        int medianB = median(paperB, paperCount);
        // A filled tile never claims brighter paper than the page's own paper reference.
        int reference = paperCount == 0 ? 255 : Math.max(medianWhite, percentile(paperWhite, paperCount, 75));

        mostlyPaper = paperCount * 2 >= tiles && reference >= 140;

        // Only replace non-paper tiles when the page itself has bright paper. Uniformly dim pages
        // keep their measured tile white points instead of collapsing toward black.
        if (paperCount > 0 && reference >= 140) {
            // (b) Tiles without neutral paper samples (saturated dark banners, stamps, pitch-black
            //     photos) plus isolated dark tiles with no similarly dark paper neighbour. A sharp
            //     shadow shares its luminance with adjacent shadow tiles, so it keeps its own white point.
            boolean[] fill = new boolean[tiles];
            for (int t = 0; t < tiles; t++) {
                if (!hasPaper[t]) { fill[t] = true; continue; }
                int cx = t % cols, cy = t / cols, neighbourMax = 0;
                boolean similar = false;
                for (int ny = Math.max(0, cy - 1); ny <= Math.min(rows - 1, cy + 1); ny++)
                    for (int nx = Math.max(0, cx - 1); nx <= Math.min(cols - 1, cx + 1); nx++) {
                        int n = ny * cols + nx;
                        if (n == t || !hasPaper[n]) continue;
                        neighbourMax = Math.max(neighbourMax, white[n]);
                        if (white[n] <= white[t] * 125 / 100) similar = true;
                    }
                fill[t] = !similar && white[t] < 135 && neighbourMax >= 165
                        && white[t] * 100L < neighbourMax * 68L;
            }

            // (c) Up to four propagation passes average resolved neighbours into those tiles; anything
            //     still empty falls back to the page median.
            boolean[] resolved = new boolean[tiles], pending = new boolean[tiles];
            int[] nextWhite = new int[tiles], nextR = new int[tiles];
            int[] nextG = new int[tiles], nextB = new int[tiles];
            for (int t = 0; t < tiles; t++) resolved[t] = !fill[t];
            for (int pass = 0; pass < 4; pass++) {
                boolean any = false;
                for (int t = 0; t < tiles; t++) {
                    if (resolved[t]) continue;
                    int cx = t % cols, cy = t / cols;
                    int sumWhite = 0, sumR = 0, sumG = 0, sumB = 0, count = 0;
                    for (int ny = Math.max(0, cy - 1); ny <= Math.min(rows - 1, cy + 1); ny++)
                        for (int nx = Math.max(0, cx - 1); nx <= Math.min(cols - 1, cx + 1); nx++) {
                            int n = ny * cols + nx;
                            if (n == t || !resolved[n]) continue;
                            sumWhite += white[n];
                            sumR += rWhite[n];
                            sumG += gWhite[n];
                            sumB += bWhite[n];
                            count++;
                        }
                    if (count == 0) continue;
                    nextWhite[t] = Math.min(reference, sumWhite / count);
                    nextR[t] = sumR / count;
                    nextG[t] = sumG / count;
                    nextB[t] = sumB / count;
                    pending[t] = true;
                    any = true;
                }
                for (int t = 0; t < tiles; t++) {
                    if (!pending[t]) continue;
                    white[t] = nextWhite[t];
                    rWhite[t] = nextR[t];
                    gWhite[t] = nextG[t];
                    bWhite[t] = nextB[t];
                    pending[t] = false;
                    resolved[t] = true;
                }
                if (!any) break;
            }
            for (int t = 0; t < tiles; t++) {
                if (resolved[t]) continue;
                white[t] = medianWhite;
                rWhite[t] = medianR;
                gWhite[t] = medianG;
                bWhite[t] = medianB;
            }
        }

        // (d) Fixed point reciprocals for every tile.
        for (int t = 0; t < tiles; t++) {
            invWhite[t] = reciprocal(281, white[t]);
            invR[t] = reciprocal(256, rWhite[t]);
            invG[t] = reciprocal(256, gWhite[t]);
            invB[t] = reciprocal(256, bWhite[t]);
        }
    }

    int stripHeight() { return step; }

    private static int clamp(int n) { return Math.min(255, Math.max(0, n)); }

    private int tileRow(int y) {
        return Math.min(rows - 1, Math.max(0, y * 256 / step - 128) >> 8);
    }

    /**
     * Moves a pixel to the target light while keeping its colour: neutral paper or grey ink lands
     * exactly on the target, saturated stamps, highlighters and pen ink scale in proportion without
     * a chroma discontinuity or shadow washout.
     */
    private static int scale(int red, int green, int blue, int light, int target) {
        if (red == green && green == blue) return 0xff000000 | (target * 0x10101);
        int factor = (target << 10) / light;
        return 0xff000000 | (clamp((red * factor + 512) >> 10) << 16)
                | (clamp((green * factor + 512) >> 10) << 8) | clamp((blue * factor + 512) >> 10);
    }

    void applyStrip(int[] pixels, int width, int length, int top, Page.Tone tone) {
        if (tone == Page.Tone.COLOR) return;
        if (!prepared) prepare();
        if (length <= 0 || width <= 0) return;
        int[] curve = tone == Page.Tone.CLEAN ? CLEAN_CURVE : PAPER_CURVE;
        // A strip covers at most three tile rows, so every horizontal blend is computed just once.
        int firstRow = tileRow(top), lastRow = tileRow(top + length - 1);
        int rowCount = Math.min(rows - 1, lastRow + 1) - firstRow + 1;
        int capacity = rowCount * width;
        if (hWhite == null || hWhite.length < capacity) {
            hWhite = new int[capacity];
            hRed = new int[capacity];
            hGreen = new int[capacity];
            hBlue = new int[capacity];
        }
        for (int r = 0; r < rowCount; r++) {
            int base = (firstRow + r) * cols, out = r * width;
            for (int x = 0; x < width; x++) {
                int l = leftCol[x], rr = rightCol[x], dx = fractions[x], keep = 256 - dx;
                hWhite[out + x] = (invWhite[base + l] * keep + invWhite[base + rr] * dx + 128) >> 8;
                hRed[out + x] = (invR[base + l] * keep + invR[base + rr] * dx + 128) >> 8;
                hGreen[out + x] = (invG[base + l] * keep + invG[base + rr] * dx + 128) >> 8;
                hBlue[out + x] = (invB[base + l] * keep + invB[base + rr] * dx + 128) >> 8;
            }
        }
        for (int y = 0; y < length; y++) {
            int fy = Math.max(0, (top + y) * 256 / step - 128);
            int topRow = Math.min(rows - 1, fy >> 8), bottomRow = Math.min(rows - 1, topRow + 1);
            int dy = fy & 255, rowKeep = 256 - dy;
            int low = (topRow - firstRow) * width, high = (bottomRow - firstRow) * width;
            for (int x = 0; x < width; x++) {
                int levelInv = (hWhite[low + x] * rowKeep + hWhite[high + x] * dy + 128) >> 8;
                int i = y * width + x, color = pixels[i];
                if (transparentMargins && (color >>> 24) == 0) {
                    pixels[i] = 0xffffffff;
                    continue;
                }
                int red = clamp((((color >> 16) & 255)
                        * ((hRed[low + x] * rowKeep + hRed[high + x] * dy + 128) >> 8) + 16384) >> 15);
                int green = clamp((((color >> 8) & 255)
                        * ((hGreen[low + x] * rowKeep + hGreen[high + x] * dy + 128) >> 8) + 16384) >> 15);
                int blue = clamp(((color & 255)
                        * ((hBlue[low + x] * rowKeep + hBlue[high + x] * dy + 128) >> 8) + 16384) >> 15);
                int light = gray((red << 16) | (green << 8) | blue);
                int target = clamp(((light * levelInv + 16384) >> 15) - 27);
                if (tone == Page.Tone.MONO) {
                    int v = clamp((target - 158) * 3 / 2 + 158);
                    pixels[i] = 0xff000000 | (v * 0x10101);
                    continue;
                }
                int spread = Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue));
                if (mostlyPaper && spread < 32) {
                    int neutral = Math.min(20, 32 - spread);
                    target += (curve[target] - target) * neutral / 20;
                    if (tone == Page.Tone.CLEAN && target >= 253 && spread <= 9) {
                        pixels[i] = 0xffffffff;
                        continue;
                    }
                }
                int adjusted = light <= 0 || target == light ? 0xff000000 | (red << 16) | (green << 8) | blue
                        : scale(red, green, blue, light, target);
                int alpha = color >>> 24;
                if (transparentMargins && alpha < 255) {
                    int value = 0xff000000;
                    for (int shift = 0; shift < 24; shift += 8) {
                        int channel = (adjusted >> shift) & 255;
                        value |= (255 - ((255-channel)*alpha + 127)/255) << shift;
                    }
                    adjusted = value;
                }
                pixels[i] = adjusted;
            }
        }
    }

    static boolean blurry(int[] rgb, int w, int h, Quad q) {
        double[] edgeDx = new double[4], edgeDy = new double[4], minCross = new double[4];
        for (int k = 0; k < 4; k++) {
            int next = (k + 1) & 3;
            edgeDx[k] = q.x(next) - q.x(k);
            edgeDy[k] = q.y(next) - q.y(k);
            // The margin scales with edge length so narrow receipts still get inner samples.
            minCross[k] = 0.012 * Math.hypot(edgeDx[k], edgeDy[k]);
        }
        double energy = 0;
        int samples = 0;
        for (int y = 2; y < h - 2; y += 2) {
            double ny = (double) y / h;
            for (int x = 2; x < w - 2; x += 2) {
                double nx = (double) x / w;
                boolean inside = true;
                for (int k = 0; k < 4; k++) {
                    double cross = edgeDx[k] * (ny - q.y(k)) - edgeDy[k] * (nx - q.x(k));
                    if (cross < minCross[k]) { inside = false; break; }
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
