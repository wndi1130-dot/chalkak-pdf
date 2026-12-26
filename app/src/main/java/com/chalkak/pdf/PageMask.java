package com.chalkak.pdf;

import java.util.List;

/** Compare an entire quadrilateral against soft foreground evidence, including its missing area. */
final class PageMask {
    private final int side, stride;
    private final int[] sums;
    private final int total;
    private final byte[] data;

    PageMask(byte[] mask, int size) {
        if (size < 24 || size > 512 || mask.length != size * size)
            throw new IllegalArgumentException("Foreground map size");
        data = mask;
        side = size;
        stride = side+1;
        sums = new int[side*stride];
        int mass = 0;
        for (int y=0;y<size;y++) {
            int value=0;
            for (int x=0;x<size;x++) {
                int confidence = mask[y*side+x]&255;
                value += Math.max(0, Math.min(255, (confidence - 63)*2));
                sums[y*stride+x+1] = value;
            }
            mass+=value;
        }
        total=mass;
    }

    double fit(Quad q) {
        if (q == null || total == 0) return 0;
        int mass = 0, area = 0;
        for (int row=0;row<side;row++) {
            double y = (row+0.5)/side, lo = 1, hi = 0;
            for (int i=0;i<4;i++) {
                int j=(i+1)&3;
                if ((q.y(i)>y)==(q.y(j)>y)) continue;
                double x = q.x(i) + (y-q.y(i))*(q.x(j)-q.x(i))/(q.y(j)-q.y(i));
                lo=Math.min(lo,x);
                hi=Math.max(hi,x);
            }
            if (lo >= hi) continue;
            int start = Math.max(0, (int)Math.round(lo*side));
            int end = Math.min(side, (int)Math.round(hi*side));
            area += (end-start)*255;
            mass += sums[row*stride+end] - sums[row*stride+start];
        }
        return (double)mass / Math.max(1, total + area - mass);
    }

    double perimeter(Quad q) {
        if (q == null) return 0;
        double mean=0, low=1;
        for (int k=0; k<4; k++) {
            int j = (k+1)&3;
            double dx=q.x(j)-q.x(k), dy=q.y(j)-q.y(k), length=Math.hypot(dx,dy);
            double nx=-dy*.026/length, ny=dx*.026/length, sum=0;
            for(int i=0;i<24;i++) {
                double t=.05+.9*(i+.5)/24, x=q.x(k)+dx*t, y=q.y(k)+dy*t;
                int innerX=(int)((x+nx)*side), innerY=(int)((y+ny)*side);
                int outerX=(int)((x-nx)*side), outerY=(int)((y-ny)*side);
                if (innerX<0 || innerY<0 || innerX>=side || innerY>=side) continue;
                int inside=data[innerY*side+innerX]&255;
                int outside=outerX<0||outerY<0||outerX>=side||outerY>=side?0:data[outerY*side+outerX]&255;
                sum+=Math.max(0, inside-outside)/255.0;
            }
            low=Math.min(low,sum/24);
            mean+=sum/96;
        }
        return .75*mean+.25*low;
    }

    Quad strongest() {
        if (total < side*side*9 || total > side*side*248) return null;
        List<Quad> candidates=Detector.maskCandidates(data, side);
        double best=0;
        Quad page=null;
        for (Quad q : candidates) {
            double score=.62*fit(q)+.38*perimeter(q);
            if (score > best) { page=q;best=score; }
        }
        return page;
    }
}
