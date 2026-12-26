package com.chalkak.pdf;

/** Limit pixels instead of shrinking a long receipt to the same height as a square photo. */
final class PageResolution {
    static final int EXPORT = 12288;
    static final int REVIEW = 4096;

    private PageResolution() {}

    static int[] fit(int width, int height, int maximumSide, long memoryBytes, boolean allowUpscale) {
        if (width < 1 || height < 1 || maximumSide < 1) throw new IllegalArgumentException("Bad dimensions");
        long megapixels = memoryBytes >= 256L * 1024 * 1024 ? 9_000_000L
                : memoryBytes >= 160L * 1024 * 1024 ? 6_400_000L : 3_600_000L;
        if (maximumSide == REVIEW) megapixels = Math.min(megapixels, 2_650_000L);
        int max = Math.max(width, height);
        double scale = Math.min(maximumSide / (double) max,
                Math.sqrt(megapixels / ((double) width * height)));
        if (!allowUpscale) scale = Math.min(scale, 1);
        return new int[]{
                Math.max(1, (int) Math.floor(width * scale + 1e-7)),
                Math.max(1, (int) Math.floor(height * scale + 1e-7))
        };
    }
}
