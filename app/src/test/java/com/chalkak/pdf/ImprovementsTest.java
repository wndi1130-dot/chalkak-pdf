package com.chalkak.pdf;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;

import static com.chalkak.pdf.JpegPdfTest.check;

/** Regression and property tests for 1.5.0 detection, tone, tracker and storage fixes. */
final class ImprovementsTest {
    private static int[] applyTone(int[] pixels, int w, int h, Page.Tone mode) {
        PaperTone tone = new PaperTone(w, h);
        int step = tone.stripHeight();
        int[] out = pixels.clone();
        for (int y = 0; y < h; y += step) {
            int len = Math.min(step, h - y);
            tone.sampleStrip(Arrays.copyOfRange(pixels, y * w, (y + len) * w), w, len, y);
        }
        for (int y = 0; y < h; y += step) {
            int len = Math.min(step, h - y);
            int[] strip = Arrays.copyOfRange(pixels, y * w, (y + len) * w);
            tone.applyStrip(strip, w, len, y, mode);
            System.arraycopy(strip, 0, out, y * w, strip.length);
        }
        return out;
    }

    static void run() {
        darkHeaderAntiWashout();
        darkBannerEdgeCases();
        shadowRedStampAndCrispShadowEdge();
        uniformDarkPageNoCollapse();
        shadowsExactSlidingMax();
        quadCyclicAlignment();
        withMaskResidualGainAndNoiseGuard();
        narrowReceiptBlur();
        panningAndGlitchRecovery();
        draftBoundsAndStrideSampling();
        System.out.println("PASS improvements: anti-washout, crisp shadow, dark page, O(N) shadows, cyclic quad, mask residual, blur, panning, bounds");
    }

    private static void darkHeaderAntiWashout() {
        int w = 480, h = 640;
        int[] doc = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean banner = y >= 40 && y < 180 && x >= 40 && x < 440;
                doc[y * w + x] = banner ? 0xff18364e : 0xfff0e6d2;
            }
        }
        int[] out = applyTone(doc, w, h, Page.Tone.PAPER);
        int bannerLuma = PaperTone.gray(out[110 * w + 240]);
        int paperLuma = PaperTone.gray(out[400 * w + 240]);
        check(bannerLuma < 65, "Dark header washed out to luma=" + bannerLuma);
        check(paperLuma >= 240, "Warm paper not whitened: " + paperLuma);
    }

    private static void darkBannerEdgeCases() {
        int w = 480, h = 640;
        // 1) Neutral dark banner split between luma 47 and 49 must not form a cliff across tiles.
        int[] splitGray = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                boolean banner = y >= 40 && y < 180 && x >= 40 && x < 440;
                int v = !banner ? 240 : (x < w / 2 ? 47 : 49);
                splitGray[y * w + x] = 0xff000000 | (v * 0x10101);
            }
        int[] splitOut = applyTone(splitGray, w, h, Page.Tone.PAPER);
        int left = PaperTone.gray(splitOut[108 * w + 100]), right = PaperTone.gray(splitOut[108 * w + 380]);
        check(Math.abs(left - right) <= 15, "Cliff across dark neutral banner 47/49: " + left + " vs " + right);

        // 2) White text pixels inside a dark navy banner must not flip the tile into paper mode.
        int[] navyText = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                navyText[y * w + x] = (y >= 40 && y < 180 && x >= 40 && x < 440) ? 0xff18364e : 0xfff0e6d2;
        navyText[108 * w + 228] = 0xffffffff;
        int[] navyOut = applyTone(navyText, w, h, Page.Tone.PAPER);
        int solidNavy = PaperTone.gray(navyOut[108 * w + 100]), textTileNavy = PaperTone.gray(navyOut[108 * w + 220]);
        check(Math.abs(solidNavy - textTileNavy) <= 10 && textTileNavy < 65,
                "White pixel caused blotch in navy banner: " + solidNavy + " vs " + textTileNavy);

        // 3) Dark maroon banner (90,35,40) must preserve its red-over-blue chroma instead of greying out.
        int[] maroon = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                maroon[y * w + x] = (y >= 40 && y < 180 && x >= 40 && x < 440) ? 0xff5a2328 : 0xfff0e6d2;
        int[] maroonOut = applyTone(maroon, w, h, Page.Tone.PAPER);
        int mp = maroonOut[108 * w + 240];
        int maroonChroma = ((mp >> 16) & 255) - Math.max((mp >> 8) & 255, mp & 255);
        check(maroonChroma >= 40, "Dark maroon banner lost chroma: " + maroonChroma);
    }

    private static void shadowRedStampAndCrispShadowEdge() {
        int w = 480, h = 640;
        int[] doc = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double shade = x < w / 2 ? 0.55 : 0.95;
                int base = (int) Math.round(235 * shade);
                doc[y * w + x] = 0xff000000 | (base * 0x10101);
            }
        }
        for (int y = 260; y <= 310; y++) {
            for (int x = 80; x <= 140; x++) {
                doc[y * w + x] = 0xff000000 | (105 << 16) | (23 << 8) | 20;
            }
        }
        int[] out = applyTone(doc, w, h, Page.Tone.PAPER);
        int stamp = out[285 * w + 110];
        int r = (stamp >> 16) & 255, g = (stamp >> 8) & 255, b = stamp & 255;
        int chroma = r - Math.max(g, b);
        int shadowPaper = PaperTone.gray(out[100 * w + 100]);
        check(chroma >= 120, "Red stamp washed out in shadow, chroma=" + chroma);
        check(shadowPaper >= 240, "Shadowed paper not lifted: " + shadowPaper);
        // Verify no gray band forms along the crisp shadow edge (x=216..228 inside the shadowed half).
        check(PaperTone.gray(out[100 * w + 216]) >= 245, "Gray band at shadow edge x=216: " + PaperTone.gray(out[100 * w + 216]));
        check(PaperTone.gray(out[100 * w + 228]) >= 245, "Gray band at shadow edge x=228: " + PaperTone.gray(out[100 * w + 228]));
    }

    private static void uniformDarkPageNoCollapse() {
        int w = 240, h = 320;
        for (int level : new int[]{66, 69, 70}) {
            int[] dim = new int[w * h];
            Arrays.fill(dim, 0xff000000 | (level * 0x10101));
            int[] out = applyTone(dim, w, h, Page.Tone.PAPER);
            int after = PaperTone.gray(out[160 * w + 120]);
            check(after >= 165, "Uniform dark page (level=" + level + ") collapsed to " + after);
        }
        // Even an entirely saturated dark cover (paperCount==0) must never darken below 1.4.2 baseline.
        int[] veryDark = new int[w * h];
        Arrays.fill(veryDark, 0xff18364e);
        int[] out = applyTone(veryDark, w, h, Page.Tone.PAPER);
        int after = PaperTone.gray(out[160 * w + 120]);
        check(after >= 70, "Very dark cover collapsed to " + after);
    }

    private static void shadowsExactSlidingMax() {
        Random rnd = new Random(20261226);
        int[][] dims = {{32, 32}, {47, 53}, {96, 64}, {117, 131}};
        for (int[] d : dims) {
            int w = d[0], h = d[1], n = w * h;
            int[] rgb = new int[n];
            for (int i = 0; i < n; i++) rgb[i] = 0xff000000 | rnd.nextInt(0x1000000);
            int[] fast = Lighting.shadows(rgb, w, h);
            int radius = Math.max(3, Math.min(w, h) / 14);
            int[] gray = new int[n], hor = new int[n];
            for (int i = 0; i < n; i++) gray[i] = PaperTone.gray(rgb[i]);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int hi = 0;
                    for (int k = Math.max(0, x - radius); k <= Math.min(w - 1, x + radius); k++)
                        hi = Math.max(hi, gray[y * w + k]);
                    hor[y * w + x] = hi;
                }
            }
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int hi = 48;
                    for (int k = Math.max(0, y - radius); k <= Math.min(h - 1, y + radius); k++)
                        hi = Math.max(hi, hor[k * w + x]);
                    int c = rgb[y * w + x], expect = 0xff000000;
                    for (int shift = 0; shift < 24; shift += 8)
                        expect |= Math.min(255, ((c >> shift) & 255) * 234 / hi) << shift;
                    check(fast[y * w + x] == expect, "Sliding max mismatch at " + w + "x" + h + " (" + x + "," + y + ")");
                }
            }
        }
    }

    private static void quadCyclicAlignment() {
        Random rnd = new Random(99173);
        for (int i = 0; i < 400; i++) {
            float x0 = 0.05f + rnd.nextFloat() * 0.20f, y0 = 0.05f + rnd.nextFloat() * 0.20f;
            float x1 = 0.70f + rnd.nextFloat() * 0.25f, y1 = 0.05f + rnd.nextFloat() * 0.20f;
            float x2 = 0.70f + rnd.nextFloat() * 0.25f, y2 = 0.70f + rnd.nextFloat() * 0.25f;
            float x3 = 0.05f + rnd.nextFloat() * 0.20f, y3 = 0.70f + rnd.nextFloat() * 0.25f;
            Quad q = new Quad(x0, y0, x1, y1, x2, y2, x3, y3);
            for (int shift = 0; shift < 4; shift++) {
                float[] rot = new float[8];
                for (int c = 0; c < 4; c++) {
                    int src = (c + shift) & 3;
                    rot[2 * c] = q.x(src);
                    rot[2 * c + 1] = q.y(src);
                }
                Quad shifted = new Quad(rot);
                check(q.polygonDistance(shifted) < 1e-6, "Cyclic polygonDistance nonzero");
                Quad aligned = shifted.alignTo(q);
                check(aligned.distance(q) < 1e-6, "alignTo did not restore vertex order");
            }
        }
    }

    private static void withMaskResidualGainAndNoiseGuard() {
        int side = 320;
        // Sheet covers [0.30..0.70] x [0.25..0.75] (area=0.20); base clips bottom 11% ([0.30..0.70] x [0.25..0.695]).
        Quad sheet = new Quad(0.30f, 0.25f, 0.70f, 0.25f, 0.70f, 0.75f, 0.30f, 0.75f);
        Quad clipped = new Quad(0.30f, 0.25f, 0.70f, 0.25f, 0.70f, 0.695f, 0.30f, 0.695f);
        byte[] alpha = new byte[side * side];
        int[] rgb = new int[side * side];
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                boolean inside = x >= 96 && x < 224 && y >= 80 && y < 240;
                alpha[y * side + x] = (byte) (inside ? 255 : 0);
                rgb[y * side + x] = !inside ? 0xff463c33 : y < 222 ? 0xfff5f4ee : 0xffcfd2d5;
            }
        }
        PageMask mask = new PageMask(alpha, side);
        PageBoundary boundary = new PageBoundary(side, side, rgb);
        boundary.add(new PaperCorners(clipped, 0.88, 0.91));
        Quad chosen = boundary.withMask(mask);
        check(chosen != null && chosen.polygonDistance(sheet) < 0.03,
                "Residual gain failed to recover clipped sheet margin");

        // Precedence guard: two separate same-luma chromatic blobs produce separation>=0.82, fit<0.60,
        // Detector.detect()==null (base==null), and strong RGB edge support (>0.7), isolating the fit>=0.60 guard.
        byte[] splitAlpha = new byte[side * side];
        int[] patterned = new int[side * side];
        Arrays.fill(patterned, 0xff546270); // luma ~95
        for (int y = 96; y < 180; y++)
            for (int x = 96; x < 180; x++) {
                splitAlpha[y * side + x] = (byte) 255;
                patterned[y * side + x] = 0xff785e40; // luma ~95, strong R/B chroma delta
            }
        for (int y = 10; y < 94; y++)
            for (int x = 210; x < 294; x++) {
                splitAlpha[y * side + x] = (byte) 255;
                patterned[y * side + x] = 0xff785e40;
            }
        PageMask splitMask = new PageMask(splitAlpha, side);
        Quad blob = splitMask.strongest();
        check(blob != null && splitMask.fit(blob) < 0.60 && splitMask.perimeter(blob) >= 0.82,
                "Test fixture did not exercise fit<0.60 & perimeter>=0.82");
        PageBoundary empty = new PageBoundary(side, side, patterned);
        check(empty.best() == null, "Expected base==null for isoluminant blobs");
        check(empty.withMask(splitMask) == null, "Low-fit split blob bypassed fit>=0.60 guard");
    }

    private static void narrowReceiptBlur() {
        // Strip width=0.056, height=0.28: unnormalized cross<0.012 leaves 0 inner samples because
        // horizontal inset 0.012/0.28=0.043 per side exceeds half-width 0.028; normalized edge inset finds blur.
        int w = 400, h = 500;
        int[] blurry = new int[w * h];
        Arrays.fill(blurry, 0xffd0d0d0);
        Quad narrow = new Quad(0.472f, 0.36f, 0.528f, 0.36f, 0.528f, 0.64f, 0.472f, 0.64f);
        check(PaperTone.blurry(blurry, w, h, narrow), "Blurred narrow strip was missed");
        int[] sharp = blurry.clone();
        for (int y = 190; y < 310; y += 6)
            for (int x = 192; x < 208; x++)
                sharp[y * w + x] = 0xff151515;
        check(!PaperTone.blurry(sharp, w, h, narrow), "Sharp narrow strip falsely flagged blurry");
    }

    private static void panningAndGlitchRecovery() {
        // 1) Slow steady panning (0.018/frame) stayed permanently locked on 1.4.2, but breaks lock via anchor drift.
        OutlineTracker pan = new OutlineTracker();
        int lockedAfterDrift = 0;
        for (int i = 0; i < 6; i++) {
            float dx = i * 0.018f;
            Quad q = new Quad(0.05f + dx, 0.10f, 0.55f + dx, 0.10f, 0.55f + dx, 0.80f, 0.05f + dx, 0.80f);
            pan.update(q, 100 + i * 200L);
            if (i >= 2 && pan.confirmed(150 + i * 200L) != null) lockedAfterDrift++;
        }
        check(lockedAfterDrift < 3, "Slow panning stayed continuously locked (" + lockedAfterDrift + "/4)");

        // 2) S, S, J, S, J: recovering from a 1-frame jump must keep lock so the next jump is still suppressed.
        Quad sheet = new Quad(0.15f, 0.08f, 0.85f, 0.08f, 0.85f, 0.92f, 0.15f, 0.92f);
        Quad jump = new Quad(0.15f, 0.08f, 0.85f, 0.08f, 0.85f, 0.56f, 0.15f, 0.56f);
        OutlineTracker glitch = new OutlineTracker();
        glitch.update(sheet, 100);
        glitch.update(sheet, 300);
        check(glitch.confirmed(320) != null, "Initial lock failed");
        check(glitch.update(jump, 500).distance(sheet) < 0.001, "First 1-frame jump not suppressed");
        check(glitch.update(sheet, 700).distance(sheet) < 0.001, "Recovery after jump failed");
        check(glitch.confirmed(720) != null, "Lock lost after 1-frame jump recovery");
        check(glitch.update(jump, 900).distance(sheet) < 0.001, "Second 1-frame jump leaked through");
    }

    private static void draftBoundsAndStrideSampling() {
        Page p = new Page(UUID.randomUUID().toString(), null, Quad.FULL, 0, Page.Tone.PAPER, false);
        boolean threwReplace = false;
        try { Draft.EMPTY.replace(p); } catch (IllegalStateException expected) { threwReplace = true; }
        check(threwReplace, "Empty Draft.replace should throw IllegalStateException");
        Draft one = Draft.EMPTY.add(p);
        boolean threwMove = false;
        try { one.move(1); } catch (IllegalArgumentException expected) { threwMove = true; }
        check(threwMove, "Out-of-range Draft.move should throw IllegalArgumentException");

        // Column-aliasing regression: width=416 (13*32) has bright pixels ONLY at x % 13 == 0 && y % 3 == 0
        // (2.56% of pixels, well below the 95th percentile tail of 5%) and dark gray (60) elsewhere.
        // Flat i+=13 lands exclusively on x % 13 == 0 (33% bright -> gain=1.0); 2D stride sees 2.6% bright -> gain=2.2.
        int w = 416, h = 260;
        int[] rgb = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                rgb[y * w + x] = (x % 13 == 0 && y % 3 == 0) ? 0xffffffff : 0xff3c3c3c;
        FloatBuffer buf = ByteBuffer.allocateDirect(PaperCorners.SIDE * PaperCorners.SIDE * 12)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        float[] scratch = new float[PaperCorners.SIDE * PaperCorners.SIDE * 3];
        PaperCorners.input(w, h, rgb, buf, scratch);
        // Sample an interior dark pixel (x=125 -> px=203.4, far from 195 and 208 multiples of 13):
        // without gain it is 60/255=0.235; with gain>=1.5 it is >=0.35.
        float darkSample = buf.get(128 * PaperCorners.SIDE + 125);
        check(darkSample > 0.35f, "Width-416 stride-13 aliasing missed dark scene, sample=" + darkSample);
    }
}
