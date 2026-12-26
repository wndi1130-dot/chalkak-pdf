package com.chalkak.pdf;

import java.util.Arrays;
import java.util.Random;
import java.util.UUID;
import static com.chalkak.pdf.JpegPdfTest.check;

final class IlluminationTest {
    private static int channel(int color, int shift, double scale) {
        return Math.min(255, (int) Math.round(((color >> shift) & 255) * scale));
    }

    private static int[] apply(int[] pixels, int w, int h, Page.Tone mode) {
        PaperTone tone = new PaperTone(w, h);
        int step = tone.stripHeight();
        int[] result = pixels.clone();
        for (int pass = 0; pass < 2; pass++) for (int y = 0; y < h; y += step) {
            int n = Math.min(step, h-y);
            int[] strip = Arrays.copyOfRange(pixels, y*w, (y+n)*w);
            if (pass == 0) tone.sampleStrip(strip,w,n,y);
            else {
                tone.applyStrip(strip,w,n,y,mode);
                System.arraycopy(strip,0,result,y*w,strip.length);
            }
        }
        return result;
    }

    static void run(CornerSession engine) throws Exception {
        int w = 480, h = 640;
        int[] cast = new int[w*h];
        int stamp = 0xffbc3726;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int color = x < w/2 ? 0xfff6bb72 : 0xff80c8fa;
            if (y % 42 < 2) color = 0xff1b1b1b;
            cast[y*w+x] = color;
        }
        for (int y = 91; y <= 102; y++) for (int x = 85; x <= 98; x++) cast[y*w+x] = stamp;
        int[] corrected = apply(cast,w,h,Page.Tone.PAPER);
        int[] original = apply(cast,w,h,Page.Tone.COLOR);
        check(Arrays.equals(cast,original), "Original changed");
        for (int x : new int[]{80,360}) {
            int c = corrected[180*w+x];
            check(Math.abs(((c >> 16)&255)-(c&255)) < 12 && PaperTone.gray(c) >= 239, "Color cast");
            check(PaperTone.gray(corrected[168*w+x]) <= 48, "Dark strokes removed");
        }
        int red = corrected[96*w+90];
        check(((red >> 16)&255) - (red&255) > 75, "Stamp faded");
        int[] blank = new int[192*256];
        check(ScanQuality.advice(null,blank,192,256) == ScanQuality.Advice.DARK, "Dark advice");
        check(Detector.recoveryGuide(192,256,blank,new Quad(.1f,.1f,.9f,.1f,.9f,.9f,.1f,.9f)) == null,
                "Old guide alone cannot authorize a crop");
        check(Detector.verifyPreview(192,256,blank,null,new Quad(.1f,.1f,.9f,.1f,.9f,.9f,.1f,.9f)) == null,
                "Stale guide accepted on a blank photo");
        Quad page = new Quad(.1f,.1f,.9f,.1f,.9f,.9f,.1f,.9f);
        Page item = new Page(UUID.randomUUID().toString(),page,page,0,Page.Tone.PAPER,false);
        check(ScanQuality.canKeep(item) && !ScanQuality.canKeep(item.crop(Quad.FULL)), "Edge guard");
        check(!ScanQuality.canKeep(new Page(item.id,page,page,0,item.tone,true)), "Blur guard");
        check(!ScanQuality.canKeep(new Page(item.id,null,Quad.FULL,0,item.tone,false)), "No corners");
        for (int sensor = 0; sensor < 4; sensor++) for (int turn = 0; turn < 4; turn++) {
            for (float x : new float[]{0f, .4f, 1f}) for (float y : new float[]{0f, .5f, 1f}) {
                int[] box = ScanQuality.meteringBox(x, y, sensor, turn, 4032, 3024, 4f / 3);
                check(box[0] >= 0 && box[1] >= 0 && box[0] + box[2] <= 4032
                        && box[1] + box[3] <= 3024, "Focus region outside sensor");
            }
        }
        int[] left = ScanQuality.meteringBox(0, 0, 1, 0, 4032, 3024, 4f / 3);
        check(left[0] == 0 && left[1] + left[3] == 3024, "Portrait sensor mapping");
        int hits = 0, bad = 0;
        Random r = new Random(553791);
        for (int i = 0; i < 30; i++) {
            Scenes sheet = new Scenes(r, i%6, false);
            int[] rgb = sheet.pixels.clone();
            for (int p = 0; p < rgb.length; p++) {
                double t = (p%Scenes.W) / (double) Scenes.W;
                double x = i%3 == 0 ? 0.08 : i%3 == 1 ? 0.92 : t;
                double light = .62 + .36 * (p/Scenes.W) / Scenes.H;
                int pixel = rgb[p];
                rgb[p] = (channel(pixel,16,light*(1.19-.68*x)) << 16)
                        | (channel(pixel,8,.92*light) << 8) | channel(pixel,0,light*(.42+.80*x));
            }
            Quad detected = engine.find(Scenes.W,Scenes.H,rgb,false);
            if (detected != null && detected.distance(sheet.answer) < .055) hits++;
            else if (detected != null) bad++;
        }
        System.out.println("Color casts: " + hits + "/30, wrong=" + bad + "; ink and originals preserved");
        check(hits >= 26 && bad <= 1, "Mixed lighting");
    }
}
