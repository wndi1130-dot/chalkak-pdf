package com.chalkak.pdf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;

import java.io.*;
import java.util.ArrayList;
import java.util.List;

/** User-selected images and PDFs only. A failed batch cannot replace existing archive entries. */
final class IncomingPages {
    private static final long MAX_FILE_BYTES = 160L * 1024 * 1024;
    private final Context context;
    private final CancellationSignal stop;
    private final Shelf scratch;
    private final List<Page> pages = new ArrayList<>();
    private final Library.Progress progress;
    private boolean includesPdf;

    IncomingPages(Context context, CancellationSignal signal, Library.Progress progress) {
        this.context = context;
        this.stop = signal;
        this.progress = progress;
        this.scratch = new Shelf(context, new File(context.getCacheDir(), "import-batch"));
    }

    static void clearInterrupted(Context context) {
        File dir = new File(context.getCacheDir(), "import-batch");
        if (!dir.isDirectory()) return;
        new File(dir, "source.tmp").delete();
        try { new Shelf(dir).clear(); } catch (IOException ignored) { /* The OS can evict this cache. */ }
    }

    static final class Imported {
        final Draft archive;
        final int added;
        final boolean hasPdf;

        Imported(Draft archive, int added, boolean hasPdf) {
            this.archive = archive;
            this.added = added;
            this.hasPdf = hasPdf;
        }
    }

    interface Source { InputStream open() throws IOException; }

    Imported read(List<Uri> uris, Shelf archive) throws IOException {
        List<Source> items = new ArrayList<>();
        for (Uri uri : uris) {
            if (!"content".equals(uri.getScheme())) throw new IOException("Unsupported input");
            items.add(() -> {
                ParcelFileDescriptor file = context.getContentResolver().openFileDescriptor(uri, "r", stop);
                if (file == null) throw new IOException("File unavailable");
                return new ParcelFileDescriptor.AutoCloseInputStream(file);
            });
        }
        return fromStreams(items, archive);
    }

    Imported fromStreams(List<Source> items, Shelf archive) throws IOException {
        if (items.isEmpty() || items.size() > Draft.LIMIT) throw new IOException("Invalid selection size");
        if (!scratch.directory.isDirectory() && !scratch.directory.mkdirs()) throw new IOException("Unavailable cache");
        scratch.clear();
        File temp = new File(scratch.directory, "source.tmp");
        try {
            for (Source item : items) {
                stop.throwIfCanceled();
                try (InputStream input = item.open(); OutputStream output = new BufferedOutputStream(new FileOutputStream(temp))) {
                    byte[] buffer = new byte[65536];
                    long total = 0;
                    for (int n; (n = input.read(buffer)) != -1;) {
                        stop.throwIfCanceled();
                        total += n;
                        if (total > MAX_FILE_BYTES) throw new IOException("Input too large");
                        output.write(buffer, 0, n);
                    }
                }
                boolean pdf;
                try (DataInputStream header = new DataInputStream(new FileInputStream(temp))) {
                    pdf = header.readInt() == 0x25504446;
                }
                if (pdf) appendPdf(temp);
                else {
                    if (pages.size() >= Draft.LIMIT) throw new IOException("Too many pages");
                    append(Imaging.load(temp, PageResolution.EXPORT), false);
                }
            }
            stop.throwIfCanceled();
            Draft batch = new Draft(pages, 0);
            scratch.save(batch);
            Draft kept = archive.store(batch, scratch);
            return new Imported(kept, batch.size(), includesPdf);
        } finally {
            temp.delete();
            scratch.prune(Draft.EMPTY);
        }
    }

    private void appendPdf(File temp) throws IOException {
        includesPdf = true;
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY);
                PdfRenderer renderer = new PdfRenderer(fd)) {
            if (renderer.getPageCount() < 1 || pages.size() + renderer.getPageCount() > Draft.LIMIT)
                throw new IOException("Invalid page count");
            ScanJpeg.Part[] scans = ScanJpeg.identify(temp, renderer.getPageCount(), stop::throwIfCanceled);
            if (scans != null) {
                try (RandomAccessFile source = new RandomAccessFile(temp, "r")) {
                    for (ScanJpeg.Part part : scans) {
                        stop.throwIfCanceled();
                        byte[] bytes = part.read(source);
                        // Verify decodability before touching the archive. A failed batch keeps the
                        // previous archive and its selection just like the normal renderer path.
                        ImageDecoder.Source image = ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes));
                        Bitmap check = ImageDecoder.decodeBitmap(image, (decoder, info, src) -> {
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                            decoder.setTargetSampleSize(8);
                        });
                        check.recycle();
                        stop.throwIfCanceled();
                        pages.add(scratch.fromPdf(bytes));
                        progress.page(pages.size());
                    }
                }
                return;
            }
            for (int page = 0; page < renderer.getPageCount(); page++) {
                stop.throwIfCanceled();
                try (PdfRenderer.Page source = renderer.openPage(page)) {
                    int w = source.getWidth(), h = source.getHeight();
                    if (w < 1 || h < 1) throw new IOException("Empty PDF page");
                    int[] target = PageResolution.fit(w, h, PageResolution.EXPORT, Runtime.getRuntime().maxMemory(), true);
                    Bitmap pixels = Bitmap.createBitmap(target[0], target[1], Bitmap.Config.ARGB_8888);
                    try {
                        pixels.eraseColor(Color.WHITE);
                        source.render(pixels, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        append(pixels, true);
                    } finally { if (!pixels.isRecycled()) pixels.recycle(); }
                }
            }
        }
    }

    private void append(Bitmap pixels, boolean pdf) throws IOException {
        Bitmap opaque = pixels;
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        try {
            if (pages.size() >= Draft.LIMIT) throw new IOException("Too many pages");
            stop.throwIfCanceled();
            if (!pdf && pixels.hasAlpha()) {
                opaque = Bitmap.createBitmap(pixels.getWidth(), pixels.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(opaque);
                canvas.drawColor(Color.WHITE);
                canvas.drawBitmap(pixels, 0, 0, null);
            }
            if (!opaque.compress(Bitmap.CompressFormat.JPEG, 96, encoded)) throw new IOException("JPEG encode failed");
        } finally {
            if (opaque != pixels) opaque.recycle();
            pixels.recycle();
        }
        stop.throwIfCanceled();
        Page page = pdf ? scratch.fromPdf(encoded.toByteArray()) : scratch.prepare(encoded.toByteArray());
        pages.add(page);
        progress.page(pages.size());
    }
}
