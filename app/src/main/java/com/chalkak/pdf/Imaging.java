package com.chalkak.pdf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;

final class Imaging {
    private Imaging() {}

    static Bitmap load(File file, int maxSide) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
            Size s = info.getSize();
            int[] target = PageResolution.fit(s.getWidth(), s.getHeight(), maxSide, Runtime.getRuntime().maxMemory(), false);
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            decoder.setTargetSize(target[0], target[1]);
        });
    }

    static int[] pixels(Bitmap image) {
        int w = image.getWidth(), h = image.getHeight();
        int[] p = new int[w * h];
        image.getPixels(p, 0, w, 0, 0, w, h);
        return p;
    }

    static byte[] encodeRecovery(Bitmap frame, int rotation) throws IOException {
        Bitmap oriented = frame;
        try {
            int min = 255, max = 0;
            for (int y=1;y<frame.getHeight();y+=Math.max(1,frame.getHeight()/40))
                for (int x=1;x<frame.getWidth();x+=Math.max(1,frame.getWidth()/40)) {
                    int level = PaperTone.gray(frame.getPixel(x,y));
                    min = Math.min(min,level);
                    max = Math.max(max,level);
                }
            if (max-min<6) throw new IOException("No usable exposure");
            if (rotation != 0) {
                Matrix matrix = new Matrix();
                matrix.postRotate(rotation);
                oriented = Bitmap.createBitmap(frame,0,0,frame.getWidth(),frame.getHeight(),matrix,true);
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!oriented.compress(Bitmap.CompressFormat.JPEG,96,output)) throw new IOException("Preview encode failure");
            return output.toByteArray();
        } finally {
            if (oriented != frame) oriented.recycle();
            frame.recycle();
        }
    }

    static Page analyze(android.content.Context context, File file, String id, Quad hint, boolean recovered) throws IOException {
        Bitmap source = load(file, 560);
        try {
            int w = source.getWidth(), h = source.getHeight();
            int[] rgb = pixels(source);
            PaperFinder.Finding result = PaperFinder.scan(context, w, h, rgb);
            Quad found = recovered ? Detector.verifySameFrame(w,h,rgb,result.outline,hint)
                    : Detector.verifyPreview(w, h, rgb, result.outline, hint);
            if (recovered && found == null) found = Detector.recoveryGuide(w,h,rgb,hint);
            if (recovered && found == null && !result.limited && w >= 64 && h >= 64) {
                int longEdge = Math.max(w,h);
                int rw = Math.round(w*256f/longEdge), rh = Math.round(h*256f/longEdge);
                int[] smaller = Lighting.preview(rgb,w,h,rw,rh);
                Quad retry = PaperFinder.scan(context,rw,rh,smaller).outline;
                found = Detector.verifySameFrame(w,h,rgb,null,retry);
            }
            Quad crop = found == null ? Quad.FULL : found;
            return new Page(id, found, crop, 0, found == null ? Page.Tone.COLOR : Page.Tone.PAPER,
                    PaperTone.blurry(rgb, w, h, crop), result.review || found != result.outline);
        } finally { source.recycle(); }
    }

    static Quad search(android.content.Context context, File file, Quad focus) throws IOException {
        Bitmap photo = load(file, focus == null ? 560 : 1600);
        Bitmap sample = null;
        try {
            int w = photo.getWidth(), h = photo.getHeight();
            if (focus == null) return PaperFinder.find(context, w, h, pixels(photo), true);
            int[] b = focus.searchArea(w, h);
            int width = b[2]-b[0], height = b[3]-b[1];
            double scale = Math.min(1.0, 560.0/Math.max(width, height));
            sample = Bitmap.createBitmap(Math.max(1, (int)Math.round(scale*width)),
                    Math.max(1, (int)Math.round(scale*height)), Bitmap.Config.ARGB_8888);
            android.graphics.Rect src = new android.graphics.Rect(b[0],b[1],b[2],b[3]);
            android.graphics.Rect dst = new android.graphics.Rect(0,0,sample.getWidth(),sample.getHeight());
            new Canvas(sample).drawBitmap(photo,src,dst,new Paint(Paint.FILTER_BITMAP_FLAG));
            Quad inside = PaperFinder.find(context, sample.getWidth(), sample.getHeight(), pixels(sample), true);
            return inside == null ? null : inside.inPhoto(b,w,h);
        } finally {
            photo.recycle();
            if (sample != null) sample.recycle();
        }
    }

    static Bitmap render(File file, Page page, int maxSide) throws IOException {
        FormGeometry.Plan plan = null;
        if (page.tone == Page.Tone.CLEAN) {
            // Always use the same evidence for the thumbnail, review and export. Drawing the
            // original through one composite transform avoids another pass over the letter edges.
            Bitmap probe = warp(file, page, FormGeometry.SIDE, null);
            try { plan = FormGeometry.analyze(pixels(probe), probe.getWidth(), probe.getHeight()); }
            finally { probe.recycle(); }
        }
        Bitmap result = warp(file, page, maxSide, plan);
        try {
            if (page.tone != Page.Tone.COLOR) adjust(result, page.tone);
            return result;
        } catch (RuntimeException | Error failure) {
            result.recycle();
            throw failure;
        }
    }

    private static Bitmap warp(File file, Page page, int maxSide, FormGeometry.Plan plan) throws IOException {
        Bitmap source = load(file, maxSide);
        try {
            int sw = source.getWidth(), sh = source.getHeight();
            double ratio = page.crop.aspect(sw, sh);
            float[] src = page.crop.pixels(sw, sh);
            double wide = Math.max(Math.hypot(src[0]-src[2], src[1]-src[3]),
                    Math.hypot(src[4]-src[6], src[5]-src[7]));
            double tall = Math.max(Math.hypot(src[2]-src[4], src[3]-src[5]),
                    Math.hypot(src[6]-src[0], src[7]-src[1]));
            int length = (int) Math.round(Math.min(maxSide, Math.max(wide, tall)));
            int w = Math.max(1, (int) Math.round(length * Math.min(1, ratio)));
            int h = Math.max(1, (int) Math.round(length / Math.max(1, ratio)));
            int[] target = PageResolution.fit(w, h, maxSide, Runtime.getRuntime().maxMemory(), false);
            w = target[0];
            h = target[1];
            if ((page.turns & 1) != 0) { int t = w; w = h; h = t; }
            float[] box = {0, 0, w, 0, w, h, 0, h}, dst = new float[8];
            Path clip = null;
            if (plan != null) {
                for (int i = 0; i < 8; i++) box[i] = plan.corners[i] * ((i & 1) == 0 ? w : h);
                if (plan.hasBorder()) {
                    Matrix toCanvas = new Matrix();
                    if (!toCanvas.setPolyToPoly(Quad.FULL.coordinates(), 0, box, 0, 4))
                        throw new IOException("Could not map page margin");
                    float[] region = plan.outline();
                    toCanvas.mapPoints(region);
                    clip = new Path();
                    clip.moveTo(region[0], region[1]);
                    for (int i = 2; i < region.length; i += 2) clip.lineTo(region[i], region[i+1]);
                    clip.close();
                }
            }
            for (int i = 0; i < 8; i++) dst[i] = box[(i + page.turns * 2) % 8];
            Matrix warp = new Matrix();
            if (!warp.setPolyToPoly(src, 0, dst, 0, 4)) throw new IOException("Invalid page outline");
            Bitmap result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(result);
                // Preserve coverage during white-point sampling. A synthetic white border
                // must not make the real paper look grey. PaperTone flattens it after correction.
                if (plan == null) canvas.drawColor(Color.WHITE);
                if (clip != null) canvas.clipPath(clip);
                canvas.drawBitmap(source, warp, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
                return result;
            } catch (RuntimeException | Error failure) {
                result.recycle();
                throw failure;
            }
        } finally { if (!source.isRecycled()) source.recycle(); }
    }

    private static void adjust(Bitmap bitmap, Page.Tone tone) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        PaperTone filter = new PaperTone(w, h, tone == Page.Tone.CLEAN);
        int step = filter.stripHeight();
        int[] strip = new int[w * Math.min(step, h)];
        for (int y = 0; y < h; y += step) {
            int len = Math.min(step, h - y);
            bitmap.getPixels(strip, 0, w, 0, y, w, len);
            filter.sampleStrip(strip, w, len, y);
        }
        for (int y = 0; y < h; y += step) {
            int len = Math.min(step, h - y);
            bitmap.getPixels(strip, 0, w, 0, y, w, len);
            filter.applyStrip(strip, w, len, y, tone);
            bitmap.setPixels(strip, 0, w, 0, y, w, len);
        }
    }

    static void append(JpegPdf pdf, File file, Page page) throws IOException {
        if (ScanJpeg.appendOriginal(pdf, file, page)) return;
        Bitmap bitmap = null;
        try { bitmap = render(file, page, PageResolution.EXPORT); }
        catch (OutOfMemoryError memoryPressure) { bitmap = render(file, page, 1920); }
        try {
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 93, stream)) throw new IOException("JPEG failed");
            pdf.add(stream.toByteArray(), bitmap.getWidth(), bitmap.getHeight());
        } finally { if (bitmap != null) bitmap.recycle(); }
    }
}
