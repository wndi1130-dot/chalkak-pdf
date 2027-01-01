package com.chalkak.pdf;

import java.util.Arrays;

/** Generates page outlines at several exposure levels, then fits each of the four edges separately. */
final class Detector {
    interface ExampleSink { void accept(Quad quad, double[] features); }

    private final int w, h;
    private final byte[] gray;
    private final byte[] mask;
    private final int[] queue, left, right, hull;
    private final int[] histogram = new int[256];
    private Quad best;
    private double bestRank;
    private boolean examiningLayer;
    private final ExampleSink examples;
    private java.util.List<Quad> maskShapes;

    static boolean supported(int width, int height, int[] pixels) {
        return width >= 24 && height >= 24 && width <= 1024 && height <= 1024
                && pixels != null && pixels.length == width * height;
    }

    Detector(int width, int height, int[] rgb, ExampleSink examples) {
        if (!supported(width, height, rgb)) throw new IllegalArgumentException("Detector image dimensions");
        w = width;
        h = height;
        this.examples = examples;
        int n = w * h;
        gray = new byte[n];
        mask = new byte[n];
        queue = new int[n];
        left = new int[h];
        right = new int[h];
        hull = new int[h * 4 + 4];
        for (int i = 0; i < n; i++) {
            int pixel = rgb[i];
            int luma = (77 * ((pixel >> 16) & 255) + 150 * ((pixel >> 8) & 255)
                    + 29 * (pixel & 255)) >> 8;
            queue[i] = luma;
        }
        for (int y = 1; y < h - 1; y++) {
            for (int i = y * w + 1; i < (y + 1) * w - 1; i++) {
                int v = (4 * queue[i] + 2 * (queue[i - 1] + queue[i + 1] + queue[i - w] + queue[i + w])
                        + queue[i - w - 1] + queue[i - w + 1] + queue[i + w - 1] + queue[i + w + 1]) >> 4;
                gray[i] = (byte) v;
                histogram[v]++;
            }
        }
    }

    static Quad find(int w, int h, int[] colors) { return find(w, h, colors, null); }

    static Quad find(int w, int h, int[] colors, ExampleSink sink) {
        return new Detector(w, h, colors, sink).detect();
    }

    static Quad combine(int w, int h, int[] rgb, PaperCorners learned) {
        Detector detector = new Detector(w, h, rgb, null);
        Quad edges = detector.detect();
        if (learned == null) return edges;
        boolean lowContrast = detector.percentile(0.96) - detector.percentile(0.04) < 7;
        if (!plausible(learned.quad, w, h)) return edges;
        Quad snapped = detector.refine(learned.quad);
        Quad model = learned.quad.distance(snapped) < 0.014 ? snapped : learned.quad;
        if (edges != null && edges.distance(model) < 0.045) return edges;
        double support = detector.boundarySupport(model);
        if (support < 0.58 || lowContrast) {
            double chroma = detector.colorSupport(model, rgb);
            if (lowContrast && chroma < 0.50) return edges;
            support = Math.max(support, chroma);
        }
        if (support < 0.22 || (learned.minimum < 0.47 && support < 0.58)) return edges;
        if (edges == null) return model;
        // Prefer a supported outer sheet to a photograph or table printed inside it.
        if (encloses(edges, model)) return edges;
        if (encloses(model, edges) && learned.mean > 0.70) return model;
        return learned.minimum >= 0.65 && support >= 0.49
                && Quad.area(model.coordinates()) > Quad.area(edges.coordinates()) * 0.90 ? model : edges;
    }

    static Quad verifyPreview(int w, int h, int[] rgb, Quad still, Quad preview) {
        if (Math.abs(w / (double) h - 0.75) > 0.02) return still;
        return verifySameFrame(w,h,rgb,still,preview);
    }

    static Quad verifySameFrame(int w, int h, int[] rgb, Quad still, Quad preview) {
        if (!supported(w, h, rgb) || preview == null || !plausible(preview, w, h)) return still;
        if (still != null && !encloses(preview, still)) return still;
        Detector frame = new Detector(w, h, rgb, null);
        Quad adjusted = frame.refine(preview);
        if (preview.distance(adjusted) > .028) return still;
        double supported = Math.max(frame.boundarySupport(adjusted), frame.colorSupport(adjusted, rgb));
        return supported >= 0.58 ? adjusted : still;
    }

    // A restored TextureView may use a different rotation from the camera sensor.
    // Use a hint only when one orientation has independent evidence in this exact image.
    static Quad recoveryGuide(int w, int h, int[] rgb, Quad visible) {
        if (visible == null || !supported(w,h,rgb)) return null;
        Quad answer = null;
        for (int turn = 0; turn < 4; turn++) {
            Quad q = verifySameFrame(w,h,rgb,null,visible.rotated(turn));
            if (q == null) continue;
            if (answer != null && answer.distance(q) > .02) return null;
            if (answer == null) answer = q;
        }
        return answer;
    }

    static boolean plausible(Quad q, int w, int h) {
        float[] p = q.pixels(w, h);
        double[] lengths = new double[4];
        for (int i = 0; i < 4; i++) {
            int k = (i * 2 + 2) % 8;
            lengths[i] = Math.hypot(p[k] - p[i * 2], p[k + 1] - p[i * 2 + 1]);
        }
        for (int i = 0; i < 2; i++) {
            if (Math.min(lengths[i], lengths[i+2]) < 0.46 * Math.max(lengths[i], lengths[i+2])) return false;
        }
        return true;
    }

    static boolean encloses(Quad outer, Quad inner) {
        if (Quad.area(outer.coordinates()) < 1.08 * Quad.area(inner.coordinates())) return false;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            double dx = outer.x(j) - outer.x(i), dy = outer.y(j) - outer.y(i);
            for (int k = 0; k < 4; k++) {
                double cross = dx * (inner.y(k) - outer.y(i)) - dy * (inner.x(k) - outer.x(i));
                if (cross < -0.048 * Math.hypot(dx, dy)) return false;
            }
        }
        return true;
    }

    private double colorSupport(Quad q, int[] colors) {
        float[] p = q.pixels(w, h);
        double samples = 0, radius = Math.max(3, Math.min(w, h) * 0.015);
        for (int i = 0; i < 8; i += 2) {
            int j = (i + 2) % 8;
            double dx = p[j] - p[i], dy = p[j+1] - p[i+1];
            double nx = -dy * radius / Math.hypot(dx, dy), ny = dx * radius / Math.hypot(dx, dy);
            int red = 0, green = 0, blue = 0;
            for (int k = 0; k < 28; k++) {
                double t = 0.08 + k * 0.84 / 27;
                double x = p[i] + t*dx, y = p[i+1] + t*dy;
                int x0 = (int) (x-nx), x1 = (int) (x+nx), y0 = (int) (y-ny), y1 = (int) (y+ny);
                if (x0 < 0 || x1 < 0 || x0 >= w || x1 >= w || y0 < 0 || y1 < 0 || y0 >= h || y1 >= h)
                    continue;
                int a = colors[y1*w+x1], b = colors[y0*w+x0];
                red += signedStep(((a >> 16) & 255) - ((b >> 16) & 255));
                green += signedStep(((a >> 8) & 255) - ((b >> 8) & 255));
                blue += signedStep((a & 255) - (b & 255));
            }
            samples += Math.max(Math.abs(red), Math.max(Math.abs(green), Math.abs(blue)));
        }
        return samples / 112.0;
    }

    private static int signedStep(int difference) {
        return difference > 5 ? 1 : difference < -5 ? -1 : 0;
    }

    private double boundarySupport(Quad q) {
        float[] p = q.pixels(w, h);
        double reach = Math.max(3, Math.min(w, h) * 0.017);
        double support = 0;
        for (int i = 0; i < 8; i += 2) {
            int j = (i + 2) % 8;
            double dx = p[j] - p[i], dy = p[j + 1] - p[i + 1];
            double nx = -dy * reach / Math.hypot(dx, dy), ny = dx * reach / Math.hypot(dx, dy);
            int positive = 0, negative = 0;
            for (int k = 0; k < 32; k++) {
                double t = 0.06 + 0.88 * (k + 0.5) / 32;
                double x = p[i] + dx * t, y = p[i + 1] + dy * t;
                double diff = sample(x + nx, y + ny) - sample(x - nx, y - ny);
                if (diff > 6) positive++;
                if (diff < -6) negative++;
            }
            support += Math.max(positive, negative) / 128.0;
        }
        return support;
    }

    private int percentile(double fraction) {
        int need = (int) ((w - 2) * (h - 2) * fraction);
        for (int i = 0; i < 256; i++) if ((need -= histogram[i]) <= 0) return i;
        return 255;
    }

    // A second white sheet can join the main component at every global exposure. On an
    // ambiguous stack, check the brightest paper plane without replacing the original result.
    Quad brightLayer() {
        int high = percentile(.96);
        if (high < 165) return null;
        int threshold = high - Math.max(7,(high - percentile(.04))/12);
        Quad prior = best;
        double priorRank = bestRank;
        try {
            best = null;
            bestRank = 0;
            examiningLayer = true;
            for (int i=0;i<gray.length;i++) mask[i] = (byte)((gray[i]&255) > threshold ? 1 : 0);
            components();
            if (best == null) {
                // A dark header or side stripe may have split the brightest region. Include
                // the adjacent pale shade, retaining the same perimeter and overlap tests.
                int upper = percentile(.90);
                int lower = upper - Math.max(6,(upper - percentile(.04))/8);
                if (lower >= 130 && lower < threshold-3) {
                    for (int i=0;i<gray.length;i++) mask[i] = (byte)((gray[i]&255) > lower ? 1 : 0);
                    components();
                }
            }
            return best;
        } finally {
            examiningLayer = false;
            best = prior;
            bestRank = priorRank;
        }
    }

    Quad detect() {
        int lo = percentile(0.04), hi = percentile(0.90);
        if (hi - lo < 9) return null;
        int count = (w - 2) * (h - 2);
        double total = 0, sum = 0, maxVariance = 0;
        int n = 0, otsu = 0;
        for (int i = 0; i < 256; i++) total += (double) histogram[i] * i;
        for (int i = 0; i < 255; i++) {
            sum += (double) histogram[i] * i;
            n += histogram[i];
            if (n == 0 || n >= count) continue;
            double diff = sum / n - (total - sum) / (count - n);
            double variance = diff * diff * n * (count - n);
            if (variance > maxVariance) { maxVariance = variance; otsu = i; }
        }
        int delta = hi - lo;
        int[] thresholds = { otsu, lo + delta * 2 / 3, hi - Math.max(6, delta / 8),
                lo + delta / 3, (percentile(0.40) + hi) / 2 };
        for (int t = 0; t < thresholds.length; t++) {
            int cutoff = thresholds[t];
            boolean skip = false;
            for (int k = 0; k < t; k++) if (Math.abs(thresholds[k] - cutoff) < 4) skip = true;
            if (skip || cutoff >= hi) continue;
            for (int i = 0; i < gray.length; i++) mask[i] = (byte) ((gray[i] & 255) > cutoff ? 1 : 0);
            components();
        }
        // Closed gradients keep the same piece of paper connected across a gradual shadow.
        Arrays.fill(mask, (byte) 0);
        int limit = Math.max(12, Math.min(30, delta / 5));
        for (int y = 3; y < h - 3; y++) {
            for (int i = y * w + 3; i < (y + 1) * w - 3; i++) {
                int gx = (gray[i - 2] & 255) - (gray[i + 2] & 255);
                int gy = (gray[i - 2 * w] & 255) - (gray[i + 2 * w] & 255);
                if (Math.abs(gx) + Math.abs(gy) >= limit) {
                    mask[i] = mask[i - 1] = mask[i + 1] = mask[i - w] = mask[i + w] = 1;
                }
            }
        }
        components();
        return best;
    }

    static java.util.List<Quad> maskCandidates(byte[] alpha, int size) {
        if (size < 24 || size > 512 || alpha.length != size*size) throw new IllegalArgumentException("Mask size");
        int[] rgb = new int[alpha.length];
        for (int i=0;i<alpha.length;i++) rgb[i]=(alpha[i]&255)*0x10101;
        Detector d = new Detector(size,size,rgb,null);
        d.maskShapes = new java.util.ArrayList<>();
        for (int cutoff : new int[]{122, 62, 192}) {
            for (int i=0;i<alpha.length;i++) d.mask[i] = (byte) ((d.gray[i]&255) > cutoff ? 1 : 0);
            d.components();
        }
        return d.maskShapes;
    }

    private void components() {
        for (int seed = w + 1; seed < mask.length - w; seed++) {
            if (mask[seed] == 0) continue;
            int end = 1;
            queue[0] = seed;
            mask[seed] = 0;
            for (int j = 0; j < end; j++) {
                int index = queue[j];
                if (mask[index - 1] != 0) { queue[end++] = index - 1; mask[index - 1] = 0; }
                if (mask[index + 1] != 0) { queue[end++] = index + 1; mask[index + 1] = 0; }
                if (mask[index - w] != 0) { queue[end++] = index - w; mask[index - w] = 0; }
                if (mask[index + w] != 0) { queue[end++] = index + w; mask[index + w] = 0; }
            }
            if (end < Math.max(32, mask.length / 220)) continue;
            int first = seed / w, last = first;
            Arrays.fill(left, w);
            Arrays.fill(right, -1);
            for (int i = 0; i < end; i++) {
                int y = queue[i] / w, x = queue[i] % w;
                left[y] = Math.min(left[y], x);
                right[y] = Math.max(right[y], x);
                last = Math.max(last, y);
            }
            if (last - first < h * 0.17) continue;
            int count = 0;
            for (int y = first; y <= last; y++) count = append(count, 0, y * w + right[y]);
            int split = count - 1;
            for (int y = last; y >= first; y--) count = append(count, split, y * w + left[y]);
            if (count > 1 && hull[count - 1] == hull[0]) count--;
            if (count < 4) continue;
            while (count > 4) {
                int v = -1, least = Integer.MAX_VALUE;
                for (int i = 0; i < count; i++) {
                    int cost = Math.abs(cross(hull[(i + count - 1) % count], hull[i], hull[(i + 1) % count]));
                    if (cost < least) { v = i; least = cost; }
                }
                System.arraycopy(hull, v + 1, hull, v, count - v - 1);
                count--;
            }
            int start = 0;
            for (int i = 1; i < 4; i++)
                if (hull[i] % w + hull[i] / w < hull[start] % w + hull[start] / w) start = i;
            float[] points = new float[8];
            for (int i = 0; i < 4; i++) {
                int z = hull[(start + i) % 4];
                points[2 * i] = (z % w + 0.5f) / w;
                points[2 * i + 1] = (z / w + 0.5f) / h;
            }
            if (!Quad.valid(points)) continue;
            if (maskShapes != null) {
                if (Quad.area(points) < .035 || maskShapes.size() >= 16) continue;
                Quad candidate = refine(new Quad(points));
                boolean duplicate = false;
                for (Quad prior : maskShapes) if (candidate.distance(prior)<.003) duplicate=true;
                if (!duplicate) maskShapes.add(candidate);
            } else if (Quad.area(points) >= 0.085) {
                consider(new Quad(points));
            }
        }
    }

    private int append(int count, int base, int point) {
        if (count > 0 && hull[count - 1] == point) return count;
        while (count >= base + 2 && cross(hull[count - 2], hull[count - 1], point) <= 0) count--;
        hull[count++] = point;
        return count;
    }

    private int cross(int a, int b, int c) {
        return (b % w - a % w) * (c / w - a / w) - (c % w - a % w) * (b / w - a / w);
    }

    private int sample(double x, double y) {
        int col = Math.max(1, Math.min(w - 2, (int) x));
        int row = Math.max(1, Math.min(h - 2, (int) y));
        return gray[row * w + col] & 255;
    }

    // Offset a line along its normal. Choose the most consistent nearby intensity step.
    private double[] fit(float[] p, int side) {
        int i = side * 2, j = (i + 2) % 8;
        double dx = p[j] - p[i], dy = p[j + 1] - p[i + 1], length = Math.hypot(dx, dy);
        double nx = -dy / length, ny = dx / length;
        int radius = Math.max(5, (int) (Math.min(w, h) * 0.025));
        final int size = 36;
        double[] offset = new double[size], weight = new double[size];
        for (int k = 0; k < size; k++) {
            double t = 0.06 + 0.88 * (k + 0.5) / size;
            double x = p[i] + dx * t, y = p[i + 1] + dy * t;
            for (int d = -radius; d <= radius; d++) {
                double ax = x + nx * d, ay = y + ny * d;
                if (ax < 2 || ax > w - 2 || ay < 2 || ay > h - 2) continue;
                int diff = sample(ax + nx * 1.55, ay + ny * 1.55) - sample(ax - nx * 1.55, ay - ny * 1.55);
                double strength = Math.abs(diff) / (1 + 0.06 * Math.abs(d));
                if (strength > Math.max(7, weight[k])) {
                    weight[k] = strength;
                    offset[k] = d;
                }
            }
        }
        double intercept = 0, slope = 0;
        for (int round = 0; round < 3; round++) {
            double sum = 0, st = 0, stt = 0, so = 0, sto = 0;
            for (int k = 0; k < size; k++) {
                double t = 0.88 * ((k + 0.5) / size - 0.5);
                double residual = offset[k] - intercept - slope * t;
                double wt = Math.min(weight[k], 50) / (1 + residual * residual / (round == 0 ? 40 : 3));
                sum += wt;
                st += wt * t;
                stt += wt * t * t;
                so += wt * offset[k];
                sto += wt * t * offset[k];
            }
            double det = sum * stt - st * st;
            if (det < 1 || sum < 30) break;
            double b = (sum * sto - st * so) / det;
            double a = (so - st * b) / sum;
            if (Math.abs(a) + Math.abs(b) / 2 > radius * 1.5) break;
            intercept = a;
            slope = b;
        }
        double ux = p[i] + nx * (intercept - slope * 0.5);
        double uy = p[i + 1] + ny * (intercept - slope * 0.5);
        return new double[]{ux, uy, dx + nx * slope, dy + ny * slope};
    }

    Quad refine(Quad candidate) {
        double[][] lines = new double[4][];
        float[] p = candidate.pixels(w, h);
        for (int i = 0; i < 4; i++) lines[i] = fit(p, i);
        for (int i = 0; i < 4; i++) {
            double[] a = lines[(i + 3) % 4], b = lines[i];
            double den = b[2] * a[3] - b[3] * a[2];
            if (Math.abs(den) < 0.01) return candidate;
            double t = ((a[0] - b[0]) * a[3] - (a[1] - b[1]) * a[2]) / den;
            p[i * 2] = (float) Math.max(0, Math.min(1, (b[0] + t * b[2]) / w));
            p[i * 2 + 1] = (float) Math.max(0, Math.min(1, (b[1] + t * b[3]) / h));
        }
        if (!Quad.valid(p)) return candidate;
        Quad result = new Quad(p);
        return result.distance(candidate) < 0.065 ? result : candidate;
    }

    private void consider(Quad input) {
        Quad q = refine(input);
        float[] p = q.pixels(w, h);
        double area = Quad.area(q.coordinates());
        double weakest = 1, average = 0, brightness = 0, consistency = 0, squared = 0;
        double reach = Math.max(2.8, Math.min(w, h) * 0.012);
        double minAngle = 1;
        int frameEdges = 0;
        for (int i = 0; i < 8; i += 2) {
            int j = (i + 2) % 8, k = (i + 4) % 8;
            double dx = p[j] - p[i], dy = p[j + 1] - p[i + 1];
            double ex = p[k] - p[j], ey = p[k + 1] - p[j + 1];
            double length = Math.hypot(dx, dy);
            minAngle = Math.min(minAngle, (dx * ey - dy * ex) / (length * Math.hypot(ex, ey)));
            double nx = -dy / length * reach, ny = dx / length * reach;
            int pos = 0, neg = 0, clipped = 0;
            for (int s = 0; s < 32; s++) {
                double t = 0.04 + 0.92 * (s + 0.5) / 32;
                double x = p[i] + dx * t, y = p[i + 1] + dy * t;
                int inside = sample(x + nx, y + ny);
                brightness += inside / (255.0 * 128);
                if (x - nx < 1 || x - nx >= w - 1 || y - ny < 1 || y - ny >= h - 1) {
                    clipped++;
                    continue;
                }
                int diff = inside - sample(x - nx, y - ny);
                if (diff > 9) pos++;
                if (diff < -9) neg++;
                squared += Math.min(1, Math.abs(diff) / 65.0) / 128;
            }
            double score = Math.max(pos, neg) / 32.0;
            if (clipped >= 22) frameEdges++;
            weakest = Math.min(weakest, score);
            consistency += (pos - neg) / 128.0;
            average += score / 4;
        }
        double[] features = {average, weakest, brightness, consistency, squared, minAngle, area, frameEdges / 4.0};
        if (examples != null) examples.accept(q, features);
        if (frameEdges > 0 || weakest < 0.28 || minAngle < 0.50 || average < 0.54 || area < 0.085) return;
        if (examiningLayer) {
            // A dark heading can occupy one edge. Require a consistently brighter paper plane
            // across the perimeter. The caller also verifies overlap and the physical margins.
            double rank = average + .4*weakest + .2*consistency + .2*area;
            if (weakest >= .38 && average > .74 && brightness > .58 && consistency > .58 && rank > bestRank) {
                bestRank = rank;
                best = q;
            }
            return;
        }
        double confidence = OutlineModel.probability(features);
        double rank = confidence * (0.35 + area * 0.65) * (0.5 + average * 0.5);
        if (confidence >= 0.65 && rank > bestRank) { bestRank = rank; best = q; }
    }
}
