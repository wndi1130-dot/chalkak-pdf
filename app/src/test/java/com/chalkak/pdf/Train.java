package com.chalkak.pdf;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Reproduce the outline classifier without personal photos or remote model files. */
public final class Train {
    private static final class Sample {
        final double[] x;
        final int target;
        Sample(double[] x, int target) { this.x = x; this.target = target; }
    }

    public static void main(String[] args) {
        Random r = new Random(7055409);
        List<Sample> samples = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            Scenes scene = new Scenes(r, i % 6, false);
            Detector.find(Scenes.W, Scenes.H, scene.pixels, (q, x) -> {
                double err = scene.answer.distance(q);
                if (err < 0.024 || err > 0.05) samples.add(new Sample(x, err < 0.024 ? 1 : 0));
            });
        }
        int pos = 0;
        for (Sample s : samples) pos += s.target;
        int neg = samples.size() - pos;
        if (pos < 300 || neg < 30) throw new AssertionError("Insufficient samples " + pos + " " + neg);
        double[] weights = new double[9];
        for (int iteration = 0; iteration < 2000; iteration++) {
            double[] update = new double[weights.length];
            for (Sample s : samples) {
                double logit = weights[0];
                for (int j = 1; j < weights.length; j++) logit += weights[j] * s.x[j - 1];
                double err = (s.target - 1 / (1 + Math.exp(-logit))) * 0.5 / (s.target == 1 ? pos : neg);
                update[0] += err;
                for (int j = 1; j < weights.length; j++) update[j] += err * s.x[j - 1];
            }
            for (int j = 0; j < weights.length; j++) weights[j] += update[j] - (j == 0 ? 0 : 0.0005 * weights[j]);
        }
        System.out.println("600 synthetic pages: " + pos + " positive, " + neg + " negative outlines");
        for (double weight : weights) System.out.printf(Locale.ROOT, "%.8f, ", weight);
        System.out.println();
        TrainMargins.main(args);
    }
}
