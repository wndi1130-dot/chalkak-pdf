package com.chalkak.pdf;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Optional, local evaluation. Reads official archives, writes only aggregate numbers to stdout. */
public final class PublicBenchmark {
    private static final int SIDE = 384;
    private record Frame(String path, byte[] bytes) {}
    private record Photo(int w, int h, int[] rgb) {}
    private interface Truth { boolean contains(int pixel, double x, double y); }

    private static final class Stats {
        int count, pass, manual, cut, warnings, extra, unflagged;

        void report(String name, int expected) {
            if (count != expected) throw new AssertionError("Unrecognized dataset: " + count);
            System.out.printf(Locale.ROOT, "%s: n=%d pass=%d manual=%d cut=%d review=%d extra=%d unflagged=%d%n",
                    name, count, pass, manual, cut, warnings, extra, unflagged);
        }
    }

    private final CornerSession corners;
    private final ForegroundSession region;

    private PublicBenchmark(CornerSession corners, ForegroundSession region) {
        this.corners = corners;
        this.region = region;
    }

    private static Photo read(InputStream source) throws IOException {
        try (MemoryCacheImageInputStream stream = new MemoryCacheImageInputStream(source)) {
            ImageReader reader = ImageIO.getImageReaders(stream).next();
            try {
                reader.setInput(stream, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                double scale = Math.min(1, SIDE / (double) Math.max(w, h));
                int width = (int) Math.round(w*scale), height = (int) Math.round(h*scale);
                ImageReadParam options = reader.getDefaultReadParam();
                int step = Math.max(1, Math.max(w, h)/768);
                options.setSourceSubsampling(step, step, 0, 0);
                BufferedImage full = reader.read(0, options);
                BufferedImage small = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = small.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(full, 0, 0, width, height, null);
                g.dispose();
                return new Photo(width, height, small.getRGB(0, 0, width, height, null, 0, width));
            } finally { reader.dispose(); }
        }
    }

    private static boolean inside(float[] p, double x, double y) {
        for (int i = 0; i < 8; i += 2) {
            int j = (i+2)%8;
            if ((p[j]-p[i])*(y-p[i+1]) - (p[j+1]-p[i+1])*(x-p[i]) < 0) return false;
        }
        return true;
    }

    private void score(Photo photo, Truth reference, Stats stats) throws Exception {
        int w = photo.w, h = photo.h;
        PageBoundary evidence = corners.candidates(w,h,photo.rgb,false);
        PageMask mask = null;
        if (evidence.wantsForeground()) {
            mask = region.predict(w,h,photo.rgb);
            stats.extra++;
        }
        Quad selected = mask == null ? evidence.best() : evidence.withMask(mask);
        stats.count++;
        if (selected == null) { stats.manual++; return; }
        boolean warning = evidence.reviewSuggested(selected, mask);
        if (warning) stats.warnings++;
        float[] p = selected.coordinates();
        int common = 0, expected = 0, predicted = 0;
        for (int i = 0; i < w*h; i += 3) {
            double x = (i % w+.5)/w, y = (i / w+.5)/h;
            boolean sheet = reference.contains(i,x,y), proposed = inside(p,x,y);
            if (sheet) expected++;
            if (proposed) predicted++;
            if (sheet && proposed) common++;
        }
        double iou = common / (double) Math.max(1, expected + predicted - common);
        double recall = common / (double) Math.max(1, expected);
        if (iou >= .90 && recall >= .93) stats.pass++;
        if (recall < .85) {
            stats.cut++;
            if (!warning) stats.unflagged++;
        }
    }

    private void fairScan(Path path, boolean extra) throws Exception {
        Stats stats = new Stats();
        try (ZipFile zip = new ZipFile(path.toFile())) {
            String subset = extra ? "/train/images/" : "/val/images/";
            List<String> photos = new ArrayList<>(zip.stream().map(ZipEntry::getName)
                    .filter(n -> n.contains(subset) && n.endsWith(".jpg")).sorted().toList());
            if (extra) {
                if (photos.size() != 655) throw new IOException("Unexpected dataset size");
                // This split is used only for regression testing; no parameter updates.
            }
            for (int i=0; i<photos.size(); i++) {
                if (stats.count > 0 && stats.count % 50 == 0)
                    System.out.println("Processed " + stats.count + " images in " + subset);
                String name = photos.get(i);
                String paired = name.replace("/images/", "/masks/").replace(".jpg", ".png");
                try (InputStream image = zip.getInputStream(zip.getEntry(name));
                     InputStream mask = zip.getInputStream(zip.getEntry(paired))) {
                    Photo photo = read(image);
                    BufferedImage truth = ImageIO.read(mask);
                    int[] label = new int[photo.rgb.length];
                    int peak = 0;
                    for (int n=0; n<label.length; n++) {
                        int x = (n%photo.w)*truth.getWidth()/photo.w, y = (n/photo.w)*truth.getHeight()/photo.h;
                        label[n] = truth.getRGB(x,y)&255;
                        peak=Math.max(peak,label[n]);
                    }
                    int threshold = peak/2;
                    score(photo, (n,x,y) -> label[n]>threshold, stats);
                }
            }
        }
        stats.report(extra ? "FairScan v2.1 train" : "FairScan v2.1 validation", extra ? 655 : 180);
    }

    private static String field(byte[] bytes, int start, int limit) {
        int end=start;
        while (end<start+limit && bytes[end]!=0) end++;
        return new String(bytes,start,end-start,StandardCharsets.US_ASCII).trim();
    }

    private static void sample(List<Frame> clip, List<Frame> selected) {
        if (clip.isEmpty()) return;
        // Keep extra positions apart from the two frames used while tuning the detector.
        for (double t : new double[]{.28,.68,.10,.90}) selected.add(clip.get((int)(t*clip.size())));
        clip.clear();
    }

    private void smartDoc(Path path) throws Exception {
        Stats stats = new Stats();
        byte[] header = new byte[512];
        List<Frame> clip = new ArrayList<>(), chosen = new ArrayList<>();
        Map<String,float[]> truth = new HashMap<>();
        String last = "";
        try (InputStream stream = new BufferedInputStream(new GZIPInputStream(Files.newInputStream(path),1<<20),1<<19)) {
            while (stream.readNBytes(header,0,512)==512 && header[0]!=0) {
                String name = field(header,0,100);
                int size = Integer.parseInt(field(header,124,12),8);
                if (size < 0 || size > 12_000_000) throw new IOException("Unexpected tar entry");
                if (name.matches("background0[1-5]/[a-z]+00[1-5]/frame_[0-9]{4}\\.jpeg")) {
                    String sequence = name.substring(0,name.lastIndexOf('/'));
                    if (!sequence.equals(last)) { sample(clip,chosen); last = sequence; }
                    clip.add(new Frame(name,stream.readNBytes(size)));
                } else if (name.equals("metadata.csv.gz")) {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(
                            new ByteArrayInputStream(stream.readNBytes(size))),StandardCharsets.UTF_8))) {
                        reader.readLine();
                        for (String row; (row=reader.readLine())!=null;) {
                            String[] f = row.split(",");
                            int[] index = {11,12,17,18,15,16,13,14};
                            float[] xy = new float[8];
                            for (int i=0; i<8; i++) xy[i]=Float.parseFloat(f[index[i]])/(i%2==0 ? 1920 : 1080);
                            truth.put(f[7],xy);
                        }
                    }
                } else stream.skipNBytes(size);
                stream.skipNBytes((512-size%512)%512);
            }
            sample(clip,chosen);
        }
        Stats additional = new Stats();
        for (int index=0;index<chosen.size();index++) {
            Frame frame = chosen.get(index);
            if (index > 0 && index % 100 == 0) System.out.println("Processed " + index + " SmartDoc frames");
            float[] points = Objects.requireNonNull(truth.get(frame.path));
            Photo photo = read(new ByteArrayInputStream(frame.bytes));
            score(photo,(i,x,y) -> inside(points,x,y),index%4 < 2 ? stats : additional);
        }
        stats.report("SmartDoc 2015 subset", 300);
        additional.report("SmartDoc 2015 new positions", 300);
    }

    public static void main(String[] args) throws Exception {
        ImageIO.setUseCache(false);
        Path cache = Path.of(".local/dependencies");
        try (CornerSession model = new CornerSession(Files.readAllBytes(cache.resolve("corners.onnx")));
             ForegroundSession regions = new ForegroundSession(Files.readAllBytes(cache.resolve("u2netp.onnx")))) {
            PublicBenchmark runner = new PublicBenchmark(model,regions);
            runner.fairScan(Path.of(args[0]), false);
            runner.fairScan(Path.of(args[0]), true);
            runner.smartDoc(Path.of(args[1]));
        }
    }
}
