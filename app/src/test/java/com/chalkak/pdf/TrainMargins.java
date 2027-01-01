package com.chalkak.pdf;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Reproducible decision tree. The labels come from the generator, never from stored scans. */
final class TrainMargins {
    private static final int TYPES = 24;
    private static final class Sample {
        final MarginModel.Strip strip;
        final int kind;
        Sample(MarginModel.Strip s, int k) { strip = s; kind = k; }
        boolean debris() { return kind <= 3 || (kind >= 10 && kind <= 13) || (kind >= 18 && kind <= 21); }
    }

    static int[] scene(Random rng, int w, int h, int kind) {
        int[] pixels = new int[w*h];
        int paper = 234 + rng.nextInt(22);
        java.util.Arrays.fill(pixels, 0xff000000 | paper * 0x10101);
        int start = kind >= 10 ? rng.nextInt(w/6) : rng.nextInt(w/2);
        int length = Math.min(w-start, w/6 + rng.nextInt(5*w/6));
        if (kind >= 10) length = (int)((w-start)*(.6+.4*rng.nextDouble()));
        double depth = Math.max(1, h*(.004 + .032*rng.nextDouble()));
        int ink = 0xff101010 + rng.nextInt(70) * 0x10101;
        int shade = 0xff000000 | (30 + rng.nextInt(130)) * 0x10101;
        int tint = rng.nextBoolean() ? 0xff4381af : 0xffad673d;
        int width = Math.max(2, w/65);
        int phase = rng.nextInt(width);
        double offset = .45 * rng.nextDouble();
        double variance = rng.nextDouble();
        int inner = Math.max(1,(int)(depth*.25));
        for (int x = start; x < start + length; x++) {
            double t = (x-start+.5)/length;
            int edge = Math.max(1, (int) Math.round(depth*(1-3.6*(t-.5)*(t-.5))));
            int textured = Math.max(1, (int)(edge*(.55 + rng.nextDouble()*.75)));
            int outer = (int)(t*edge*variance*2.0);
            int wander = Math.max(1, (int)(depth * (.58 + .23 * Math.sin(14*t + phase) + .15*rng.nextDouble())));
            boolean hole = Math.sin((11 + phase)*t) < -.72;
            for (int y = 0; y < h/12; y++) {
                int c = -1;
                switch (kind) {
                    case 0: if (y < edge) c = shade; break;                  // desk
                    case 1: if (y < edge && rng.nextDouble() < .91) c = tint; break;
                    case 2: if (y < Math.max(1, edge/4)) c = ink; break;     // hairline
                    case 3: if (y < edge && y >= offset * edge - 1) c = tint; break;
                    case 4: if (y >= h/100 && y <= h/100+1) c = ink; break; // printed rule
                    case 5: if (y < depth && (x + phase) % width < width/2) c = ink; break;
                    case 6: if (y < depth && (y == 0 || x % width == 0 || y == (int)depth)) c = ink; break;
                    case 7: if (Math.abs(y - (1 + Math.sin(28*t))*depth/2) < 1.4) c = tint; break;
                    case 8: if (y <= depth && (x % width <= 1 || y % width == 0)) c = tint; break;
                    case 10: if (y < textured && (y == 0 || rng.nextDouble() > .15)) c = tint; break;
                    case 11: if (y >= outer && y < outer + edge/2 + 1) c = rng.nextInt(7)==0 ? shade : tint; break;
                    case 12: if (y < 1 + (int)(depth*t) && rng.nextDouble() < .54) c = tint; break;
                    case 13: if (y < Math.max(1,edge/3) && rng.nextDouble() > .04) c = shade; break;
                    case 14: if (x < start + w/7 && y < depth && rng.nextBoolean()) c = tint; break;
                    case 15: if (y < depth && (x % width < 2 || y == 0 || y == (int)depth)) c = ink; break;
                    case 16: if (y < depth && ((x/width) % 2 == 0 || y % 3 == 0)) c = ink; break;
                    case 17: if (y < inner && x < start + w/5) c = tint; break;
                    case 18: if (!hole && y < wander && rng.nextDouble() < .81) c = rng.nextInt(6)==0 ? shade : tint; break;
                    case 19: if (y >= Math.max(0,wander-inner-2) && y < wander && !hole) c = tint; break;
                    case 20: if (y < wander) c = tint; break;
                    case 21: if (y < Math.max(1,edge/3)) c = shade; break;
                    case 22: if (y < depth && (x % width < 2 || y == inner)) c = tint; break;
                    case 23: if (y < depth && x % (width+2) < width) c = ink; break;
                    default: if (y < h/16 && rng.nextDouble() < .52) c = ink; break;
                }
                if (c != -1) {
                    int noise = rng.nextInt(13) - 6;
                    pixels[y*w+x] = c + noise * 0x10101;
                }
            }
        }
        return pixels;
    }

    private static List<Sample> samples(int n, long seed, int w, int h) {
        Random rng = new Random(seed);
        List<Sample> result = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int kind = i % TYPES;
            int[] rgb = scene(rng,w,h,kind);
            result.add(new Sample(MarginModel.measure(rgb,w,h,0),kind));
        }
        return result;
    }

    // Shallow decision tree with a minimum sample count. Only retain leaves with high purity.
    static final class Node {
        int feature = -1;
        double threshold;
        Node smaller, larger;
        int yes, count;
        boolean predicts(double[] x) {
            if(smaller==null) return yes>=.975*count;
            return (x[feature]<threshold?smaller:larger).predicts(x);
        }
        void print(String indent) {
            if(smaller==null) {
                System.out.println(indent+"return "+(yes>=.975*count)+"; // "+yes+"/"+count);
                return;
            }
            System.out.printf(Locale.ROOT,"%sif (x[%d] < %.6f) {%n",indent,feature,threshold);
            smaller.print(indent+"    ");
            System.out.println(indent+"} else {");
            larger.print(indent+"    ");
            System.out.println(indent+"}");
        }
    }

    static Node grow(List<Sample> samples, int depth) {
        Node node = new Node();
        for(Sample s:samples) if(s.debris())node.yes++;
        node.count=samples.size();
        if(depth==0||node.count<24||node.yes==0||node.yes==node.count)return node;
        double best=node.yes*(double)(node.count-node.yes)/node.count - .75;
        for(int j=0;j<7;j++) {
            int[] counts=new int[129], yes=new int[129];
            for(Sample s:samples) {
                int at=Math.max(0,Math.min(128,(int)Math.floor(s.strip.features[j]*64)+32));
                counts[at]++;
                if(s.debris())yes[at]++;
            }
            int n=0, m=0;
            for(int k=0;k<128;k++) {
                n+=counts[k];m+=yes[k];
                if(n<12||node.count-n<12)continue;
                double cost=m*(double)(n-m)/n + (node.yes-m)*(double)(node.count-n-node.yes+m)/(node.count-n);
                if(cost<best) {
                    node.threshold=(k+1-32)/64.0;
                    node.feature=j;
                    best=cost;
                }
            }
        }
        if(node.feature<0)return node;
        List<Sample> smaller = new ArrayList<>(), larger = new ArrayList<>();
        for(Sample s:samples) (s.strip.features[node.feature]<node.threshold?smaller:larger).add(s);
        node.smaller=grow(smaller,depth-1);
        node.larger=grow(larger,depth-1);
        return node;
    }

    static Node train() {
        List<Sample> list = samples(4800, 807143L, 280, 380);
        list.addAll(samples(2400, 124733L, 512, 368));
        list.addAll(samples(2400, 135713L, 620, 900));
        list.removeIf(s->s.strip==null);
        return grow(list, 6);
    }

    public static void main(String[] args) {
        Node model=train();
        model.print("        ");
        int mismatch=0;
        int[] calls = new int[TYPES];
        for (Sample s : samples(2880, 78255L, 424, 596)) {
            if (s.strip == null)continue;
            if (model.predicts(s.strip.features)) calls[s.kind]++;
            if(model.predicts(s.strip.features)!=s.strip.predicted())mismatch++;
        }
        if (mismatch != 0) throw new AssertionError("Classifier drift: "+mismatch);
        System.out.println("PASS learned margin model: 9600 generated pages, 2880 test samples");
        System.out.println("predicted "+java.util.Arrays.toString(calls));
    }
}
