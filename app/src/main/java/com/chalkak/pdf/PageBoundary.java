package com.chalkak.pdf;

/** Each exposure can nominate a sheet. Require evidence from the photo as well as the corner peaks. */
final class PageBoundary {
    private static final int MAX_VOTES = 12;
    private final int width, height;
    private final int[] colors;
    private final Detector detector;
    private final boolean live;
    private Quad secondary, upperSheet;
    private final Candidate[] candidates = new Candidate[MAX_VOTES];
    private int count;

    PageBoundary(int width, int height, int[] colors) {
        this(width, height, colors, false);
    }

    PageBoundary(int width, int height, int[] colors, boolean live) {
        this.live = live;
        this.width = width;
        this.height = height;
        this.colors = colors;
        detector = new Detector(width, height, colors, null);
        Quad edges = detector.detect();
        if (edges != null) add(new Candidate(edges, 0.74, 0.72, true, false));
    }

    void add(PaperCorners corners) { add(corners, false); }

    void add(PaperCorners corners, boolean rotated) {
        if (corners == null || !Detector.plausible(corners.quad, width, height)) return;
        Quad fixed = detector.refine(corners.quad);
        double area = Quad.area(corners.quad.coordinates());
        Quad q = fixed.distance(corners.quad) < .014
                ? (area < .095 ? corners.quad.blend(fixed,.28f) : fixed) : corners.quad;
        Candidate c = new Candidate(q, corners.mean, corners.minimum, false, rotated);
        if (rotated && (c.shape < .60 || (c.minimum < .66 && (c.weak < .23 || c.support < .56)))) return;
        if (c.area < .065 && (c.support < .46 || c.weak < .10 || c.minimum < .54)) return;
        if (c.support < 0.20 || (corners.minimum < 0.47 && c.support < 0.52)) return;
        add(c);
    }

    /**
     * A rotated exposure reports the same sheet starting at another corner. Snap the corner
     * indices onto a shape we already hold so the vote agrees with it instead of contradicting it.
     */
    Quad align(Quad q) {
        if (q == null) return null;
        Quad nearest = null;
        double best = 0.08;
        for (int i = 0; i < count; i++) {
            Quad existing = candidates[i].q;
            double delta = q.polygonDistance(existing);
            if (delta < best) { best = delta; nearest = existing; }
        }
        return nearest == null ? q : q.alignTo(nearest);
    }

    private void add(Candidate candidate) {
        if (count < candidates.length) candidates[count++] = candidate;
    }

    private final class Candidate {
        final Quad q;
        final double area, shape, support, weak, mean, minimum;
        final boolean geometric, rotated;

        Candidate(Quad q, double mean, double minimum, boolean geometric, boolean rotated) {
            this.q = q;
            this.mean = mean;
            this.minimum = minimum;
            this.geometric = geometric;
            this.rotated = rotated;
            area = Quad.area(q.coordinates());
            float[] p = q.pixels(width, height);
            double[] side = new double[4];
            double min = 1, sum = 0, ratio = 1;
            for (int i = 0; i < 4; i++) {
                int from = 2*i, to = (from+2)%8;
                double x = p[from], y = p[from+1], dx = p[to]-x, dy = p[to+1]-y;
                side[i] = Math.hypot(dx, dy);
                if (i > 1) ratio = Math.min(ratio, Math.min(side[i],side[i-2])/Math.max(side[i],side[i-2]));
                double evidence = edgeEvidence(x, y, dx, dy, side[i]);
                min = Math.min(min, evidence);
                sum += evidence;
            }
            shape = ratio;
            weak = min;
            support = sum * .25;
        }

        boolean certain() {
            return !geometric && minimum > .69 && support >= .62 && weak >= .29 && shape >= .79;
        }

        double score() {
            double votes = 0, enclosure = 0, penalty = 0;
            for (int i = 0; i < count; i++) {
                Candidate other = candidates[i];
                if (other == this) continue;
                // Corner indices may legitimately start anywhere on the same sheet.
                double error = q.polygonDistance(other.q);
                if (error < .055) {
                    votes += Math.max(.20, 1-error/.055) * (other.geometric ? 1.4 : 1);
                } else if (Detector.encloses(q, other.q) && support > .43) {
                    enclosure = Math.max(enclosure, .14);
                } else if (Detector.encloses(other.q, q) && other.support > .45 && other.shape > .63) {
                    penalty = Math.max(penalty, .13);
                }
            }
            return .15*mean + .08*minimum + .22*support + .10*weak + .19*shape
                    + .09*Math.sqrt(area) + .08*Math.min(2.5,votes) + enclosure - penalty;
        }
    }

    private double edgeEvidence(double x, double y, double dx, double dy, double length) {
        double radius = Math.max(3.0, Math.min(width, height)*.016);
        double nx = -dy*radius/length, ny = dx*radius/length;
        int[] positive = new int[3], negative = new int[3];
        double energy = 0;
        for (int i = 0; i < 28; i++) {
            double t = .06 + (i+.5)*.88/28;
            double fx=x+dx*t, fy=y+dy*t;
            int x1=(int)(fx+nx), x0=(int)(fx-nx), y1=(int)(fy+ny), y0=(int)(fy-ny);
            if (x1<0 || x0<0 || x1>=width || x0>=width || y1<0 || y0<0 || y1>=height || y0>=height)
                continue;
            int in = colors[y1*width+x1], out = colors[y0*width+x0];
            int delta=0;
            for (int channel=0;channel<3;channel++) {
                int s=8*channel, d=((in>>s)&255)-((out>>s)&255);
                if (d > 5) positive[channel]++;
                if (d < -5) negative[channel]++;
                delta = Math.max(delta, Math.abs(d));
            }
            energy += Math.min(1,delta/32.0);
        }
        int consistent=0;
        for (int i=0;i<3;i++) consistent=Math.max(consistent,Math.max(positive[i],negative[i]));
        return (.75*consistent + .25*energy)/28;
    }

    boolean settled() {
        if (count == 0) return false;
        for (int j = 0; j < count; j++) {
            Candidate a = candidates[j];
            if (count == 1) return a.certain() && a.area >= .27;
            for (int i = 0; i < j; i++) {
                Candidate b = candidates[i];
                if (a.q.polygonDistance(b.q) <= .035
                        && (a.certain() || b.certain() || (a.geometric || b.geometric)
                        && Math.min(a.shape,b.shape) > .72 && Math.max(a.support,b.support) > .64)) return true;
            }
        }
        return false;
    }

    boolean missing() { return count == 0; }

    void addContext(PaperCorners extra) {
        if (extra == null || !Detector.plausible(extra.quad,width,height)) return;
        Quad before = best();
        Quad q = align(extra.quad);
        Candidate view = new Candidate(q, extra.mean, extra.minimum, false, true);
        // The artificial frame can accentuate a printed panel or a second page. It must not
        // replace well-supported real corners with a smaller panel or a weak, distant boundary.
        if (before != null) {
            double relative = view.area / Quad.area(before.coordinates());
            if (relative < .92 && Detector.encloses(before,q)) return;
            if (view.weak < .16 && q.polygonDistance(before) > .05) return;
            if (relative > 1.12 && (view.weak < .28 || view.support < .56)) return;
        }
        add(new PaperCorners(q,extra.minimum,extra.mean),true);
    }

    boolean needsContext() {
        Quad q = best();
        if (q == null) return true;
        double ratio = shortSide(q);
        return ratio > .81 || ratio < .52 || continuesPastCrop(q) || !settled();
    }

    private double shortSide(Quad q) {
        double ratio = q.aspect(width, height);
        return Math.min(ratio, 1 / ratio);
    }

    // A bright panel can be just the label on a much larger box. Require an independently
    // matching contour or two direct observations with strong contrast along every side.
    private boolean corroboratedSmall(Quad q) {
        if (Quad.area(q.coordinates()) < .065 || continuesPastCrop(q)
                || ScanQuality.crossesPrint(q,colors,width,height)) return false;
        int direct = 0;
        boolean contour = false, strong = false, allSides = false;
        for (int i=0;i<count;i++) {
            Candidate c = candidates[i];
            if (c.rotated || c.q.polygonDistance(q) > .025) continue;
            if (c.geometric) {
                contour |= c.support > .64;
                continue;
            }
            if (c.minimum > .67) direct++;
            if (c.minimum >= .90 && c.support > .76 && c.shape > .74) {
                strong |= c.weak > .58;
                allSides |= c.weak > .80 || (c.minimum > .92 && c.weak > .58);
            }
        }
        return (contour && strong) || (direct >= 2 && allSides);
    }

    boolean wantsForeground() {
        Quad current = best();
        if (current == null) return true;
        double fraction = Quad.area(current.coordinates());
        // A compact panel in a photo can be just the illustration on a book cover.
        double ratio = shortSide(current);
        if (ratio > .81 || ratio < .52) return true;
        boolean lineMatch = false, primary = false;
        for (int i=0;i<count;i++) {
            Candidate c = candidates[i];
            if (c.area > fraction * 1.08 && c.minimum > .65 && c.support > .52 && Detector.encloses(c.q,current))
                return true;
            if (c.q.polygonDistance(current) >= .035) continue;
            lineMatch |= c.geometric;
            primary |= !c.rotated;
        }
        if (!primary) return true;
        // A small landscape panel without an independent contour is often a label or one
        // half of a book. Check its surroundings even if the same four peaks recur.
        if (!lineMatch && fraction < .36 && current.aspect(width, height) > 1.1) return true;
        if (fraction < ScanQuality.MIN_KEEP_AREA) return !corroboratedSmall(current);
        for (int i=0;i<count;i++) {
            Candidate c = candidates[i];
            if (c.rotated) continue;
            if (lineMatch && !c.geometric && c.q.polygonDistance(current) < .025
                    && c.minimum > .80 && c.shape > .76 && c.weak > .33 && c.support > .64
                    && !continuesPastCrop(current)) return false;
            if (!c.geometric && c.q.polygonDistance(current) < .045 && c.minimum > .81 && c.shape > .73
                    && c.support > .63 && c.weak > .53) return false;
        }
        return true;
    }

    Quad withMask(PageMask mask) {
        Quad base = best(), shape = mask.strongest();
        Quad selected = fromMask(mask, base, shape);
        if (!live && base != null && selected == base && shape != null)
            selected = verifyAlternative(base,shape,mask);
        if (!live && selected != null) {
            Quad front = crossingSheet(selected);
            if (front != null) {
                secondary = front;
                return front;
            }
        }
        if (!live && selected != null && shortSide(selected) > .78 && reviewSuggested(selected,mask)) {
            Quad larger = new OuterEdges(width, height, colors).recover(selected);
            if (larger != selected) {
                double ratio = shortSide(larger);
                if (ratio > .46 && ratio < .80 && ratio < shortSide(selected) - .07
                        && Quad.area(larger.coordinates()) > Quad.area(selected.coordinates()) * 1.17) {
                    secondary = larger;
                    return larger;
                }
            }
        }
        return selected;
    }

    // A label on a parcel or a panel on a sleeve can be sharper than the page. When the
    // supplementary view disagrees, check the whole silhouette before accepting a new crop.
    private Quad verifyAlternative(Quad base, Quad shape, PageMask mask) {
        boolean primary = false;
        double peak = 0;
        for (int i=0;i<count;i++) {
            Candidate c = candidates[i];
            if (c.q.polygonDistance(base) > .055) continue;
            primary |= !c.rotated;
            peak = Math.max(peak,c.minimum);
        }
        double area = Quad.area(base.coordinates()), factor = Quad.area(shape.coordinates()) / area;
        double fit = mask.fit(base), alt = mask.fit(shape), rim = mask.perimeter(shape);
        boolean label = area < .10 && factor > 1.6 && alt >= .85 && rim >= .67 && Detector.encloses(shape,base);
        boolean supported = !primary && factor >= .71 && factor < 1.35 && alt >= .94
                && rim >= .82 && alt > fit+.06;
        if (label || supported) {
            Quad replacement = fromMask(mask,null,shape);
            if (replacement != null) {
                secondary = replacement.alignTo(base);
                return secondary;
            }
            if (label) return null;
        }
        if (!primary && area > .10) {
            if (peak < .68 && fit < .35 && alt > .75) return null;
            if (factor > 1.65 && fit < .64 && Detector.encloses(shape,base)) return null;
        }
        return base;
    }

    private Quad fromMask(PageMask mask, Quad base, Quad shape) {
        if (shape == null || !Detector.plausible(shape, width, height)) return base;
        double fit = mask.fit(shape), oldFit = mask.fit(base);
        double separation = mask.perimeter(shape);
        if (fit < .65 && separation < .80) return base;
        if (!live && base != null && separation >= .82 && fit >= .945 && fit >= oldFit + .017) {
            double expansion = Quad.area(shape.coordinates()) / Quad.area(base.coordinates());
            Quad aligned = shape.alignTo(base);
            double distance = base.distance(aligned);
            if (distance < .092 && expansion > 1.009 && expansion < 1.17) {
                Quad blend = base.blend(aligned, .67f);
                if (mask.fit(blend) > oldFit && Detector.plausible(blend,width,height)) return blend;
            }
            if (fit > .98 && separation > .94 && expansion > 1.08 && expansion < 1.29
                    && Detector.encloses(aligned, base) && shortSide(aligned) > .47) return aligned;
        }
        // A near-complete mask that removes most of the residual error is real evidence, not noise.
        boolean residualGain = base != null && fit >= .93 && (1.0 - fit) <= (1.0 - oldFit) * 0.55
                && separation >= .82 && Detector.encloses(shape, base);
        if (base != null && !residualGain && (fit < .89 || fit <= oldFit + .10)) return base;
        Quad aligned = detector.refine(shape);
        if (shape.distance(aligned) < .036 && mask.fit(aligned) >= fit-.035) {
            shape = aligned;
            fit = mask.fit(shape);
            separation = mask.perimeter(shape);
            residualGain = base != null && fit >= .93 && (1.0 - fit) <= (1.0 - oldFit) * 0.55
                    && separation >= .82 && Detector.encloses(shape, base);
            if (base != null && !residualGain && (fit < .89 || fit <= oldFit + .10)) return base;
        }
        Candidate estimated = new Candidate(shape,fit,fit,false,false);
        if (estimated.shape < .53 || estimated.support < .28) return base;
        if (base == null) {
            // A diffuse or cropped foreground blob alone cannot justify trimming the photo.
            return (fit >= .88 && separation >= .58 || fit >= .85 && separation >= .67
                    || fit >= .78 && separation >= .71
                    || fit >= .60 && separation >= .82)
                    && estimated.area >= .04 && estimated.weak >= .12 ? shape : null;
        }
        if (!residualGain && base.polygonDistance(shape) < .035) return base;
        if (estimated.weak < .10 || (shortSide(shape) < shortSide(base)*.77 && shortSide(base) < .82)) return base;
        if (Detector.encloses(base, shape) && oldFit > .48) return base;
        double priorAspect = shortSide(base);
        if (priorAspect > .58 && priorAspect < .79 && shortSide(shape) < priorAspect-.065
                && fit < .99 && oldFit > .6) return base;
        if (residualGain || (Detector.encloses(shape, base) && separation > .68
                && (fit >= .94 || (oldFit < .50 && fit > .89)))) return shape;
        if (fit > .95 && fit > oldFit + .12 && estimated.support > .44 && separation > .76
                && estimated.area > Quad.area(base.coordinates())*.72) return shape;
        return base;
    }

    // If both sides continue well beyond the chosen corner, the "edge" may be an
    // illustration, binding or shadow. Do not guess a new crop without user input.
    private int extension(float[] p, int from, int to) {
        double x=p[2*from], y=p[2*from+1], dx=p[2*to]-x, dy=p[2*to+1]-y;
        double reach=Math.min(width,height)*.020 / Math.hypot(dx,dy);
        double nx=-dy*reach, ny=dx*reach;
        int bright=0, dark=0;
        for (int n=0;n<16;n++) {
            double t=1.05+n*.02, u=x+t*dx, v=y+t*dy;
            int ax=(int)(u+nx), ay=(int)(v+ny), bx=(int)(u-nx), by=(int)(v-ny);
            if (ax<0 || bx<0 || ay<0 || by<0 || ax>=width || bx>=width || ay>=height || by>=height) continue;
            int delta=PaperTone.gray(colors[ay*width+ax])-PaperTone.gray(colors[by*width+bx]);
            if (delta>15) bright++;
            if (delta< -15) dark++;
        }
        return Math.max(bright,dark);
    }

    private boolean continuesPastCrop(Quad q) {
        float[] p=q.pixels(width,height);
        for (int i=0;i<4;i++) {
            int a=extension(p,i,(i+1)&3);
            int b=extension(p,(i+3)&3,(i+2)&3);
            if (Math.max(a,b)>=14 && Math.min(a,b)>=8) return true;
        }
        return false;
    }

    boolean reviewSuggested(Quad boundary, PageMask foreground) {
        if (boundary == null || boundary == secondary || boundary == upperSheet || Quad.area(boundary.coordinates()) < .065
                || continuesPastCrop(boundary) || !live && ScanQuality.crossesPrint(boundary,colors,width,height)) return true;
        double ratio = shortSide(boundary);
        int agreement = 0;
        boolean convincing=false, hasPeak=false, lineMatch=false, supplementary=false;
        double minimum=0, strength=0;
        for (int i=0;i<count;i++) {
            Candidate c = candidates[i];
            if (c.q.distance(boundary) >= .055) continue;
            // Several transformed views of the same shot are not independent confirmation.
            if (c.rotated) { supplementary = true; continue; }
            agreement++;
            if (!c.geometric) {
                minimum=Math.max(minimum,c.minimum);
                hasPeak |= c.minimum>=.74;
            } else lineMatch=true;
            strength=Math.max(strength,c.support);
            convincing |= c.certain() || c.geometric && c.support > .75 && c.weak > .40;
        }
        if (supplementary && (agreement == 0 || (!lineMatch && !hasPeak && !convincing))) return true;
        if (Quad.area(boundary.coordinates()) < ScanQuality.MIN_KEEP_AREA
                && (foreground == null ? !corroboratedSmall(boundary) : foreground.fit(boundary) < .78))
            return true;
        if (foreground != null) {
            double fit = foreground.fit(boundary), separation = foreground.perimeter(boundary);
            if (ratio > .88 && Quad.area(boundary.coordinates()) < .35) return true;
            if (fit < .86 || separation < .60) {
                if (fit<.40 && agreement>=2 && minimum>.84 && strength>.8 && lineMatch) return false;
                if (fit<.55 && convincing && minimum>.87 && ratio>=.53 && ratio<.74 && !lineMatch) return false;
                return true;
            }
            if (fit>.955 && separation>.86 && ratio>=.52 && ratio<=.82
                    && (hasPeak || agreement>=2 || (agreement==0 && Quad.area(boundary.coordinates())>.24)))
                return false;
        }
        if (agreement==0 || (agreement==1 && !hasPeak && !lineMatch)) return true;
        return !convincing && agreement<2;
    }

    // A second sheet underneath can shift just one or two corners of every neural view.
    // Prefer the complete contour only when the shared corners and all four margin bands agree.
    private Quad topSheet(Candidate selected) {
        if (live || selected.geometric || selected.weak >= .55 || selected.support >= .83) return null;
        for (int i=0;i<count;i++) {
            Candidate sheet = candidates[i];
            if (!sheet.geometric || sheet.weak < .78 || sheet.support < .91
                    || sheet.area < selected.area*.70 || !Detector.encloses(selected.q,sheet.q)) continue;
            if (commonCorners(selected.q,sheet.q) >= 2 && brightRim(sheet.q,17)) return sheet.q;
        }
        return null;
    }

    private static int commonCorners(Quad q,Quad candidate) {
        Quad aligned=candidate.alignTo(q);
        int matches=0;
        for(int k=0;k<4;k++)
            if (Math.hypot(aligned.x(k)-q.x(k),aligned.y(k)-q.y(k))<.038) matches++;
        return matches;
    }

    // A fully contained panel might be a picture, label or table. A new white sheet must
    // actually cross the underlying paper edge and have a strong perimeter of its own.
    private Quad crossingSheet(Quad selected) {
        double area = Quad.area(selected.coordinates());
        if (area < .23) return null;
        boolean outer = false;
        int conflicting = 0, uncertain = 0;
        for (int i=0;i<count;i++) {
            Candidate c = candidates[i];
            double distance=c.q.polygonDistance(selected);
            if (c.geometric && c.weak>.62 && c.support>.83 && distance<.035) outer=true;
            if (!c.geometric && !c.rotated && distance<.04 && c.weak<.50 && c.support<.83) uncertain++;
            if (!c.geometric && !c.rotated && distance>.07 && c.weak<.45
                    && c.area>area*.64 && c.area<area*1.25) conflicting++;
        }
        if ((!outer || conflicting<2) && uncertain<2) return null;
        Quad front=detector.brightLayer();
        if (front==null || !Detector.plausible(front,width,height)) return null;
        double ratio=Quad.area(front.coordinates())/area;
        if (ratio<.32 || ratio>.91 || shortSide(front)<.46) return null;
        Candidate sheet = new Candidate(front,1,1,true,false);
        if (sheet.support<.76 || sheet.weak<.40 || sheet.shape<.68) return null;
        if (uncertain>=2 && ratio>=.70 && Detector.encloses(selected,front)
                && commonCorners(selected,front)>=2 && brightRim(front,17)) return front.alignTo(selected);
        if (!outer || conflicting<2) return null;
        int protruding=0, inside=0;
        for (int corner=0;corner<4;corner++) {
            double nearest=1;
            for(int i=0;i<4;i++) {
                int j=(i+1)&3;
                double dx=selected.x(j)-selected.x(i),dy=selected.y(j)-selected.y(i);
                double cross=dx*(front.y(corner)-selected.y(i))-dy*(front.x(corner)-selected.x(i));
                nearest=Math.min(nearest,cross/Math.hypot(dx,dy));
            }
            if (nearest<-.075) return null;
            if (nearest<-.012) protruding++;
            if (nearest>.06) inside++;
        }
        if (protruding==0 || inside<2) return null;
        if (!brightRim(front,13)) return null;
        return front.alignTo(selected);
    }

    private boolean brightRim(Quad q, int required) {
        float[] p=q.pixels(width,height);
        for (int i=0;i<8;i+=2) {
            int j=(i+2)&7, votes=0;
            double dx=p[j]-p[i], dy=p[j+1]-p[i+1], scale=Math.max(2.5,Math.min(width,height)*.012)/Math.hypot(dx,dy);
            double nx=-dy*scale, ny=dx*scale;
            for (int s=0;s<24;s++) {
                double t=.06+.88*(s+.5)/24, x=p[i]+t*dx, y=p[i+1]+t*dy;
                int ax=(int)(x+nx),ay=(int)(y+ny),bx=(int)(x-nx),by=(int)(y-ny);
                if (ax<0 || bx<0 || ay<0 || by<0 || ax>=width || bx>=width || ay>=height || by>=height) continue;
                int in=PaperTone.gray(colors[ay*width+ax]),out=PaperTone.gray(colors[by*width+bx]);
                if (in<140 || in-out<10) {
                    int innerX=(int)(x+nx*2.5), innerY=(int)(y+ny*2.5);
                    if (innerX>=0 && innerY>=0 && innerX<width && innerY<height)
                        in=Math.max(in,PaperTone.gray(colors[innerY*width+innerX]));
                }
                if (in>=140 && in-out>=10) votes++;
            }
            if (votes < required) return false;
        }
        return true;
    }

    Quad best() {
        Candidate best = null;
        double top = -1;
        for (int i=0;i<count;i++) {
            double score = candidates[i].score();
            if (score > top) { top=score; best=candidates[i]; }
        }
        if (best == null) return null;
        // Similar-sized, incompatible, high-confidence rectangles are commonly overlapping sheets.
        for (int i=0;i<count;i++) {
            Candidate other=candidates[i];
            if (other==best || other.geometric || best.geometric || Math.min(best.minimum,other.minimum)<.72)
                continue;
            double relative=Math.min(best.area, other.area)/Math.max(best.area, other.area);
            if (relative>.85 && best.q.polygonDistance(other.q)>.18
                    && !Detector.encloses(best.q,other.q) && !Detector.encloses(other.q,best.q)) return null;
        }
        if (!best.geometric && best.weak < .15 && best.support < .40 && best.minimum < .65) return null;
        upperSheet = topSheet(best);
        return upperSheet != null ? upperSheet : best.q;
    }
}
