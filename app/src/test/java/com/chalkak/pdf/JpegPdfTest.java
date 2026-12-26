package com.chalkak.pdf;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Locale;
import javax.imageio.ImageIO;

final class JpegPdfTest {
    private interface IO { void run() throws IOException; }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expectFailure(IO action) throws IOException {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Failure was ignored");
    }

    private static byte[] sheet(int w, int h, String label) throws IOException {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setColor(new Color(24, 54, 78));
        g.fillRect(20, 20, w - 40, 36);
        g.setColor(Color.WHITE);
        g.drawString(label, 30, 43);
        g.setColor(Color.DARK_GRAY);
        for (int y = 75; y < h - 20; y += 20) g.drawString("Printed line " + y, 20, y);
        g.dispose();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        check(ImageIO.write(image, "jpg", output), "JPEG encoder missing");
        return output.toByteArray();
    }

    static void run() throws Exception {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            byte[] first = sheet(320, 200, "Landscape");
            byte[] second = sheet(200, 300, "Portrait");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            JpegPdf pdf = new JpegPdf(output, 2);
            pdf.add(first, 320, 200);
            expectFailure(pdf::finish);
            expectFailure(() -> pdf.add(new byte[0], 10, 10));
            pdf.add(second, 200, 300);
            expectFailure(() -> pdf.add(second, 200, 300));
            pdf.finish();
            expectFailure(pdf::finish);
            byte[] data = output.toByteArray();
            String s = new String(data, StandardCharsets.ISO_8859_1);
            check(s.startsWith("%PDF-1.4") && s.endsWith("%%EOF\n"), "Header/trailer");
            check(s.contains("/Count 2") && s.contains("[0 0 842 595]") && s.contains("[0 0 595 842]"), "Boxes");
            check(s.contains("842.0000 0 0") && s.contains("842.0000 "), "Locale");
            for (byte[] jpg : new byte[][]{first, second})
                check(s.contains("/Length " + jpg.length + " >>\nstream\n"
                        + new String(jpg, StandardCharsets.ISO_8859_1) + "\nendstream"), "JPEG changed");
            int start = Integer.parseInt(s.substring(s.lastIndexOf("startxref\n") + 10).split("\n")[0]);
            String[] rows = s.substring(start).split("\n");
            check(rows[0].equals("xref") && rows[1].equals("0 9"), "xref size");
            for (int i = 1; i < 9; i++) {
                int offset = Integer.parseInt(rows[i + 2].substring(0, 10));
                check(s.startsWith(i + " 0 obj\n", offset), "offset " + i);
            }
            expectFailure(() -> {
                JpegPdf broken = new JpegPdf(new OutputStream() {
                    int left = 600;
                    @Override public void write(int b) throws IOException {
                        if (--left == 0) throw new IOException("Storage full");
                    }
                }, 1);
                broken.add(second, 200, 300);
            });
            ByteArrayOutputStream longPage = new ByteArrayOutputStream();
            JpegPdf receipt = new JpegPdf(longPage, 1);
            receipt.add(sheet(180, 1200, "Receipt"), 180, 1200);
            receipt.finish();
            check(longPage.toString("ISO-8859-1").contains("/MediaBox [0 0 360 2400]"), "Receipt paper size");
            check(!Detector.supported(22, 560, new int[22 * 560]), "Extreme ratio should skip detection");
            Files.createDirectories(Paths.get("out"));
            Files.write(Paths.get("out/desktop-test.pdf"), data);
            System.out.println("PASS PDF: 2 orientations, 8 xref entries, JPEG integrity, locale, 5 errors");
        } finally { Locale.setDefault(saved); }
    }
}
