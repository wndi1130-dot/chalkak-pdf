package com.chalkak.pdf;

/** Logistic regression on candidate outlines. See Train for the seed, samples and feature order. */
final class OutlineModel {
    private static final double[] WEIGHTS = {
        0.84417741, 9.65198034, -1.61822865, 2.52405932,
        0.67682872, -1.88154868, -0.70487526, -0.08340823
    };

    private OutlineModel() {}

    static double probability(double[] x) {
        double logit = -5.97086948;
        for (int i = 0; i < WEIGHTS.length; i++) logit += x[i] * WEIGHTS[i];
        return 1 / (1 + Math.exp(-logit));
    }
}
