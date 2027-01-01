package com.chalkak.pdf;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;

import javax.imageio.ImageIO;
import static com.chalkak.pdf.JpegPdfTest.check;

final class ScanUpgradeTest {
    private ScanUpgradeTest() {}

    static void run() throws Exception {
        stablePreview();
        layers();
        cancellation();
        geometry();
        gutters();
        cutRisk();
        extraViewRisk();
        paper();
        padding();
        continuation();
        roundTrip();
    }

    private static boolean inside(Quad q, double x, double y) {
        for (int i=0;i<4;i++) {
            int j=(i+1)&3;
            if ((q.x(j)-q.x(i))*(y-q.y(i)) < (q.y(j)-q.y(i))*(x-q.x(i))) return false;
        }
        return true;
    }

    private static void layers() {
        int w=360,h=480;
        Quad paper=new Quad(.15f,.23f,.74f,.08f,.92f,.75f,.28f,.89f);
        Quad union=new Quad(.036f,.19f,.74f,.08f,.92f,.75f,.28f,.89f);
        int restored=0;
        for(int trial=0;trial<8;trial++) {
            int[] image=new int[w*h];
            for(int y=0;y<h;y++)for(int x=0;x<w;x++) {
                double u=(x+.5)/w,v=(y+.5)/h;
                boolean behind=u>.036&&u<.68&&v>.19+.05*u&&v<.775+.06*u;
                int light=behind ? 161+trial*4 : 49+trial;
                if (inside(paper,u,v)) light=233-trial;
                image[y*w+x]=0xff000000 | (light*0x10101);
            }
            PageBoundary scene=new PageBoundary(w,h,image);
            for(int i=0;i<4;i++) scene.add(new PaperCorners(union,.91,.94));
            Quad chosen=scene.best();
            if(chosen!=null && chosen.polygonDistance(paper)<.035)restored++;
        }
        check(restored>=6,"Overlapping papers selected as one: recovered "+restored);
        int[] label=new int[w*h];
        Quad box = new Quad(.08f,.12f,.92f,.12f,.92f,.88f,.08f,.88f);
        Quad panel = new Quad(.24f,.25f,.70f,.25f,.70f,.66f,.24f,.66f);
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            double u=(x+.5)/w,v=(y+.5)/h;
            label[y*w+x]=inside(panel,u,v)?0xfffafafa:inside(box,u,v)?0xffaaaaaa:0xff222222;
        }
        PageBoundary container=new PageBoundary(w,h,label);
        container.add(new PaperCorners(box,.95,.96));
        Quad q=container.best();
        check(q!=null&&q.polygonDistance(box)<.035,"Printed inner rectangle cut the outer document");
        System.out.println("PASS two layers: "+restored+"/8 overlay poses and contained panel preserved");
    }

    private static void stablePreview() {
        int w=192,h=256;
        int[] raw=new int[w*h];
        Arrays.fill(raw,0xff333333);
        for(int y=26;y<230;y++)Arrays.fill(raw,y*w+21,y*w+171,0xffeeeeee);
        Quad page=new Quad(21f/w,26f/h,171f/w,26f/h,171f/w,230f/h,21f/w,230f/h);
        PreviewMatch match=new PreviewMatch();
        match.observe(raw,w,h,0,100,page);
        check(match.match(raw,w,h,0,120,null)==null,"Unconfirmed preview reused");
        check(match.match(raw,h,w,0,140,page)==null && match.match(raw,w,h,1,160,page)==null,"Changed sensor reused");
        check(match.match(raw,w,h,0,190,page.moveEdge(0,0,.05f))==null,"Changed outline reused");
        int[] moved=raw.clone();
        for(int y=26;y<230;y++)Arrays.fill(moved,y*w+21,y*w+27,0xff333333);
        check(match.match(moved,w,h,0,200,page)==null,"One moving side was missed");
        int[] changed=raw.clone();
        for(int y=72;y<190;y++)Arrays.fill(changed,y*w+56,y*w+130,0xff333333);
        check(match.match(changed,w,h,0,210,page)==null,"Page change reused");
        for(int i=1;i<=3;i++)check(match.match(raw,w,h,0,100+i*200,page)==page,"Stable page did not match");
        check(match.match(raw,w,h,0,905,page)==null,"Missing periodic redetection");
        match.observe(raw,w,h,0,1200,page);
        check(match.match(raw,w,h,0,1199,page)==null&&match.match(raw,w,h,0,2300,page)==null,"Stale frame");
        Arrays.fill(raw,0xffeeeeee);
        match.observe(raw,w,h,0,3000,page);
        check(match.match(raw,w,h,0,3200,page)==null,"Blank preview reused");
        System.out.println("PASS preview match: per-edge and text changes, expiry, rotation, blank and forced redetection");
    }

    private static void cancellation() throws Exception {
        InferenceRun cancelled = new InferenceRun();
        cancelled.cancel();
        try {
            cancelled.check();
            throw new AssertionError("Retired preview still running");
        } catch (java.util.concurrent.CancellationException expected) {
            check(cancelled.stopped(),"Stopped preview restarted");
        }
        InferenceRun slow = new InferenceRun();
        java.util.concurrent.CountDownLatch block = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch ended = new java.util.concurrent.CountDownLatch(1);
        String returned;
        try {
            returned = slow.automatic(() -> {
                try {
                    block.await();
                    return "late result";
                } finally { ended.countDown(); }
            }, "retain original", 300);
        } finally { block.countDown(); }
        check("retain original".equals(returned) && slow.stopped(),"Stale inference replaced fallback");
        check(ended.await(5,java.util.concurrent.TimeUnit.SECONDS),"Timed-out job did not stop");
        InferenceRun next = new InferenceRun();
        check("ready".equals(next.automatic(() -> "ready","old",3000)) && !next.stopped(),
                "One cancellation affected the following page");
        Thread.currentThread().interrupt();
        try {
            InferenceRun interrupted = new InferenceRun();
            String kept = interrupted.automatic(() -> { Thread.sleep(1000); return "bad"; },"safe",1000);
            check("safe".equals(kept)&&Thread.currentThread().isInterrupted(),"Interrupted status lost");
        } finally { Thread.interrupted(); }
        System.out.println("PASS automatic processing: timeout, interruption, no stale result and next page recovery");
    }

    private static void geometry() {
        int w=576, h=816;
        byte[] pixels=new byte[w*h];
        Random random=new Random(49253);
        for (int test=0;test<24;test++) {
            Arrays.fill(pixels,(byte)248);
            double center=(random.nextDouble()-.5)*.092;
            double change=(random.nextDouble()-.5)*.075;
            for (int y=h/8;y<h*7/8;y+=h/10) {
                double m=center+change*(y/(double)h-.5);
                for (int x=w/9;x<8*w/9;x++) {
                    int k=(y+(int)Math.round((x-w*.5)*m))*w+x;
                    pixels[k]=pixels[k+w]=32;
                }
            }
            for (int i=0;i<3500;i++) pixels[random.nextInt(pixels.length)]=70;
            double[] fitted=FormGeometry.direction(pixels,w,h,1,w);
            check(Math.abs(fitted[0]-center)<.0045,"Incorrect skew estimate "+center+" vs "+fitted[0]);
            check(Math.abs(fitted[1]-change)<.010,"Incorrect perspective change "+change+" vs "+fitted[1]);
            int[] rgb=new int[pixels.length];
            for(int i=0;i<rgb.length;i++) rgb[i]=0xff000000|((pixels[i]&255)*0x10101);
            FormGeometry.Plan plan=FormGeometry.analyze(rgb,w,h);
            check(!plan.hasBorder() && Quad.valid(plan.corners),"Printed rules incorrectly trimmed");
            for(float v:plan.corners)check(v>=0&&v<=1,"Mapped page clipped");
        }
        Arrays.fill(pixels,(byte)242);
        double[] none=FormGeometry.direction(pixels,w,h,1,w);
        check(none[0]==0 && none[1]==0,"Blank image rotated");
        int[] dark=new int[w*h];
        FormGeometry.Plan plain=FormGeometry.analyze(dark,w,h);
        check(!plain.hasBorder()&&Arrays.equals(plain.corners,Quad.FULL.coordinates()),"Dark image changed");
        System.out.println("PASS form geometry: 24 noisy slopes, convergence, bounds, blank and dark fallback");
    }

    private static void gutters() {
        int w=640,h=900;
        int[] pixels=new int[w*h];
        Arrays.fill(pixels,0xfffafafa);
        for(int y=0;y<h/5;y++) {
            int first=w-1-y/15;
            pixels[first+y*w]=0xff101010;
            if(y%32==0) Arrays.fill(pixels,y*w+w/3,y*w+first,0xff101010);
        }
        for(int y=550;y<850;y++) {
            double u=(y-700)/150.0;
            int d=1+(int)(13*(1-u*u));
            Arrays.fill(pixels,(y+1)*w-d,(y+1)*w,0xff397d9c);
        }
        float[] clip=FormGeometry.analyze(pixels,w,h).outline();
        check(clip[6]==1&&clip[10]<.99&&clip[10]>.95,"Title and detached rim not separated");
        // No blank gutter between a mark and the body. A colour band is not enough.
        for(int y=0;y<h;y++)Arrays.fill(pixels,(y+1)*w-65,(y+1)*w,0xff4770a2);
        clip=FormGeometry.analyze(pixels,w,h).outline();
        check(clip[6]==1&&clip[10]==1,"Connected print was removed");
        Arrays.fill(pixels,0xfff9f9f9);
        for(int x=0;x<w;x++) pixels[x]=0xff121212;
        check(!FormGeometry.analyze(pixels,w,h).hasBorder(),"Full-width border lost");
        Random rng=new Random(297844L);
        int protectedCount=0;
        for (int kind : new int[]{4,5,6,7,8,9,14,15,16,17,22,23})
            for(int i=0;i<20;i++) {
                int[] test=TrainMargins.scene(rng,384,512,kind);
                float[] border=new float[8];
                MarginModel.insets(test,384,512,0,border);
                check(border[0]==0&&border[1]==0,"Printed margin "+kind+" removed in "+i);
                protectedCount++;
            }
        System.out.println("PASS margin: protected heading, partial rim, touching print and "+protectedCount+" new negative examples");
    }

    private static void extraViewRisk() {
        int w=320,h=400;
        int[] rgb=new int[w*h];
        Arrays.fill(rgb,0xff878787);
        for (int y=40;y<360;y++) Arrays.fill(rgb,y*w+48,y*w+272,0xffbe735a);
        // Near equal luminance means this colour edge has no independent grayscale proposal.
        Quad sheet=new Quad(.15f,.1f,.85f,.1f,.85f,.90f,.15f,.90f);
        PageBoundary b=new PageBoundary(w,h,rgb);
        b.add(new PaperCorners(sheet,.59,.76));
        Quad before=b.best();
        check(before!=null && b.reviewSuggested(before,null),"Weak proposal not marked");
        b.addContext(new PaperCorners(sheet,.89,.91));
        check(b.reviewSuggested(b.best(),null),"A padded duplicate cleared the original uncertainty");
        check(b.wantsForeground(),"A transformed peak suppressed the whole-page check");
        int[] landscape = new int[w*h];
        Arrays.fill(landscape,0xff878787);
        for (int y=140;y<240;y++) Arrays.fill(landscape,y*w+80,y*w+220,0xffbe735a);
        Quad wide = new Quad(.25f,.35f,.6875f,.35f,.6875f,.60f,.25f,.60f);
        PageBoundary smallWide = new PageBoundary(w,h,landscape);
        smallWide.add(new PaperCorners(wide,.92,.95));
        smallWide.add(new PaperCorners(wide,.93,.96));
        check(smallWide.best()!=null && smallWide.wantsForeground(),"Repeated landscape label bypassed silhouette");
        Arrays.fill(landscape,0xff292929);
        for (int y=80;y<320;y++) Arrays.fill(landscape,y*w+77,y*w+243,0xffefefef);
        PageBoundary innerLine = new PageBoundary(w,h,landscape);
        Quad narrow = new Quad(77f/w,.20f,243f/w,.20f,243f/w,.80f,77f/w,.80f);
        innerLine.add(new PaperCorners(narrow,.75,.90));
        check(innerLine.best()!=null && innerLine.wantsForeground(),"Moderate peaks on a printed frame were trusted");
        PageBoundary only=new PageBoundary(w,h,rgb);
        only.addContext(new PaperCorners(sheet,.95,.97));
        check(only.best()!=null && only.wantsForeground() && only.reviewSuggested(only.best(),null),
                "Supplementary-only outline bypassed the second check");
        // A very confident network can lock to the printed panel inside a small document.
        Arrays.fill(rgb,0xff878787);
        for(int y=128;y<272;y++) Arrays.fill(rgb,y*w+110,y*w+210,0xff549d89);
        for(int y=138;y<262;y++) Arrays.fill(rgb,y*w+118,y*w+202,0xffbe735a);
        PageBoundary small = new PageBoundary(w,h,rgb);
        Quad panel = new Quad(.37f,.345f,.63f,.345f,.63f,.655f,.37f,.655f);
        small.add(new PaperCorners(panel,.92,.95));
        check(small.best()!=null && small.wantsForeground() && small.reviewSuggested(small.best(),null),
                "Small inner label bypassed foreground or review");
        int side=320;
        byte[] mask=new byte[side*side];
        for(int y=102;y<218;y++) Arrays.fill(mask,y*side+110,y*side+210,(byte)255);
        Quad larger = small.withMask(new PageMask(mask,side));
        check(larger!=null && Detector.encloses(larger,panel),
                "Small printed panel selected instead of the enclosing sheet");
        System.out.println("PASS confidence: transformed repeats never resolve a weak primary observation");
    }

    private static void cutRisk() {
        int w=320,h=440;
        int[] rgb=new int[w*h];
        Arrays.fill(rgb,0xffeeeeee);
        Quad q=new Quad(.15f,.1f,.85f,.1f,.85f,.9f,.15f,.9f);
        for(int y=105;y<401;y+=58)Arrays.fill(rgb,y*w+38,y*w+270,0xff161616);
        check(ScanQuality.crossesPrint(q,rgb,w,h),"Several cut grid lines were not noticed");
        check(ScanQuality.advice(q,rgb,w,h)==ScanQuality.Advice.MARGIN,"Live crop warning");
        Arrays.fill(rgb,0xffeeeeee);
        for(int y=0;y<h;y++) Arrays.fill(rgb,y*w,y*w+48,0xff4c3c2c);
        check(!ScanQuality.crossesPrint(q,rgb,w,h),"A genuine paper edge counted as print");
        check(ScanQuality.advice(q,rgb,w,h)==ScanQuality.Advice.FOCUS,"Blank or soft interior called ready");
        for(int y=105;y<401;y+=58)Arrays.fill(rgb,y*w+60,y*w+250,0xff161616);
        check(!ScanQuality.crossesPrint(q,rgb,w,h),"Inset table counted as cut");
        System.out.println("PASS framing: cropped grid, actual outline, focus and inset table");
    }

    private static void padding() {
        int w=624,h=840;
        int[] samples=new int[w*h];
        for(int y=14;y<h-14;y++) Arrays.fill(samples,y*w+11,(y+1)*w-11,0xffd2d1ca);
        samples[20*w+11]=0x80101010;
        PaperTone tone=new PaperTone(w,h,true);
        int step=tone.stripHeight();
        for(int pass=0;pass<2;pass++) {
            for(int y=0;y<h;y+=step) {
                int rows=Math.min(step,h-y);
                int[] strip=Arrays.copyOfRange(samples,y*w,(y+rows)*w);
                if(pass==0) tone.sampleStrip(strip,w,rows,y);
                else {
                    tone.applyStrip(strip,w,rows,y,Page.Tone.CLEAN);
                    System.arraycopy(strip,0,samples,y*w,rows*w);
                }
            }
        }
        int corner=PaperTone.gray(samples[15*w+12]),center=PaperTone.gray(samples[h/2*w+w/2]);
        check(corner>246 && Math.abs(corner-center)<4,"White canvas darkened a paper edge");
        check(samples[0]==0xffffffff && (samples[20*w+11]>>>24)==255
                && PaperTone.gray(samples[20*w+11])>=125 && PaperTone.gray(samples[20*w+11])<=146,
                "Uncovered or partially covered boundary not flattened onto white");
        System.out.println("PASS transparency: corrected paper, padding and antialiased edge");
    }

    private static void paper() {
        int w=256,h=384;
        int[] input=new int[w*h];
        Arrays.fill(input,0xfff3f3f3);
        for(int y=24;y<h-24;y++) {
            input[y*w+83]=0xffbdbdbd;
            input[y*w+85]=0xff2c2c2c;
            input[y*w+88]=0xffdd2233;
            input[y*w+91]=0xff244bb7;
            input[y*w+94]=0xffdfdfdf;
        }
        int[] output=input.clone();
        PaperTone tone=new PaperTone(w,h);
        int step=tone.stripHeight();
        for(int pass=0;pass<2;pass++)for(int y=0;y<h;y+=step) {
            int n=Math.min(step,h-y);
            int[] strip=Arrays.copyOfRange(input,y*w,(y+n)*w);
            if(pass==0)tone.sampleStrip(strip,w,n,y);
            else {
                tone.applyStrip(strip,w,n,y,Page.Tone.CLEAN);
                System.arraycopy(strip,0,output,y*w,n*w);
            }
        }
        for(int y=24;y<h-24;y++) {
            int p=y*w;
            check(PaperTone.gray(output[p+83])<205&&PaperTone.gray(output[p+85])<52,"Thin ink faded");
            check(PaperTone.gray(output[p+94])<240&&PaperTone.gray(output[p+96])>250,"Pencil or paper lost");
            int red=output[p+88], blue=output[p+91];
            check(((red>>16)&255)-(red&255)>125&&(blue&255)-((blue>>16)&255)>105,"Colour lost");
        }
        System.out.println("PASS paper: fine strokes, pale pencil, red and blue ink");
    }

    private static void continuation() {
        int w=384,h=288;
        int[] photo=new int[w*h];
        Arrays.fill(photo,0xff423727);
        for(int y=44;y<244;y++)
            for(int x=42;x<342;x++)photo[y*w+x]=x<142?0xff31365d:0xffc7daf4;
        Quad section=new Quad(142f/w,44f/h,342f/w,44f/h,342f/w,244f/h,142f/w,244f/h);
        Quad complete=new Quad(42f/w,44f/h,342f/w,44f/h,342f/w,244f/h,42f/w,244f/h);
        Quad q=new OuterEdges(w,h,photo).recover(section);
        check(q.distance(complete)<.035,"Two continuing rails not recovered");
        for(int y=50;y<249;y++)Arrays.fill(photo,y*w+37,y*w+142,0xff423727);
        check(new OuterEdges(w,h,photo).recover(section)==section,"One continuing rail invented a sheet");
        PageBoundary single=new PageBoundary(w,h,photo);
        single.add(new PaperCorners(section,.89,.9),true);
        check(single.reviewSuggested(null,null),"Missing boundary cleared review");
        System.out.println("PASS continued edges: closed cover and single-edge control");
    }

    private static byte[] file(byte[] jpeg,int count) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        JpegPdf pdf=new JpegPdf(out,count);
        for(int i=0;i<count;i++)pdf.add(jpeg,76,98);
        pdf.finish();
        return out.toByteArray();
    }

    private static void roundTrip() throws IOException {
        File dir=Files.createTempDirectory(Path.of("out"),"scan-check-").toFile();
        File source=new File(dir,"source.jpg"), doc=new File(dir,"fixture.pdf");
        BufferedImage picture=new BufferedImage(76,98,BufferedImage.TYPE_INT_RGB);
        for(int i=0;i<76;i++)picture.setRGB(i,52,0xffff7777);
        check(ImageIO.write(picture,"jpg",source),"Fixture writer");
        byte[] jpeg=Files.readAllBytes(source.toPath());
        check(Arrays.equals(ScanJpeg.size(jpeg),new int[]{76,98}),"JPEG size");
        for(int n:new int[]{1,3,Draft.LIMIT}) {
            byte[] template=file(jpeg,n);
            Files.write(doc.toPath(),template);
            ScanJpeg.Part[] parts=ScanJpeg.identify(doc,n,()->{});
            check(parts!=null&&parts.length==n,"Canonical PDF not recognised "+n);
            try(RandomAccessFile in=new RandomAccessFile(doc,"r")) {
                for(ScanJpeg.Part part:parts)check(Arrays.equals(part.read(in),jpeg),"Changed JPEG");
            }
            check(ScanJpeg.identify(doc,n==1?2:1,()->{})==null,"Wrong page count accepted");
            Files.write(doc.toPath(),Arrays.copyOf(template,template.length+1));
            check(ScanJpeg.identify(doc,n,()->{})==null,"Appended bytes ignored");
            int transform=new String(template,StandardCharsets.ISO_8859_1).indexOf(" cm\n");
            check(transform>0,"No transform");
            template[transform-1]='8';
            Files.write(doc.toPath(),template);
            check(ScanJpeg.identify(doc,n,()->{})==null,"Changed page transform ignored");
        }
        byte[] exif=jpeg.clone();exif[3]=(byte)225;
        check(ScanJpeg.size(exif)==null,"Metadata passed through");
        for(int i=0;i<jpeg.length;i+=13)check(ScanJpeg.size(Arrays.copyOf(jpeg,i))==null,"Truncated JPEG accepted");
        Random random=new Random(7103);
        for(int i=0;i<1200;i++) {
            byte[] junk=new byte[random.nextInt(1024)];random.nextBytes(junk);
            check(ScanJpeg.size(junk)==null,"Noise accepted");
        }
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        JpegPdf writer=new JpegPdf(output,1);
        Page original=new Page(UUID.randomUUID().toString(),Quad.FULL,Quad.FULL,0,Page.Tone.COLOR,false);
        check(!ScanJpeg.appendOriginal(writer,source,original.rotate()),"Rotation ignored");
        check(!ScanJpeg.appendOriginal(writer,source,original.tone(Page.Tone.CLEAN)),"Processing ignored");
        check(!ScanJpeg.appendOriginal(writer,source,original.crop(Quad.FULL.move(1,.85f,.02f))),"Crop ignored");
        Page marked = new Page(UUID.randomUUID().toString(),Quad.FULL,Quad.FULL,1,Page.Tone.MONO,true,true);
        Draft stored = new Draft(Arrays.asList(marked,original),1);
        String revision = stored.revision();
        Draft clean = stored.cleanCopy();
        check(clean.current().id.equals(original.id) && clean.pages.get(0).id.equals(marked.id)
                && clean.pages.get(0).turns==1 && clean.checksNeeded()==1
                && clean.pages.get(0).tone==Page.Tone.CLEAN && clean.current().tone==Page.Tone.CLEAN
                && revision.equals(stored.revision()) && stored.pages.get(0).tone==Page.Tone.MONO,
                "Batch cleanup changed order, selection, review or source edits");
        check(ScanJpeg.appendOriginal(writer,source,original),"No-op export recompressed");
        writer.finish();
        check(Arrays.equals(output.toByteArray(),file(jpeg,1)),"Lossless export bytes changed");
        System.out.println("PASS lossless scan: 1/3/100 pages, overlays, transforms, metadata, truncation, noise and edits");
    }
}
