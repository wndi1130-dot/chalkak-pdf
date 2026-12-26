package com.chalkak.pdf;

/** Keep a one-frame jump out of the viewfinder, but never reuse it to crop a later photo. */
final class OutlineTracker {
    private Quad shown;
    private Quad pending;
    private Quad anchor;
    private long lastSeen;
    private int stable;
    private int missed;

    void reset() {
        shown = pending = anchor = null;
        lastSeen = 0;
        stable = missed = 0;
    }

    boolean tryMask() { return missed > 0 && missed % 3 == 1; }

    Quad update(Quad candidate, long now) {
        if (shown != null && (now < lastSeen || now-lastSeen > 1400)) reset();
        if (candidate == null) {
            stable = 0;
            pending = null;
            anchor = null;
            if (++missed >= 3) shown = null;
            return shown;
        }
        missed = 0;
        double distance = shown == null ? 1 : shown.distance(candidate);
        if (shown != null && stable >= 2 && distance > .13 && pending == null) {
            pending = candidate;
            return shown;
        }
        pending = null;
        // Track total drift from the streak start so steady panning breaks lock while 1-frame jumps recover cleanly.
        double drift = anchor == null ? 1 : anchor.distance(candidate);
        if (distance < .035 && drift < .035) {
            stable++;
        } else {
            stable = 1;
            anchor = candidate;
        }
        lastSeen = now;
        shown = distance < .12 ? shown.blend(candidate, .55f) : candidate;
        return shown;
    }

    Quad atShutter(long now) {
        return missed == 0 && pending == null && now >= lastSeen && now-lastSeen <= 1200 ? shown : null;
    }

    Quad confirmed(long now) {
        return stable >= 2 && pending == null && now >= lastSeen && now-lastSeen <= 1400 ? shown : null;
    }
}
