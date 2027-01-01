package com.chalkak.pdf;

/** Check whether a boundary is an internal divider by following both adjoining edges past it. */
final class OuterEdges {
    private final int width, height;
    private final int[] rgb;
    private final double spacing;

    OuterEdges(int w, int h, int[] pixels) {
        width = w;
        height = h;
        rgb = pixels;
        spacing = Math.max(1.5, Math.min(w, h) / 110.0);
    }

    private int pixel(double x, double y) {
        return rgb[Math.max(0, Math.min(height-1,(int)y))*width + Math.max(0, Math.min(width-1,(int)x))];
    }

    private int strength(double x, double y, double nx, double ny) {
        if (x < 2 || x >= width-2 || y < 2 || y >= height-2) return 0;
        int a=pixel(x-nx*1.35,y-ny*1.35), b=pixel(x+nx*1.35,y+ny*1.35);
        int c=pixel(x-nx*3.25,y-ny*3.25), d=pixel(x+nx*3.25,y+ny*3.25);
        int strongest=0;
        for (int k=0;k<24;k+=8) {
            int near=((b>>k)&255)-((a>>k)&255), far=((d>>k)&255)-((c>>k)&255);
            if (near*far>0) strongest=Math.max(strongest,Math.min(Math.abs(near),Math.abs(far)));
        }
        return Math.max(0,Math.min(50,strongest-6));
    }

    private final class Rail {
        final double x,y,length;
        double dx,dy;
        int end;
        double quality;

        Rail(float[] p, int tip, int from) {
            x=p[tip]; y=p[tip+1];
            double vx=x-p[from], vy=y-p[from+1];
            length=Math.hypot(vx,vy);
            vx/=length; vy/=length;
            int cap=(int)Math.min(256,1.65*length/spacing);
            int min=Math.max(6,(int)(.085*length/spacing));
            double best=0;
            for (int k=-10;k<=10;k++) {
                double slope=k/50.0, ux=vx-slope*vy, uy=vy+slope*vx;
                double sum=0;
                int good=0, gap=0;
                for (int n=1;n<=cap;n++) {
                    double cx=x+spacing*n*ux, cy=y+spacing*n*uy;
                    if (cx<2 || cx>=width-2 || cy<2 || cy>=height-2) break;
                    int energy=strength(cx,cy,-uy,ux);
                    if (energy < 36) {
                        energy=Math.max(energy,Math.max(strength(cx+uy*1.6,cy-ux*1.6,-uy,ux),
                                strength(cx-uy*1.6,cy+ux*1.6,-uy,ux)));
                    }
                    sum+=energy;
                    if (energy>=9) { good++; gap=0; } else gap++;
                    if (gap>Math.max(7,n/4)) break;
                    if (n<min || good<n*.46 || gap>0 || sum<n*11) continue;
                    double score=sum-7*n-.5*Math.abs(k)*n;
                    if (score>best) {
                        best=score; end=n; dx=ux*spacing; dy=uy*spacing; quality=sum/n;
                    }
                }
            }
        }
    }

    private double boundary(double ax,double ay,double bx,double by) {
        double dx=bx-ax,dy=by-ay,len=Math.hypot(dx,dy);
        if (len<12) return 0;
        double nx=-dy/len, ny=dx/len, energy=0;
        int support=0;
        for (int s=0;s<32;s++) {
            double t=(s+1.5)/34;
            double x=ax+t*dx,y=ay+t*dy;
            int v=strength(x,y,nx,ny);
            energy+=v;
            if (v>=12) support++;
        }
        return support>=16 ? energy/32 : 0;
    }

    Quad recover(Quad q) {
        if (q==null) return null;
        double highest=0;
        Quad result=q;
        float[] p=q.pixels(width,height);
        for(int i=0;i<8;i+=2) {
            int j=(i+2)&7;
            Rail a=new Rail(p,i,(i+6)&7);
            if(a.end==0) continue;
            Rail b=new Rail(p,j,(i+4)&7);
            if(b.end==0) continue;
            double ratio=a.end*b.length/(b.end*a.length);
            if(ratio<.42 || ratio>2.35) continue;
            for(int u=Math.max(4,(int)(a.end*.48));u<=a.end+2;u++) {
                double x=a.x+u*a.dx,y=a.y+u*a.dy;
                for(int v=Math.max(4,(int)(b.end*.48));v<=b.end+2;v++) {
                    double xx=b.x+v*b.dx, yy=b.y+v*b.dy;
                    double balance=u*b.length/(v*a.length);
                    if(balance<.5 || balance>2.0) continue;
                    double cross=boundary(x,y,xx,yy);
                    if(cross<11) continue;
                    double score=cross+.3*(a.quality+b.quality)-Math.abs(Math.log(balance))*12
                            -10*(Math.abs(u-a.end)/(double)a.end+Math.abs(v-b.end)/(double)b.end);
                    if(score<=highest) continue;
                    float[] xy=q.coordinates();
                    xy[i]=(float)(x/width);xy[i+1]=(float)(y/height);
                    xy[j]=(float)(xx/width);xy[j+1]=(float)(yy/height);
                    if (!Quad.valid(xy)) continue;
                    Quad found=new Quad(xy);
                    if (!Detector.plausible(found,width,height) || !Detector.encloses(found,q)) continue;
                    result=found;
                    highest=score;
                }
            }
        }
        return result;
    }
}
