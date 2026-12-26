package com.chalkak.pdf;

import java.util.Arrays;

/** Clockwise image coordinates. The first point maps to the top left of the PDF. */
final class Quad {
    static final Quad FULL = new Quad(0, 0, 1, 0, 1, 1, 0, 1);
    private final float[] points;

    Quad(float... normalized) {
        if (!valid(normalized)) throw new IllegalArgumentException("Invalid document corners");
        points = normalized.clone();
    }

    static boolean valid(float[] p) {
        if (p == null || p.length != 8) return false;
        for (float value : p) if (!(value >= 0 && value <= 1)) return false;
        for (int i = 0; i < 8; i += 2) {
            int j = (i + 2) % 8, k = (i + 4) % 8;
            double x = p[j] - p[i], y = p[j + 1] - p[i + 1];
            double u = p[k] - p[j], v = p[k + 1] - p[j + 1];
            double cross = x * v - y * u;
            if (cross < 0.002 || x * x + y * y < 0.0025
                    || cross < 0.12 * Math.hypot(x, y) * Math.hypot(u, v)) return false;
        }
        return area(p) >= 0.015;
    }

    static double area(float[] p) {
        double sum = 0;
        for (int i = 0; i < 8; i += 2)
            sum += p[i] * p[(i + 3) % 8] - p[i + 1] * p[(i + 2) % 8];
        return sum * 0.5;
    }

    float x(int i) { return points[2 * i]; }
    float y(int i) { return points[2 * i + 1]; }
    float[] coordinates() { return points.clone(); }

    Quad move(int i, float x, float y) {
        float[] next = coordinates();
        next[i * 2] = Math.max(0, Math.min(x, 1));
        next[i * 2 + 1] = Math.max(0, Math.min(y, 1));
        return valid(next) ? new Quad(next) : this;
    }

    Quad moveEdge(int side, float deltaX, float deltaY) {
        if (!Float.isFinite(deltaX) || !Float.isFinite(deltaY)) return this;
        int next = (side + 1) & 3;
        float dx = Math.max(-Math.min(x(side), x(next)), Math.min(deltaX, 1 - Math.max(x(side), x(next))));
        float dy = Math.max(-Math.min(y(side), y(next)), Math.min(deltaY, 1 - Math.max(y(side), y(next))));
        // Preserve the opposite edge even if the finger travels across the document.
        float low = 0, high = 1;
        Quad result = this;
        for (int tries = 0; tries < 13; tries++) {
            float t = tries == 0 ? 1 : (low + high) * .5f;
            float[] p = coordinates();
            p[2*side] += dx*t; p[2*side+1] += dy*t;
            p[2*next] += dx*t; p[2*next+1] += dy*t;
            if (valid(p)) {
                result = new Quad(p);
                if (t == 1) return result;
                low = t;
            } else high = t;
        }
        return result;
    }

    Quad rotated(int clockwise) {
        int turns = clockwise & 3;
        if (turns == 0 || equals(FULL)) return this;
        float[] p = new float[8];
        for (int i = 0; i < 4; i++) {
            float x = x(i), y = y(i);
            for (int k = 0; k < turns; k++) {
                float oldX = x;
                x = 1 - y;
                y = oldX;
            }
            int j = 2 * ((i + turns) & 3);
            p[j] = x;
            p[j + 1] = y;
        }
        return new Quad(p);
    }

    double distance(Quad other) {
        double max = 0;
        for (int i = 0; i < 4; i++)
            max = Math.max(max, Math.hypot(x(i) - other.x(i), y(i) - other.y(i)));
        return max;
    }

    /** Same corner order, but started at corner {@code turns}. Validity is shift invariant. */
    private Quad shifted(int turns) {
        float[] p = new float[8];
        for (int i = 0; i < 4; i++) {
            int j = 2 * ((i + turns) & 3);
            p[j] = x(i);
            p[j + 1] = y(i);
        }
        return new Quad(p);
    }

    /**
     * Worst corner error over the best cyclic shift. Two descriptions of one sheet that start at
     * different corners are the same rectangle, so index-based distance must not call them a conflict.
     */
    double polygonDistance(Quad other) {
        double best = Double.MAX_VALUE;
        for (int shift = 0; shift < 4; shift++) {
            double worst = 0;
            for (int i = 0; i < 4; i++) {
                int j = (i + shift) & 3;
                worst = Math.max(worst, Math.hypot(x(i) - other.x(j), y(i) - other.y(j)));
                if (worst >= best) break;
            }
            if (worst < best) best = worst;
        }
        return best;
    }

    /** The cyclic shift of this outline whose corner indices match {@code target} best. */
    Quad alignTo(Quad target) {
        int bestShift = 0;
        double best = Double.MAX_VALUE;
        for (int shift = 0; shift < 4; shift++) {
            double worst = 0;
            for (int i = 0; i < 4; i++) {
                int j = (i + shift) & 3;
                worst = Math.max(worst, Math.hypot(x(i) - target.x(j), y(i) - target.y(j)));
                if (worst >= best) break;
            }
            if (worst < best) { best = worst; bestShift = shift; }
        }
        return bestShift == 0 ? this : shifted(bestShift);
    }

    Quad blend(Quad newer, float weight) {
        float[] p = coordinates();
        for (int i = 0; i < 8; i++) p[i] += (newer.points[i] - p[i]) * weight;
        return valid(p) ? new Quad(p) : newer;
    }

    int[] searchArea(int width, int height) {
        float left = 1, right = 0, top = 1, bottom = 0;
        for (int i=0;i<4;i++) {
            left=Math.min(left,x(i)); right=Math.max(right,x(i));
            top=Math.min(top,y(i)); bottom=Math.max(bottom,y(i));
        }
        float xPad = (right-left)*.10f, yPad = (bottom-top)*.10f;
        return new int[]{Math.max(0,(int)Math.floor((left-xPad)*width)),
                Math.max(0,(int)Math.floor((top-yPad)*height)),
                Math.min(width,(int)Math.ceil((right+xPad)*width)),
                Math.min(height,(int)Math.ceil((bottom+yPad)*height))};
    }

    Quad inPhoto(int[] bounds, int width, int height) {
        float[] p = coordinates();
        for (int i=0;i<8;i+=2) {
            p[i]=(bounds[0]+p[i]*(bounds[2]-bounds[0]))/width;
            p[i+1]=(bounds[1]+p[i+1]*(bounds[3]-bounds[1]))/height;
        }
        return valid(p) ? new Quad(p) : null;
    }

    float[] pixels(int width, int height) {
        float[] xy = coordinates();
        for (int i = 0; i < 8; i++) xy[i] *= (i % 2 == 0 ? width : height);
        return xy;
    }

    // Columns of the unit-square homography, corrected for the camera principal point.
    double aspect(int width, int height) {
        float[] p = pixels(width, height);
        double dx1 = p[2] - p[4], dx2 = p[6] - p[4], dx3 = p[0] - p[2] + p[4] - p[6];
        double dy1 = p[3] - p[5], dy2 = p[7] - p[5], dy3 = p[1] - p[3] + p[5] - p[7];
        double den = dx1 * dy2 - dx2 * dy1;
        double g = (dx3 * dy2 - dx2 * dy3) / den;
        double h = (dx1 * dy3 - dx3 * dy1) / den;
        double a = p[2] - p[0] + g * (p[2] - width * 0.5);
        double d = p[3] - p[1] + g * (p[3] - height * 0.5);
        double b = p[6] - p[0] + h * (p[6] - width * 0.5);
        double e = p[7] - p[1] + h * (p[7] - height * 0.5);
        double f = Math.max(width, height) * 0.9;
        double f2 = -(a * b + d * e) / (g * h);
        if (!(f2 > f * f * 0.38 && f2 < f * f * 3)) f2 = f * f;
        double aspect = Math.sqrt((a * a + d * d + f2 * g * g) / (b * b + e * e + f2 * h * h));
        double flat = (Math.hypot(p[2] - p[0], p[3] - p[1]) + Math.hypot(dx2, dy2))
                / (Math.hypot(p[6] - p[0], p[7] - p[1]) + Math.hypot(dx1, dy1));
        return aspect > flat * 0.7 && aspect < flat * 1.45 ? aspect : flat;
    }

    @Override public boolean equals(Object obj) {
        return obj instanceof Quad && Arrays.equals(points, ((Quad) obj).points);
    }

    @Override public int hashCode() { return Arrays.hashCode(points); }
}
