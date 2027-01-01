package com.chalkak.pdf;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lossless import of our own image-only format. Any byte outside that format uses PdfRenderer. */
final class ScanJpeg {
    private static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final Pattern IMAGE = Pattern.compile("/Subtype /Image /Width ([0-9]{1,5}) /Height ([0-9]{1,5})"
            + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ([0-9]{1,8}) >>\nstream\n");

    static final class Part {
        private final long position;
        private final int length;
        Part(long position, int length) { this.position = position; this.length = length; }

        byte[] read(RandomAccessFile input) throws IOException {
            byte[] bytes = new byte[length];
            input.seek(position);
            input.readFully(bytes);
            return bytes;
        }
    }

    private ScanJpeg() {}

    private static final class Comparison extends OutputStream {
        private final byte[] buffer = new byte[16384];
        private final InputStream input;
        boolean same = true;

        Comparison(InputStream input) { this.input = input; }
        @Override public void write(int b) throws IOException {
            if (input.read() != (b & 255)) same = false;
        }
        @Override public void write(byte[] b, int offset, int count) throws IOException {
            while (count > 0 && same) {
                int n = input.read(buffer, 0, Math.min(buffer.length, count));
                if (n <= 0) { same = false; return; }
                for (int i = 0; i < n; i++) {
                    if (b[offset+i] != buffer[i]) { same = false; return; }
                }
                offset += n;
                count -= n;
            }
        }
    }

    // A valid JPEG alone is insufficient. Re-emit the entire document and compare every byte,
    // including page transforms, overlays, cross-reference positions and the end of the file.
    static Part[] identify(File file, int pages, Runnable checkpoint) throws IOException {
        if (pages < 1 || pages > Draft.LIMIT) return null;
        try (RandomAccessFile source = new RandomAccessFile(file, "r");
             InputStream reader = new BufferedInputStream(new FileInputStream(file))) {
            Comparison compare = new Comparison(reader);
            JpegPdf expected = new JpegPdf(compare, pages);
            if (!compare.same) return null;
            Part[] parts = new Part[pages];
            byte[] header = new byte[2048];
            for (int i = 0; i < pages; i++) {
                checkpoint.run();
                long start = source.getFilePointer();
                int n = (int)Math.min(header.length, source.length()-start);
                source.readFully(header, 0, n);
                Matcher match = IMAGE.matcher(new String(header, 0, n, StandardCharsets.ISO_8859_1));
                if (!match.find()) return null;
                long pos = start + match.end();
                int length = Integer.parseInt(match.group(3));
                if (length < 4 || length > MAX_BYTES || pos + length > source.length()) return null;
                parts[i] = new Part(pos,length);
                byte[] bytes = parts[i].read(source);
                int[] size = size(bytes);
                if (size == null || size[0] != Integer.parseInt(match.group(1))
                        || size[1] != Integer.parseInt(match.group(2))) return null;
                expected.add(bytes, size[0], size[1]);
                if (!compare.same) return null;
            }
            expected.finish();
            return compare.same && reader.read() == -1 ? parts : null;
        }
    }

    private static int word(byte[] data, int i) {
        return ((data[i] & 255) << 8) | (data[i + 1] & 255);
    }

    private static boolean marker(byte[] data, int offset, String name) {
        for (int i=0; i<name.length(); i++) if (data[offset + i] != name.charAt(i)) return false;
        return true;
    }

    // Accept a single baseline RGB scan. EXIF, comments, other attachments and trailing bytes
    // always go through the normal decoder, never through the lossless path.
    static int[] size(byte[] data) {
        if (data.length < 4 || data.length > MAX_BYTES || word(data,0) != 0xffd8) return null;
        int w = 0, h = 0;
        for (int i=2; i+4<=data.length;) {
            int code=word(data,i), n=word(data,i+2), end=i+2+n;
            if (n<2 || end>data.length) return null;
            if (code==0xffc0) {
                if (n!=17 || w!=0 || data[i+4]!=8 || data[i+9]!=3) return null;
                w=word(data,i+7);
                h=word(data,i+5);
                if (w<1 || h<1 || Math.max(w,h)>PageResolution.EXPORT || (long)w*h>9_000_000L) return null;
            } else if (code==0xffe0) {
                if (n!=16 || !marker(data,i+4,"JFIF\0") || word(data,i+16)!=0) return null;
            } else if (code==0xffe2) {
                if (n<148 || n>4096 || !marker(data,i+4,"ICC_PROFILE\0") || word(data,i+16)!=257
                        || !marker(data,i+34,"RGB ") || !marker(data,i+54,"acsp")) return null;
            } else if (code==0xffda) {
                if (w==0 || n!=12 || data[i+4]!=3) return null;
                for (int at=end; at<data.length-1; at++) {
                    if (data[at]!=-1) continue;
                    int next=data[++at]&255;
                    if (next==0 || (next>=208 && next<=215)) continue;
                    return next==217 && at==data.length-1 && at>end+1 ? new int[]{w,h} : null;
                }
                return null;
            } else if (code!=0xffdb && code!=0xffc4 && code!=0xffdd) return null;
            i=end;
        }
        return null;
    }

    static boolean appendOriginal(JpegPdf pdf, File source, Page page) throws IOException {
        if (page.tone != Page.Tone.COLOR || page.turns != 0 || !Quad.FULL.equals(page.detected)
                || !Quad.FULL.equals(page.crop) || source.length() > MAX_BYTES) return false;
        try (RandomAccessFile input = new RandomAccessFile(source, "r")) {
            long length = input.length();
            if (length < 4 || length > MAX_BYTES) return false;
            byte[] bytes = new Part(0, (int) length).read(input);
            int[] size = size(bytes);
            if (size == null) return false;
            pdf.add(bytes, size[0], size[1]);
            return true;
        }
    }
}
