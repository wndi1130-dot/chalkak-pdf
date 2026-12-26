package com.chalkak.pdf;

import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Random;
import static com.chalkak.pdf.JpegPdfTest.check;

final class NeuralTest {
    static void run() throws Exception {
        java.awt.image.BufferedImage sheet = new java.awt.image.BufferedImage(1280, 960, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D canvas = sheet.createGraphics();
        canvas.setColor(new java.awt.Color(73, 66, 59));
        canvas.fillRect(0, 0, 1280, 960);
        canvas.translate(640, 480);
        canvas.rotate(-Math.PI / 2 + 0.06);
        canvas.setColor(java.awt.Color.WHITE);
        canvas.fillRect(-320, -440, 640, 880);
        canvas.setColor(new java.awt.Color(23, 63, 75));
        canvas.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 42));
        canvas.drawString("Test sheet", -257, -330);
        for (int y = -240; y < 350; y += 48) canvas.fillRect(-250, y, 460 - Math.abs(y % 135), 6);
        canvas.dispose();
        javax.imageio.ImageIO.write(sheet, "png", Paths.get("out/camera-fixture.png").toFile());
        int side = 32;
        float[] heat = new float[4 * side * side];
        int[] points = {3,4, 28,5, 29,27, 4,28};
        for (int i = 0; i < 4; i++) {
            int center = (i * side + points[2*i+1]) * side + points[2*i];
            heat[center] = 0.93f;
            heat[center-1] = heat[center+1] = 0.65f;
        }
        FloatBuffer map = FloatBuffer.wrap(heat);
        PaperCorners result = PaperCorners.decode(map, side, side);
        check(result != null && Math.abs(result.quad.x(0) - 3.5 / side) < 0.0001, "Corner centers");
        java.util.Arrays.fill(heat, 0, side * side, 0);
        check(PaperCorners.decode(map, side, side) == null, "Missing corner");
        heat[0] = Float.NaN;
        check(PaperCorners.decode(map, side, side) == null, "Nonfinite model output");
        int[] blank = new int[200 * 260];
        check(Detector.combine(200, 260, blank, result) == null, "Invented blank outline");
        try (CornerSession engine = new CornerSession(Files.readAllBytes(Paths.get(".local/dependencies/corners.onnx")))) {
            Random rng = new Random(7401);
            int network = 0, correct = 0;
            for (int i = 0; i < 18; i++) {
                Scenes view = new Scenes(rng, i % 6, false);
                PaperCorners learned = engine.predict(Scenes.W, Scenes.H, view.pixels);
                if (learned != null) network++;
                Quad chosen = Detector.combine(Scenes.W, Scenes.H, view.pixels, learned);
                if (chosen != null && chosen.distance(view.answer) < 0.035) correct++;
            }
            System.out.println("Model-only proposals " + network + "/18; fused accurate " + correct + "/18");
            check(network > 0 && correct >= 16, "Model or fusion regression");
            occlusions(engine);
            IlluminationTest.run(engine);
        }
        System.out.println("PASS heatmaps, blank rejection, desktop ONNX inference and fusion");
    }

    private static void occlusions(CornerSession engine) throws Exception {
        int width = 288, height = 384;
        Quad paper = new Quad(.12f,.15f, .84f,.10f, .88f,.88f, .17f,.91f);
        int baseline = 0, combined = 0, unsafe = 0;
        for (int trial = 0; trial < 12; trial++) {
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height,
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = image.createGraphics();
            g.setColor(new java.awt.Color(47,36,26));
            g.fillRect(0, 0, width, height);
            g.setColor(new java.awt.Color(240,239,234));
            java.awt.Polygon sheet = new java.awt.Polygon();
            for (int i = 0; i < 4; i++) sheet.addPoint(Math.round(paper.x(i)*width), Math.round(paper.y(i)*height));
            g.fillPolygon(sheet);
            g.setClip(sheet);
            g.setColor(new java.awt.Color(45,44,42));
            for (int row = 0; row < 17; row++) {
                int y = 85 + row*13;
                g.drawLine(72,y,213-row%4*12,y-6);
            }
            g.setPaint(new java.awt.GradientPaint(118,142, new java.awt.Color(6,4,0,0),
                    165,195, new java.awt.Color(18,13,10,100 + 20 * (trial%4))));
            g.fillRect(0, 0, width, height);
            g.setClip(null);
            g.setColor(new java.awt.Color(150, 109, 78));
            g.fillOval(-37, 180+trial*4, 102, 54 + trial%3*8);
            g.dispose();
            int[] rgb = image.getRGB(0,0,width,height,null,0,width);
            double light = 1 - (trial / 4) * 0.16;
            for (int i = 0; i < rgb.length; i++) {
                int v = rgb[i];
                rgb[i] = ((int) (((v >> 16)&255)*light) << 16) | ((int) (((v >> 8)&255)*light) << 8)
                        | (int) ((v&255)*light);
            }
            Quad simple = Detector.find(width,height,rgb);
            Quad match = engine.find(width,height,rgb,false);
            if (simple != null && simple.distance(paper) < .055) baseline++;
            if (match != null && match.distance(paper) < .055) combined++;
            else if (match != null) unsafe++;
        }
        System.out.println("Obstructed sheets: edges=" + baseline + "/12, fused=" + combined
                + "/12, wrong=" + unsafe);
        check(combined >= 10 && combined >= baseline && unsafe == 0, "Obstructed sheet regression");
    }
}
