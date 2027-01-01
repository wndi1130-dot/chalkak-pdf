package com.chalkak.pdf;

import android.graphics.Bitmap;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;

import static com.chalkak.pdf.DeviceChecks.check;

/** Optional, on-device A/B test. Both paths write a complete PDF to the same kind of stream. */
final class ScanPerfChecks {
    private ScanPerfChecks() {}

    private static byte[] output(File source, Page page, boolean fast) throws IOException {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        JpegPdf pdf = new JpegPdf(stream, 1);
        if (fast) Imaging.append(pdf, source, page);
        else {
            Bitmap pixels = Imaging.render(source, page, PageResolution.EXPORT);
            try {
                ByteArrayOutputStream encoded = new ByteArrayOutputStream();
                check(pixels.compress(Bitmap.CompressFormat.JPEG,93,encoded),"Reference JPEG failed");
                pdf.add(encoded.toByteArray(),pixels.getWidth(),pixels.getHeight());
            } finally { pixels.recycle(); }
        }
        pdf.finish();
        return stream.toByteArray();
    }

    /** Only compares the outline stage on stationary frames. No shutter, JPEG or export timing. */
    static void preview(DeviceChecks test) throws Exception {
        android.content.Context app = test.getTargetContext();
        int w=192,h=256;
        int[] page=new int[w*h];
        Arrays.fill(page,0xff343434);
        for(int y=27;y<226;y++) {
            Arrays.fill(page,y*w+24,y*w+168,0xffe6e6e6);
            if(y>47 && y<198 && y%21<2) Arrays.fill(page,y*w+38,y*w+151,0xff2c2c2c);
        }
        PreviewMatch still=new PreviewMatch();
        InferenceRun session=new InferenceRun();
        Quad q=PaperFinder.preview(app,w,h,page,false,session);
        check(q!=null,"Missing stationary page");
        long[] full=new long[9],fast=new long[9];
        double drift=0;
        for(int i=0;i<10;i++) {
            int[] view=page.clone();
            int jitter=(i%3)-1;
            for(int k=0;k<view.length;k++) view[k]+=jitter*0x10101;
            long stamp=1000L*i;
            still.observe(page,w,h,0,stamp,q);
            Quad regular=null,matched=null;
            for(int k=0;k<2;k++) {
                boolean runModel=((i+k)&1)==0;
                long start=SystemClock.elapsedRealtimeNanos();
                if(runModel) regular=PaperFinder.preview(app,w,h,view,false,session);
                else matched=still.match(view,w,h,0,stamp+215,q);
                long ns=SystemClock.elapsedRealtimeNanos()-start;
                if(i>0) (runModel?full:fast)[i-1]=ns;
            }
            check(regular!=null && matched!=null,"Stationary page was not confirmed");
            drift=Math.max(drift,regular.distance(matched));
        }
        check(drift<.012,"Stationary outline moved");
        Arrays.fill(page,0xffc4c4c4);
        check(still.match(page,w,h,0,9500,q)==null,"Stale frame reused");
        Arrays.sort(full);
        Arrays.sort(fast);
        test.note(String.format(Locale.ROOT,
                "Stationary 192x256 outline only, 9 paired medians %.4f -> %.4f ms, drift %.6f",
                full[4]/1e6,fast[4]/1e6,drift));
        test.note("ns model "+Arrays.toString(full)+", verified "+Arrays.toString(fast));
    }

    static void run(DeviceChecks test) throws Exception {
        android.content.Context ctx = test.getTargetContext();
        Shelf only = new Shelf(ctx, new File(ctx.getNoBackupFilesDir(), "scans-speed-check"));
        only.clear();
        try {
            byte[] input = DeviceChecks.fixture(1);
            Page item = only.fromPdf(input);
            File file = only.source(item);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            JpegPdf same = new JpegPdf(bytes,1);
            same.add(input,1500,2000);
            same.finish();
            byte[] expected = bytes.toByteArray();
            long[][] elapsed = new long[2][7];
            for (int round=0;round<8;round++) {
                for (int k=0;k<2;k++) {
                    int method = (round+k)&1;
                    long start=SystemClock.elapsedRealtimeNanos();
                    byte[] result=output(file,item,method==1);
                    long ns=SystemClock.elapsedRealtimeNanos()-start;
                    if (round>0) elapsed[method][round-1]=ns;
                    check(result.length>10000,"Missing page on A/B test");
                    if(method==1) check(Arrays.equals(expected,result),"Fast path changed page");
                    else check(!Arrays.equals(expected,result),"Control did not re-encode");
                }
            }
            for(long[] timings:elapsed) Arrays.sort(timings);
            test.note(String.format(Locale.ROOT,
                    "One unchanged 1500x2000 scan, 7 paired medians: encode %.2f ms, preserve %.2f ms, %.2fx",
                    elapsed[0][3]/1e6,elapsed[1][3]/1e6,elapsed[0][3]/(double)Math.max(1,elapsed[1][3])));
            test.note("ns encoded "+Arrays.toString(elapsed[0])+", preserved "+Arrays.toString(elapsed[1]));
        } finally { only.clear(); }
    }
}
