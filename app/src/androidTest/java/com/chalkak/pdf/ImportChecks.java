package com.chalkak.pdf;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.chalkak.pdf.DeviceChecks.check;

final class ImportChecks {
    static void run(DeviceChecks test) throws Exception {
        Context ctx = test.getTargetContext();
        Shelf archive = new Shelf(ctx, new File(ctx.getNoBackupFilesDir(), "import-checks")).archive();
        archive.clear();
        try {
            byte[] photo = DeviceChecks.fixture(1);
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            JpegPdf pdf = new JpegPdf(stream, 2);
            pdf.add(photo, 1500, 2000);
            pdf.add(DeviceChecks.fixture(2), 1500, 2000);
            pdf.finish();
            byte[] doc = stream.toByteArray();
            IncomingPages.Source picture = () -> new ByteArrayInputStream(photo);
            IncomingPages.Source document = () -> new ByteArrayInputStream(doc);
            List<IncomingPages.Source> sources = new ArrayList<>();
            sources.add(picture);
            sources.add(document);
            for (int i = 0; i < 17; i++) sources.add(picture);
            AtomicInteger progress = new AtomicInteger();
            IncomingPages importer = new IncomingPages(ctx, new CancellationSignal(), progress::set);
            IncomingPages.Imported added = importer.fromStreams(sources, archive);
            check(progress.get() == 20 && added.added == 20 && added.hasPdf, "Import count");
            Draft saved = archive.read();
            check(saved.size() == 20 && saved.current().detected != null, "Image detection");
            check(Quad.FULL.equals(saved.pages.get(1).crop) && Quad.FULL.equals(saved.pages.get(2).crop)
                    && saved.pages.get(1).tone == Page.Tone.COLOR, "PDF was trimmed or recolored");
            String revision = saved.revision();
            Page first = saved.pages.get(1), second = saved.pages.get(2);
            check(java.util.Arrays.equals(photo, java.nio.file.Files.readAllBytes(archive.source(first).toPath())),
                    "Reimport recompressed the JPEG");
            ByteArrayOutputStream exact = new ByteArrayOutputStream();
            JpegPdf again = new JpegPdf(exact,2);
            Imaging.append(again, archive.source(first), first);
            Imaging.append(again, archive.source(second), second);
            again.finish();
            check(java.util.Arrays.equals(exact.toByteArray(), doc), "Round trip changed canonical scans");
            Draft clean = new Draft(java.util.Arrays.asList(second,first),0).cleanCopy();
            Page ready = clean.current().rotate();
            android.graphics.Bitmap preview = Imaging.render(archive.source(ready), ready, 960);
            try {
                check(preview.getWidth() > preview.getHeight() && preview.getWidth() <= 960,
                        "Cleanup ignored rotation");
                int dark = 0;
                for (int pixel : Imaging.pixels(preview)) if (PaperTone.gray(pixel) < 125) dark++;
                check(dark > 300, "Blank clean preview");
            } finally { preview.recycle(); }
            ByteArrayOutputStream cleaned = new ByteArrayOutputStream();
            JpegPdf processed = new JpegPdf(cleaned,2);
            for (Page page : clean.pages) Imaging.append(processed, archive.source(page), page);
            processed.finish();
            check(cleaned.size() > 10000 && !java.util.Arrays.equals(cleaned.toByteArray(),doc)
                    && archive.read().revision().equals(revision), "Clean export mutated archive or skipped render");
            test.note("Lossless JPEG/PDF round trip and independent cleanup copy, original archive intact");
            sources.clear();
            sources.add(picture);
            sources.add(() -> new ByteArrayInputStream(new byte[]{0, 5}));
            boolean failed = false;
            try { new IncomingPages(ctx, new CancellationSignal(), ignored -> {}).fromStreams(sources, archive); }
            catch (IOException e) { failed = true; }
            check(failed && revision.equals(archive.read().revision()), "Malformed import changed archive");
            CancellationSignal signal = new CancellationSignal();
            signal.cancel();
            boolean canceled = false;
            try { new IncomingPages(ctx, signal, ignored -> {}).fromStreams(sources, archive); }
            catch (OperationCanceledException e) { canceled = true; }
            check(canceled && revision.equals(archive.read().revision()), "Canceled import changed archive");
            android.graphics.Bitmap longStrip = android.graphics.Bitmap.createBitmap(30, 1800,
                    android.graphics.Bitmap.Config.ARGB_8888);
            longStrip.eraseColor(android.graphics.Color.WHITE);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            check(longStrip.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bytes), "Tall input");
            longStrip.recycle();
            IncomingPages tall = new IncomingPages(ctx, new CancellationSignal(), ignored -> {});
            IncomingPages.Imported receipt = tall.fromStreams(java.util.Collections.singletonList(
                    () -> new ByteArrayInputStream(bytes.toByteArray())), archive);
            check(receipt.archive.size() == 21 && receipt.archive.pages.get(20).crop.equals(Quad.FULL),
                    "Very long image should stay intact");
            test.note("20 pages imported; PDF bounds preserved; malformed and canceled batches rolled back; long receipt intact");
        } finally { archive.clear(); }
    }
}
