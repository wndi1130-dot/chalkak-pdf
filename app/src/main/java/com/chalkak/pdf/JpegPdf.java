package com.chalkak.pdf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** One JPEG at a time. Only object offsets survive the current page. */
final class JpegPdf {
    private final OutputStream out;
    private final int count;
    private final long[] offsets;
    private int pages;
    private long position;
    private boolean closed;

    JpegPdf(OutputStream out, int count) throws IOException {
        if (count < 1 || count > 1000) throw new IllegalArgumentException("Invalid page count");
        this.out = out;
        this.count = count;
        offsets = new long[3 + count * 3];
        ascii("%PDF-1.4\n%");
        bytes(new byte[] {(byte) 0xe2, (byte) 0xe3, (byte) 0xcf, (byte) 0xd3, 10});
        begin(1);
        ascii("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        begin(2);
        ascii("<< /Type /Pages /Count " + count + " /Kids [");
        for (int i = 0; i < count; i++) ascii((3 + 3 * i) + " 0 R ");
        ascii("] >>\nendobj\n");
    }

    void add(byte[] jpeg, int width, int height) throws IOException {
        if (closed || pages >= count) throw new IOException("No more pages expected");
        if (width < 1 || height < 1 || jpeg.length < 4 || jpeg[0] != -1 || jpeg[1] != -40
                || jpeg[jpeg.length - 2] != -1 || jpeg[jpeg.length - 1] != -39)
            throw new IOException("Missing JPEG data");
        int pw = width > height ? 842 : 595, ph = width > height ? 595 : 842;
        double ratio = Math.max(width, height) / (double) Math.min(width, height);
        if (ratio > 2.15) {
            // Keep long receipts readable in fit-to-width viewers. Respect the PDF 1.4 page limit.
            int longer = (int) Math.min(14400, Math.round(360 * ratio));
            int shorter = Math.max(1, (int) Math.round(longer / ratio));
            pw = width > height ? longer : shorter;
            ph = width > height ? shorter : longer;
        }
        double scale = Math.min((double) pw / width, (double) ph / height);
        double w = scale * width, h = scale * height;
        int page = 3 + 3 * pages;
        begin(page);
        ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + pw + " " + ph
                + "] /Resources << /XObject << /Im " + (page + 2)
                + " 0 R >> >> /Contents " + (page + 1) + " 0 R >>\nendobj\n");
        begin(page + 1);
        String content = String.format(Locale.ROOT, "q\n%.4f 0 0 %.4f %.4f %.4f cm\n/Im Do\nQ",
                w, h, (pw - w) / 2, (ph - h) / 2);
        ascii("<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream\nendobj\n");
        begin(page + 2);
        ascii("<< /Type /XObject /Subtype /Image /Width " + width + " /Height " + height
                + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length "
                + jpeg.length + " >>\nstream\n");
        bytes(jpeg);
        ascii("\nendstream\nendobj\n");
        pages++;
    }

    void finish() throws IOException {
        if (closed || pages != count) throw new IOException("Incomplete or closed PDF");
        closed = true;
        long xref = position;
        ascii("xref\n0 " + offsets.length + "\n0000000000 65535 f \n");
        byte[] row = "0000000000 00000 n \n".getBytes(StandardCharsets.US_ASCII);
        for (int i = 1; i < offsets.length; i++) {
            long value = offsets[i];
            for (int digit = 9; digit >= 0; digit--) {
                row[digit] = (byte) ('0' + value % 10);
                value /= 10;
            }
            bytes(row);
        }
        ascii("trailer\n<< /Size " + offsets.length + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n");
        out.flush();
    }

    private void begin(int id) throws IOException {
        offsets[id] = position;
        ascii(id + " 0 obj\n");
    }

    private void ascii(String value) throws IOException { bytes(value.getBytes(StandardCharsets.US_ASCII)); }

    private void bytes(byte[] data) throws IOException {
        if (position + data.length > 9_999_999_999L) throw new IOException("PDF offset too large");
        out.write(data);
        position += data.length;
    }
}
