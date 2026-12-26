package com.chalkak.pdf;

import android.content.Context;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

import static com.chalkak.pdf.DeviceChecks.check;

final class ArchiveChecks {
    static void run(DeviceChecks test) throws Exception {
        Context ctx = test.getTargetContext();
        File dir = new File(ctx.getNoBackupFilesDir(), "archive-checks");
        Shelf work = new Shelf(ctx, dir), store = work.archive();
        Library lib = new Library(ctx.getContentResolver(), store);
        Uri published = null;
        try {
            work.clear();
            store.clear();
            lib.acknowledge();
            for (int i = 0; i < 3; i++) {
                Draft live = work.capture(Draft.EMPTY, false, DeviceChecks.fixture(i + 1));
                check(PaperFinder.ready(), "Bundled ONNX runtime unavailable");
                if (i == 2) {
                    live = live.replace(live.current().rotate());
                    work.save(live);
                }
                Draft gallery = store.store(live, work);
                check(gallery.size() == i+1 && work.read().size() == 0, "Commit and clear");
                check(store.store(live, work).size() == i+1, "Repeated commit");
            }
            Draft archive = new Shelf(ctx, dir).archive().read();
            check(archive.size() == 3 && archive.pages.get(2).turns == 1, "Cold restart");
            Quad vicinity = new Quad(.065f,.08f,.93f,.09f,.93f,.945f,.07f,.945f);
            Quad refound = Imaging.search(ctx, store.source(archive.pages.get(0)), vicinity);
            check(PaperFinder.foregroundReady(), "Native foreground session");
            check(refound != null && refound.distance(DeviceChecks.PAPER) < .04, "Search area remap");
            Page previous = archive.current().tone(Page.Tone.MONO);
            store.save(archive.replace(previous.wholeOrPrevious()));
            Page retained = store.read().current();
            check(retained.priorCrop != null && retained.crop.equals(Quad.FULL), "Lost original toggle");
            Page restored = retained.wholeOrPrevious();
            check(restored.crop.equals(previous.crop) && restored.tone == previous.tone, "Custom crop not restored");
            store.save(archive);
            byte[][] originals = new byte[3][];
            for (int i = 0; i < 3; i++) originals[i] = Files.readAllBytes(store.source(archive.pages.get(i)).toPath());
            // Recreate a crash after the archive index was committed but before clearing the working index.
            Page duplicate = archive.pages.get(1);
            Files.write(work.source(duplicate).toPath(), originals[1]);
            work.save(Draft.EMPTY.add(duplicate));
            check(work.restoreWorking(archive).size() == 0 && store.read().size() == 3, "Duplicate recovery");
            Selection selection = new Selection();
            selection.toggle(archive.pages.get(2));
            selection.toggle(archive.pages.get(0));
            selection.setTapOrder(true);
            Draft selected = selection.chosen(archive);
            boolean failed = false;
            try { lib.save(selected, i -> { if (i == 2) throw new IllegalStateException("injected"); }); }
            catch (IllegalStateException e) { failed = "injected".equals(e.getMessage()); }
            check(failed && store.read().size() == 3, "Failed export lost original");
            Library.Saved completed = lib.save(selected, i -> {});
            published = completed.uri;
            try (ParcelFileDescriptor f = ctx.getContentResolver().openFileDescriptor(published, "r");
                    PdfRenderer pdf = new PdfRenderer(f)) {
                check(pdf.getPageCount() == 2, "Wrong selection count");
                for (int i = 0; i < 2; i++) {
                    try (PdfRenderer.Page page = pdf.openPage(i)) {
                        check((page.getWidth() > page.getHeight()) == (i == 0), "Wrong output order");
                    }
                }
            }
            Shelf imported = new Shelf(ctx, new File(ctx.getCacheDir(), "uri-checks")).archive();
            imported.clear();
            try {
                IncomingPages picker = new IncomingPages(ctx, new android.os.CancellationSignal(), ignored -> {});
                IncomingPages.Imported viaUri = picker.read(java.util.Collections.singletonList(published), imported);
                check(viaUri.added == 2 && viaUri.hasPdf && imported.read().size() == 2, "Content URI import");
            } finally { imported.clear(); }
            Library.Saved replay = lib.recover();
            check(replay != null && published.equals(replay.uri), "Export replay did not resume");
            lib.acknowledge();
            check(store.read().size() == 3, "Export removed stored pages");
            for (int i = 0; i < 3; i++)
                check(Arrays.equals(originals[i], Files.readAllBytes(store.source(archive.pages.get(i)).toPath())),
                        "Archived JPEG modified");
            Draft remaining = selection.remaining(archive);
            store.save(remaining);
            store.prune(remaining);
            check(store.read().size() == 1 && store.source(duplicate).isFile(), "Wrong archive deletion");
            test.note("3 stored pages; interrupted keep and export; 3 then 1 in one PDF; originals unchanged");
        } finally {
            if (published != null) ctx.getContentResolver().delete(published, null, null);
            lib.acknowledge();
            store.clear();
            work.clear();
        }
    }
}
