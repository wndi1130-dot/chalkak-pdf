package com.chalkak.pdf;

import java.util.Arrays;

/** Estimate residual tilt and convergence from repeated, long printed rules in a rectified page. */
final class FormGeometry {
    static final int SIDE = 960;
    private static final int SAMPLES = 128;
    private static final int ANGLES = 48;
    private static final double STEP = .002;
    private static final double[] LEVEL = {0, 0};

    static final class Plan {
        final float[] corners;
        private final float[] border;

        Plan(float[] corners, float[] border) {
            this.corners = corners;
            this.border = border;
        }

        boolean hasBorder() {
            for (float inset : border) if (inset > 0) return true;
            return false;
        }

        // Walk the source rectangle clockwise. Both halves of a side can have different insets.
        float[] outline() {
            float t0=border[0], t1=border[1], r0=1-border[2], r1=1-border[3];
            float b0=1-border[4], b1=1-border[5], l0=border[6], l1=border[7];
            return new float[]{l0,t0, .5f,t0, .5f,t1, r0,t1, r0,.5f, r1,.5f,
                    r1,b1, .5f,b1, .5f,b0, l1,b0, l1,.5f, l0,.5f};
        }
    }

    private FormGeometry() {}

    static Plan analyze(int[] rgb, int w, int h) {
        float[] border = new float[8];
        if (Math.min(w,h) < 140 || Math.max(w,h) > SIDE || rgb.length != w*h)
            return new Plan(Quad.FULL.coordinates(),border);
        byte[] gray = new byte[rgb.length];
        int bright = 0;
        for (int i=0;i<gray.length;i++) {
            int v = PaperTone.gray(rgb[i]);
            gray[i] = (byte)v;
            if (v >= 180) bright++;
        }
        if (bright * 5 < gray.length * 2) return new Plan(Quad.FULL.coordinates(),border);
        for (int side=0;side<4;side++) MarginModel.insets(rgb,w,h,side,border);
        double[] rows = direction(gray, w, h, 1, w);
        double[] cols = direction(gray, h, w, w, 1);
        if (rows == LEVEL && cols != LEVEL) rows = new double[]{-cols[0],0};
        if (cols == LEVEL && rows != LEVEL) cols = new double[]{-rows[0],0};
        return new Plan(rectify(rows,cols,w,h),border);
    }

    // Each ray contributes one vote at a dark stroke, not its two edges. A row of isolated
    // letters cannot outvote a rule just by having a thicker stroke.
    static double[] direction(byte[] gray, int span, int depth, int along, int across) {
        int[] position = new int[depth * SAMPLES / 2 + SAMPLES];
        int[] weight = new int[position.length], start = new int[SAMPLES + 1];
        int n=0, end=Math.max(5, depth/25);
        for(int k=0;k<SAMPLES;k++) {
            int col = (int)(span*(.045+.91*(k+.5)/SAMPLES)), base=col*along;
            start[k]=n;
            for(int y=end;y<depth-end;y++) {
                int i=base+y*across, v=gray[i]&255;
                if(v>=211 || (gray[i-across]&255)<v || (gray[i+across]&255)<=v) continue;
                int a=gray[i-4*across]&255, b=gray[i+4*across]&255;
                int contrast=Math.min(a,b)-v;
                if(contrast<32) continue;
                position[n]=y;
                weight[n++]=Math.min(96,contrast);
            }
        }
        start[SAMPLES]=n;
        if(n<SAMPLES/2) return LEVEL;
        int[] peak = new int[depth], slope = new int[depth], bins = new int[depth];
        for(int index=-ANGLES;index<=ANGLES;index++) {
            Arrays.fill(bins,0);
            for(int k=0;k<SAMPLES;k++) {
                int off=(int)Math.round(index*STEP*span*.91*((k+.5)/SAMPLES-.5));
                for(int j=start[k];j<start[k+1];j++) {
                    int y=position[j]-off;
                    if(y>0 && y<depth-1) bins[y]+=weight[j];
                }
            }
            for(int y=end;y<depth-end;y++) {
                int v=2*bins[y]+bins[y-1]+bins[y+1];
                if(v>peak[y] || (v==peak[y] && Math.abs(index)<Math.abs(slope[y]))) {
                    peak[y]=v;
                    slope[y]=index;
                }
            }
        }
        int[] lines=new int[18];
        int count=0;
        while(count<lines.length) {
            int best=0;
            for(int y=end;y<depth-end;y++) if(peak[y]>peak[best]) best=y;
            if(peak[best]<SAMPLES*47) break;
            lines[count++]=best;
            int gap=Math.max(6,depth/55);
            Arrays.fill(peak,Math.max(0,best-gap),Math.min(depth,best+gap+1),0);
        }
        if(count<2) return LEVEL;
        // Robustly fit slope(y) = a + b*(y-.5). Widely separated lines are required for perspective.
        double[] pairs=new double[count*count];
        int pairsUsed=0;
        for(int i=0;i<count;i++) for(int j=0;j<i;j++) {
            int a=lines[i], b=lines[j];
            if(Math.abs(a-b)<.23*depth) continue;
            double change=(slope[a]-slope[b])*STEP*depth/(a-b);
            if(Math.abs(change)<=.15) pairs[pairsUsed++]=change;
        }
        Arrays.sort(pairs,0,pairsUsed);
        double change=pairsUsed==0?0:pairs[pairsUsed/2];
        double[] mid = new double[count];
        for(int i=0;i<count;i++) mid[i]=slope[lines[i]]*STEP - change*(lines[i]/(double)depth-.5);
        Arrays.sort(mid);
        double center=(mid[(count-1)/2]+mid[count/2])/2;
        int support=0;
        for(double s:mid) if(Math.abs(s-center)<.009) support++;
        if(support<2 || 3*support<2*count || Math.abs(center)>.083) return LEVEL;
        if(Math.abs(change)<.006) change=0;
        if(Math.abs(center)<.002) center=0;
        return new double[]{center,change};
    }

    // Fit a single homography, keeping all four original image corners on the output canvas.
    private static float[] rectify(double[] rows, double[] cols, int w, int h) {
        double a=rows[0]*w/h, b=rows[1]*w/h, c=cols[0]*h/w, d=cols[1]*h/w;
        double p=(b-a*d)/(1-a*c), q=(d-c*b)/(1-a*c);
        if(Math.abs(p)+Math.abs(q)>.21 || Math.abs(a)+Math.abs(c)>.23)
            return Quad.FULL.coordinates();
        float[] box=Quad.FULL.coordinates();
        double loX=1,loY=1,hiX=-1,hiY=-1;
        for(int k=0;k<8;k+=2) {
            double u=box[k]-.5,v=box[k+1]-.5,z=1+p*u+q*v;
            double x=(u-c*v)/z, y=(v-a*u)/z;
            box[k]=(float)x;box[k+1]=(float)y;
            loX=Math.min(loX,x);hiX=Math.max(hiX,x);
            loY=Math.min(loY,y);hiY=Math.max(hiY,y);
        }
        double scale=.978/Math.max(hiX-loX,hiY-loY);
        for(int k=0;k<8;k+=2) {
            box[k]=(float)(.5+scale*(box[k]-(hiX+loX)/2));
            box[k+1]=(float)(.5+scale*(box[k+1]-(hiY+loY)/2));
        }
        return Quad.valid(box)?box:Quad.FULL.coordinates();
    }
}
