package com.chalkak.pdf;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

import static com.chalkak.pdf.JpegPdfTest.check;

public final class CoreTest {
    public static void main(String[] args) throws Exception {
        geometry();
        outputResolution();
        restorePoint();
        BlurReviewTest.run();
        SelectionTest.run();
        NeuralTest.run();
        ForegroundChecks.run();
        DraftTest.run();
        tone();
        JpegPdfTest.run();
        ImprovementsTest.run();
        ScanUpgradeTest.run();
        accuracy();
    }

    private static void outputResolution() {
        int[] receipt = PageResolution.fit(1080, 12000, PageResolution.EXPORT, 256L<<20, false);
        check(receipt[0] >= 860 && receipt[1] >= 9500, "Receipt was reduced to a narrow strip");
        int[] regular = PageResolution.fit(3264, 2448, PageResolution.EXPORT, 256L<<20, false);
        check(regular[0] == 3264 && regular[1] == 2448, "Unnecessary downsampling");
        Random random = new Random(90103);
        for (int i=0;i<3000;i++) {
            int w = 1+random.nextInt(100000), h = 1+random.nextInt(100000);
            long max = i%3==0 ? 9_000_000 : i%3==1 ? 6_400_000 : 3_600_000;
            int limit = i%4 == 0 ? PageResolution.REVIEW : PageResolution.EXPORT;
            int[] wh = PageResolution.fit(w,h,limit,(i%3==0?256L:i%3==1?192L:96L)<<20,false);
            check(wh[0]>0 && wh[0]<=w && wh[1]>0 && wh[1]<=h && Math.max(wh[0],wh[1])<=limit,
                    "Size outside bounds");
            check((long)wh[0]*wh[1]<=max, "Budget exceeded");
        }
        System.out.println("PASS resolution: letter, long receipt and 3000 size constraints");
    }

    private static void restorePoint() {
        Quad q = new Quad(.10f,.14f,.88f,.12f,.92f,.89f,.12f,.90f);
        Page edited = new Page(UUID.randomUUID().toString(), q, q.move(1,.854f,.08f),
                3, Page.Tone.MONO, false, true);
        Page all = edited.wholeOrPrevious();
        check(all.crop.equals(Quad.FULL) && all.tone == Page.Tone.COLOR, "Full photo");
        Page back = all.rotate().wholeOrPrevious();
        check(back.crop.equals(edited.crop) && back.tone==edited.tone && back.turns==0 && back.needsCheck(),
                "Restore lost previous custom edit or dismissed review");
        check(!back.checked().needsCheck(), "Review not acknowledged");
        Page accepted = new Page(edited.id,q,q,0,Page.Tone.PAPER,true,true).checked();
        check(!accepted.wholeOrPrevious().wholeOrPrevious().needsCheck(), "Lost acknowledgement");
        Draft list = Draft.EMPTY.add(edited);
        check(list.checksNeeded()==1 && list.position(edited.id)==0 && list.position("missing")==-1,
                "Unresolved count");
        check(list.replace(edited.checked()).checksNeeded()==0, "Still marked after confirmation");
        System.out.println("PASS review: reversible original, manual corner edit, rotation and acknowledgement");
    }

    private static void geometry() {
        float[] bad = {0,0, 1,1, 0,1, 1,0};
        check(!Quad.valid(bad), "Crossed corners accepted");
        check(!Quad.valid(new float[8]), "Collapsed corners accepted");
        check(!Quad.valid(new float[]{Float.NaN,0,1,0,1,1,0,1}), "NaN");
        check(Quad.FULL.move(1, 0, 1) == Quad.FULL, "Invalid drag accepted");
        check(Math.abs(Quad.FULL.aspect(100, 200) - 0.5) < 1e-7, "Ratio");
        float[] copy = Quad.FULL.coordinates();
        copy[0] = 0.5f;
        check(Quad.FULL.x(0) == 0, "Aliased corners");
        Random random = new Random(337);
        Quad q = Quad.FULL;
        for (int i = 0; i < 10000; i++) {
            q = q.move(i % 4, random.nextFloat() * 1.4f - .2f, random.nextFloat() * 1.4f - .2f);
            check(Quad.valid(q.coordinates()) && q.aspect(300, 400) > 0, "Invalid drag " + i);
            int n = i % 4;
            int[] crop = q.searchArea(1080, 1440);
            check(crop[0]>=0 && crop[1]>=0 && crop[2]<=1080 && crop[3]<=1440, "Region exceeds input");
            Quad mapped = Quad.FULL.inPhoto(crop,1080,1440);
            check(mapped!=null && Quad.area(mapped.coordinates()) + .00001 >= Quad.area(q.coordinates()), "Search ROI");
            Quad moved = q.moveEdge(n, random.nextFloat()*2-1, random.nextFloat()*2-1);
            check(Quad.valid(moved.coordinates()), "Crossed edge " + i);
            for (int k : new int[]{(n + 2) & 3, (n + 3) & 3})
                check(moved.x(k) == q.x(k) && moved.y(k) == q.y(k), "Opposite edge shifted");
            check(q.distance(q.rotated(n).rotated(4 - n)) < 0.000002, "Editor rotation mismatch");
        }
        Page page = new Page(UUID.randomUUID().toString(), null, Quad.FULL, 0, Page.Tone.PAPER, false);
        check(page.rotate().rotate().rotate().rotate().turns == 0, "Rotation");
        check(page.crop(q).crop(Quad.FULL).id.equals(page.id), "Original identity lost");
        check(page.tone(Page.Tone.MONO).tone != page.tone, "Tone mutation");
        System.out.println("PASS geometry: 10,000 constrained edits, ratio, rotation, immutable page");
    }

    private static void tone() {
        int w = 317, h = 401;
        int[] image = new int[w * h];
        for (int j = 0; j < image.length; j++) {
            int gray = j % w * 72 / w + 155;
            if (j % 31 == 0) gray = 41;
            image[j] = 0xff000000 | gray * 0x10101;
        }
        for (Page.Tone mode : Page.Tone.values()) {
            PaperTone tone = new PaperTone(w, h);
            int step = tone.stripHeight();
            int[] result = image.clone();
            for (int pass = 0; pass < 2; pass++) {
                for (int y = 0; y < h; y += step) {
                    int lines = Math.min(h - y, step);
                    int[] strip = Arrays.copyOfRange(image, y * w, (y + lines) * w);
                    if (pass == 0) tone.sampleStrip(strip, w, lines, y);
                    else {
                        tone.applyStrip(strip, w, lines, y, mode);
                        System.arraycopy(strip, 0, result, y * w, strip.length);
                    }
                }
            }
            if (mode == Page.Tone.COLOR) check(Arrays.equals(image, result), "Original pixels changed");
            else {
                for (int i = 0; i < result.length; i++)
                    check(i % 31 == 0 ? PaperTone.gray(result[i]) < 65 : PaperTone.gray(result[i]) > 233,
                            "Fine marks or lighting correction lost");
            }
        }
        System.out.println("PASS tones: uneven light, dark fine marks and unmodified color");
    }

    private static void accuracy() {
        Random r = new Random(580220);
        int[] found = new int[6], correct = new int[6];
        int falseAlarm = 0;
        double error = 0;
        long start = System.nanoTime();
        for (int i = 0; i < 210; i++) {
            int type = i % 6;
            Scenes s = new Scenes(r, type, i >= 180);
            Quad result = Detector.find(Scenes.W, Scenes.H, s.pixels);
            if (result == null) continue;
            if (s.answer == null) { falseAlarm++; continue; }
            found[type]++;
            double delta = s.answer.distance(result);
            error += delta;
            if (delta <= 0.03) correct[type]++;
            else if (found[type] - correct[type] <= 2)
                System.out.printf(Locale.ROOT, "Outlier scene %d: %.4f%n", i, delta);
        }
        int detections = Arrays.stream(found).sum(), hits = Arrays.stream(correct).sum();
        System.out.printf(Locale.ROOT, "held-out detected=%d/180 accurate=%d/180 avgMaxError=%.5f emptyFalse=%d/30 ms=%.0f%n",
                detections, hits, error / Math.max(detections, 1), falseAlarm, (System.nanoTime() - start) / 1e6);
        System.out.println("Groups: perspective, rotation, shadow, clutter, pale, receipt");
        System.out.println("Detected = " + Arrays.toString(found) + " accurate = " + Arrays.toString(correct));
        check(Detector.find(100, 100, new int[10000]) == null, "Blank background");
        check(hits >= 160 && detections - hits <= 6 && falseAlarm == 0, "Detection regression");
        System.out.println("PASS outlines");
    }
}
