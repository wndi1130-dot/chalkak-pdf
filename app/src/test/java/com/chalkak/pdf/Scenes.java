package com.chalkak.pdf;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Random;

final class Scenes {
    static final int W = 210, H = 280;
    final Quad answer;
    final int[] pixels;

    Scenes(Random r, int type, boolean empty) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int bg = type == 4 ? 195 : 24 + r.nextInt(140);
        g.setColor(new Color(bg, bg, bg));
        g.fillRect(0, 0, W, H);
        if (type == 3 || type == 5 || empty) {
            g.setColor(new Color(Math.min(245, bg + 26), bg, bg));
            for (int i = -H; i < W; i += 7 + r.nextInt(22)) g.drawLine(i, 0, i + H / 3, H);
            g.setColor(new Color(45, 57, 73));
            g.fillOval(-12, H - 74, 48, 70);
            g.setColor(new Color(146, 138, 114));
            g.fillRect(W - 32, -15, 52, 73);
        }
        float[] pts = new float[8];
        do {
            double angle = (r.nextDouble() - 0.5) * (type == 1 ? 0.68 : 0.24);
            double cx = 0.46 + r.nextDouble() * 0.08, cy = 0.46 + r.nextDouble() * 0.08;
            double hw = type == 5 ? 0.12 + r.nextDouble() * 0.08 : 0.265 + r.nextDouble() * 0.135;
            double hh = 0.29 + r.nextDouble() * 0.12;
            for (int i = 0; i < 4; i++) {
                double x = (i == 1 || i == 2 ? hw : -hw) * (0.85 + 0.30 * r.nextDouble());
                double y = (i >= 2 ? hh : -hh) * (0.91 + 0.18 * r.nextDouble());
                pts[2 * i] = (float) (cx + x * Math.cos(angle) - y * Math.sin(angle) * H / W);
                pts[2 * i + 1] = (float) (cy + y * Math.cos(angle) + x * Math.sin(angle) * W / H);
            }
        } while (!fits(pts));
        answer = empty ? null : new Quad(pts);
        if (!empty) {
            Polygon paper = new Polygon();
            for (int i = 0; i < 4; i++) paper.addPoint(Math.round(pts[i * 2] * W), Math.round(pts[i * 2 + 1] * H));
            g.setColor(new Color(235, 237, 238));
            g.fillPolygon(paper);
            g.clip(paper);
            g.setColor(new Color(33, 35, 38));
            for (int i = 2; i < 20; i++) {
                double v = i / 22.0;
                double from = 0.08, to = i % 5 == 0 ? 0.64 : 0.93;
                while (from < to - 0.07) {
                    double length = Math.min(to - from, 0.06 + r.nextDouble() * 0.24);
                    g.drawLine(interpolate(pts, from, v, 0), interpolate(pts, from, v, 1),
                            interpolate(pts, from + length, v, 0), interpolate(pts, from + length, v, 1));
                    from += length + 0.03;
                }
            }
            g.setClip(null);
        }
        g.dispose();
        pixels = img.getRGB(0, 0, W, H, null, 0, W);
        for (int i = 0; i < pixels.length; i++) {
            double x = (double) (i % W) / W, y = (double) (i / W) / H;
            double light = type == 2 ? 0.57 + 0.43 * Math.min(1, Math.abs(x + y * 0.5 - 0.22) * 2) : 1.0;
            double vignette = 1 - 0.08 * (x * x + y * y);
            int gray = (int) Math.round(luma(pixels[i]) * light * vignette)
                    + r.nextInt(type == 4 ? 17 : 7) - (type == 4 ? 8 : 3);
            pixels[i] = Math.max(0, Math.min(255, gray)) * 0x10101;
        }
    }

    private static boolean fits(float[] p) {
        if (!Quad.valid(p)) return false;
        for (float v : p) if (v < 0.04 || v > 0.96) return false;
        return true;
    }

    private static int luma(int rgb) { return ((rgb & 255) + ((rgb >> 8) & 255) + ((rgb >> 16) & 255)) / 3; }

    private static int interpolate(float[] p, double u, double v, int i) {
        return (int) Math.round((i == 0 ? W : H) * ((p[i] * (1-u) + p[i+2] * u) * (1-v)
                + (p[i+6] * (1-u) + p[i+4] * u) * v));
    }
}
