package com.chalkak.pdf;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.UUID;

import static com.chalkak.pdf.JpegPdfTest.check;

final class ForegroundChecks {
    static void run() throws Exception {
        Quad sheet = new Quad(.15f,.08f,.85f,.08f,.85f,.92f,.15f,.92f);
        Quad panel = new Quad(.15f,.08f,.85f,.08f,.85f,.56f,.15f,.56f);
        int width = 320;
        byte[] alpha = new byte[width*width];
        int[] rgb = new int[alpha.length];
        for (int y=0; y<width; y++) for (int x=0; x<width; x++) {
            boolean inside = x>=48 && x<272 && y>=26 && y<294;
            alpha[y*width+x] = (byte)(inside ? 255 : 0);
            rgb[y*width+x] = !inside ? 0xff9b8166 : y<179 ? 0xfff5f4ee : 0xff142a32;
        }
        PageMask page = new PageMask(alpha,width);
        check(page.fit(sheet) > .98 && page.fit(panel) < .60, "Soft overlap");
        PageBoundary votes = new PageBoundary(width,width,rgb);
        votes.add(new PaperCorners(panel,.92,.94));
        Quad matched = votes.withMask(page);
        check(matched!=null && matched.distance(sheet)<.04, "Inner picture selected instead of dark cover");
        Arrays.fill(alpha,(byte)255);
        check(new PageMask(alpha,width).strongest()==null, "Unbounded foreground");
        try (ForegroundSession model = new ForegroundSession(
                Files.readAllBytes(Paths.get(".local/dependencies/u2netp.onnx")))) {
            PageMask current = model.predict(width,width,rgb);
            check(current.fit(sheet) > .50, "Foreground model output");
            System.out.println("PASS foreground: native model, inner panel and blank guard");
        }

        OutlineTracker tracker = new OutlineTracker();
        check(tracker.update(sheet, 100) == sheet && tracker.confirmed(101)==null,"Unstable preview");
        check(tracker.atShutter(101) != null && tracker.atShutter(2000) == null, "Shutter hint age");
        tracker.update(sheet, 350);
        check(tracker.confirmed(360)!=null, "Stable preview");
        check(tracker.update(panel, 540).distance(sheet)<.001 && tracker.confirmed(550)==null,"One-frame jump");
        check(tracker.update(sheet, 700).distance(sheet)<.001, "Failed to recover stable edge");
        tracker.update(null, 800);
        check(tracker.tryMask() && tracker.confirmed(810)==null && tracker.atShutter(810)==null, "Missed frame reused for cropping");
        tracker.update(null, 1000);
        check(tracker.update(null,1200)==null,"Preview did not expire");
        tracker.update(sheet,1500);
        tracker.update(sheet,1800);
        check(tracker.confirmed(3400)==null && tracker.confirmed(200)==null,"Stale and clock rollback");
        Page uncertain = new Page(UUID.randomUUID().toString(),sheet,sheet,0,Page.Tone.PAPER,false,true);
        check(!ScanQuality.canKeep(uncertain), "Unverified page stored automatically");
        check(uncertain.rotate().review && !uncertain.crop(sheet).needsCheck(), "Review flag must follow manual crop");
        System.out.println("PASS preview stability, stale frames and review before auto-keep");
    }
}
