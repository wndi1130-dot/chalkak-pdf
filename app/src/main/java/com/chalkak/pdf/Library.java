package com.chalkak.pdf;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.AtomicFile;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import static android.provider.MediaStore.MediaColumns.*;

final class Library {
    static final String FOLDER = Environment.DIRECTORY_DOWNLOADS + "/찰칵 PDF/";
    private final ContentResolver resolver;
    private final Shelf shelf;
    private final AtomicFile journal;

    static final class Saved {
        final Uri uri;
        final String name;
        final int count;
        final long bytes;

        Saved(Uri uri, String name, int count, long bytes) {
            this.uri = uri;
            this.name = name;
            this.count = count;
            this.bytes = bytes;
        }
    }

    Library(ContentResolver resolver, Shelf shelf) {
        this.resolver = resolver;
        this.shelf = shelf;
        journal = new AtomicFile(new File(shelf.directory, "export"));
    }

    interface Progress { void page(int step); }

    private static String filename() {
        return new SimpleDateFormat("'스캔_'yyyyMMdd_HHmmss'.pdf'", Locale.ROOT).format(new Date());
    }

    private void remember(Uri uri, Draft draft) throws IOException {
        Shelf.atomic(journal, out -> {
            out.writeUTF(uri.toString());
            out.writeInt(draft.size());
            out.writeUTF(draft.revision());
        });
    }

    @SuppressWarnings("deprecation")
    private Cursor includingPending(Uri uri) {
        String[] fields = {IS_PENDING, DISPLAY_NAME, SIZE};
        if (Build.VERSION.SDK_INT >= 30) {
            Bundle args = new Bundle();
            args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
            return resolver.query(uri, fields, args, null);
        }
        return resolver.query(MediaStore.setIncludePending(uri), fields, null, null, null);
    }

    // A successful export remains recoverable until a visible Activity receives it.
    void acknowledge() { journal.delete(); }

    Saved recover() throws IOException {
        Uri uri;
        int count;
        String revision;
        try (DataInputStream in = new DataInputStream(journal.openRead())) {
            uri = Uri.parse(in.readUTF());
            count = in.readInt();
            revision = in.available() == 0 ? null : in.readUTF();
        } catch (FileNotFoundException e) {
            if (journal.getBaseFile().exists() || new File(shelf.directory, "export.bak").exists()) throw e;
            return null;
        } catch (EOFException | UTFDataFormatException e) {
            // A truncated journal can never become readable again. Drop it so save() is not blocked.
            journal.delete();
            return null;
        }
        if (!uri.toString().startsWith(MediaStore.Downloads.EXTERNAL_CONTENT_URI + "/")) {
            journal.delete();
            return null;
        }
        try (Cursor c = includingPending(uri)) {
            if (c == null) throw new IOException("Download folder unavailable");
            if (c.moveToFirst()) {
                if (c.getInt(0) == 0) return published(uri, c.getString(1), count, c.getLong(2), revision);
                // Only delete an unpublished row recorded by this app.
                if (resolver.delete(uri, IS_PENDING + "=1", null) != 1) {
                    // The row may have been removed, or published, since it was recorded.
                    try (Cursor again = includingPending(uri)) {
                        if (again == null) throw new IOException("Download folder unavailable");
                        if (again.moveToFirst()) {
                            if (again.getInt(0) == 0)
                                return published(uri, again.getString(1), count, again.getLong(2), revision);
                            throw new IOException("Pending export still busy");
                        }
                    }
                }
            }
        }
        journal.delete();
        return null;
    }

    // A published export is only resumed while the draft it was made from is still the live one.
    private Saved published(Uri uri, String name, int count, long bytes, String revision) throws IOException {
        if (!shelf.sameExport(revision)) {
            journal.delete();
            return null;
        }
        shelf.afterExport();
        return new Saved(uri, name, count, bytes);
    }

    Saved save(Draft draft, Progress progress) throws IOException {
        Saved previous = recover();
        if (previous != null) return previous;
        if (draft.size() == 0 || draft.size() > Draft.LIMIT) throw new IOException("Invalid PDF page count");
        ContentValues info = new ContentValues();
        String name = filename();
        info.put(DISPLAY_NAME, name);
        info.put(MIME_TYPE, "application/pdf");
        info.put(RELATIVE_PATH, FOLDER);
        info.put(IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, info);
        if (uri == null) throw new IOException("Cannot create PDF");
        boolean published = false;
        try {
            remember(uri, draft);
            try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "w")) {
                if (pfd == null) throw new IOException("Download not writable");
                try (FileOutputStream file = new ParcelFileDescriptor.AutoCloseOutputStream(pfd);
                        BufferedOutputStream stream = new BufferedOutputStream(file, 65536)) {
                    JpegPdf pdf = new JpegPdf(stream, draft.size());
                    int n = 0;
                    for (Page page : draft.pages) {
                        progress.page(++n);
                        Imaging.append(pdf, shelf.source(page), page);
                    }
                    pdf.finish();
                    file.getFD().sync();
                }
            }
            long bytes;
            try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
                if (pfd == null || (bytes = pfd.getStatSize()) <= 0) throw new IOException("Missing PDF");
                try (PdfRenderer pdf = new PdfRenderer(pfd)) {
                    if (pdf.getPageCount() != draft.size()) throw new IOException("Missing PDF pages");
                    for (int n = 0; n < draft.size(); n++) {
                        try (PdfRenderer.Page p = pdf.openPage(n)) {
                            if (p.getWidth() < 1 || p.getHeight() < 1) throw new IOException("Invalid PDF page");
                        }
                    }
                }
            }
            info.clear();
            info.put(IS_PENDING, 0);
            if (resolver.update(uri, info, null, null) != 1) throw new IOException("Cannot publish PDF");
            published = true;
            try (Cursor c = resolver.query(uri, new String[]{DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) name = c.getString(0);
            } catch (RuntimeException ignored) { /* Already visible. Keep the proposed label. */ }
            shelf.afterExport();
            return new Saved(uri, name, draft.size(), bytes);
        } finally {
            if (!published) {
                try {
                    if (resolver.delete(uri, IS_PENDING + "=1", null) == 1) journal.delete();
                } catch (RuntimeException ignored) { /* recover() retries before another export. */ }
            }
        }
    }

    Bitmap cover(Saved saved) throws IOException {
        try (ParcelFileDescriptor fd = resolver.openFileDescriptor(saved.uri, "r")) {
            if (fd == null) throw new IOException("Missing PDF");
            try (PdfRenderer pdf = new PdfRenderer(fd)) {
                if (pdf.getPageCount() < 1) throw new IOException("Empty PDF");
                try (PdfRenderer.Page page = pdf.openPage(0)) {
                    int width = page.getWidth(), height = page.getHeight();
                    if (width < 1 || height < 1) throw new IOException("Empty PDF page");
                    // A long receipt must not be rasterised at its full PDF size.
                    int[] size = PageResolution.fit(width, height, 1600, Runtime.getRuntime().maxMemory(), false);
                    Bitmap bitmap = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
                    bitmap.eraseColor(Color.WHITE);
                    Matrix matrix = new Matrix();
                    matrix.setScale((float) size[0] / width, (float) size[1] / height);
                    page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    return bitmap;
                }
            }
        }
    }

    Saved rename(Saved old, String label) throws IOException {
        String name = label.trim().replaceAll("(?i)\\.pdf$", "").trim();
        if (name.isEmpty() || name.startsWith(".") || name.endsWith(".") || name.length() > 72
                || name.matches("(?s).*[\\\\/:*?\"<>|\\p{Cntrl}].*")) throw new IOException("Invalid file name");
        ContentValues v = new ContentValues();
        v.put(DISPLAY_NAME, name + ".pdf");
        if (resolver.update(old.uri, v, null, null) != 1) throw new IOException("Cannot rename");
        try (Cursor c = resolver.query(old.uri, new String[]{DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
            else name += ".pdf";
        }
        return new Saved(old.uri, name, old.count, old.bytes);
    }
}
