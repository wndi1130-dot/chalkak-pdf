package com.chalkak.pdf;

/** Recheck a stationary page for at most three preview frames between full detections.
 * Owned by CameraFeed's single analysis thread. Never used for a still or a manual search. */
final class PreviewMatch {
    private static final int SAMPLES = 20, PER_EDGE = 3*SAMPLES, BODY = 10;
    private static final int COUNT = 4*PER_EDGE + BODY*BODY;
    private final int[] locations = new int[COUNT];
    private final byte[] levels = new byte[COUNT];
    private int width, height, orientation, repeats;
    private long lastFull, lastMatch;
    private Quad anchor;

    void observe(int[] pixels, int w, int h, int turn, long time, Quad q) {
        anchor = null;
        if (q == null || !Detector.supported(w,h,pixels) || Quad.area(q.coordinates()) < .16) return;
        double offset = Math.max(2.4, Math.min(w,h)*.014);
        int count = 0;
        for (int i=0;i<4;i++) {
            int j=(i+1)&3;
            double dx=(q.x(j)-q.x(i))*w, dy=(q.y(j)-q.y(i))*h, length=Math.hypot(dx,dy);
            if (length<32) return;
            double nx=-dy*offset/length, ny=dx*offset/length;
            int strong=0;
            for (int k=0;k<SAMPLES;k++) {
                double t=.05+.90*(k+.5)/SAMPLES;
                double x=q.x(i)*w+dx*t, y=q.y(i)*h+dy*t;
                for (int side=-1;side<=1;side++) {
                    double px=x+nx*side, py=y+ny*side;
                    if (px<0 || py<0 || px>=w || py>=h) return;
                    int loc=(int)py*w+(int)px;
                    locations[count]=loc;
                    levels[count++]=(byte)PaperTone.gray(pixels[loc]);
                }
                if (Math.abs((levels[count-1]&255)-(levels[count-3]&255))>=24) strong++;
            }
            // Refuse flat pages and partially hidden edges, even if three sides are perfect.
            if (strong < 12) return;
        }
        for (int k=0;k<BODY*BODY;k++) {
            double u=(k%BODY+.5)/BODY, v=(k/BODY+.5)/BODY;
            double x=(q.x(0)*(1-u)+q.x(1)*u)*(1-v)+(q.x(3)*(1-u)+q.x(2)*u)*v;
            double y=(q.y(0)*(1-u)+q.y(1)*u)*(1-v)+(q.y(3)*(1-u)+q.y(2)*u)*v;
            int loc=Math.min(h-1,(int)(y*h))*w+Math.min(w-1,(int)(x*w));
            locations[count]=loc;
            levels[count++]=(byte)PaperTone.gray(pixels[loc]);
        }
        width=w;
        height=h;
        orientation=turn;
        lastFull=lastMatch=time;
        repeats=0;
        anchor=q;
    }

    Quad match(int[] pixels, int w, int h, int turn, long time, Quad confirmed) {
        if (anchor == null || confirmed == null || repeats >= 3 || time <= lastMatch || time-lastFull>950
                || w!=width || h!=height || turn!=orientation || pixels==null || pixels.length!=w*h
                || confirmed.distance(anchor)>.012) return null;
        int sum=0, changed=0;
        for (int k=0;k<COUNT;k++) {
            int delta=Math.abs(PaperTone.gray(pixels[locations[k]])-(levels[k]&255));
            sum+=delta;
            if (delta>18) changed++;
            if ((k+1)%PER_EDGE==0 && k<4*PER_EDGE) {
                if (changed>4 || sum>5*PER_EDGE) return null;
                sum=changed=0;
            }
        }
        if (changed>6 || sum>5*BODY*BODY) return null;
        repeats++;
        lastMatch=time;
        return anchor;
    }
}
