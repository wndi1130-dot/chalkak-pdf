package com.chalkak.pdf;

/** Keep a one-frame jump out of the viewfinder, but never reuse it to crop a later photo. */
final class OutlineTracker {
    private Quad shown;
    private Quad pending;
    private long lastSeen;
    private int stable;
    private int missed;

    void reset() {
        shown = pending = null;
        lastSeen = 0;
        stable = missed = 0;
    }

    boolean tryMask() { return missed > 0 && missed % 3 == 1; }

    Quad update(Quad candidate, long now) {
        if (shown != null && (now < lastSeen || now-lastSeen > 1400)) reset();
        if (candidate == null) {
            stable = 0;
            pending = null;
            if (++missed >= 3) shown = null;
            return shown;
        }
        missed = 0;
        double distance = shown == null ? 1 : shown.distance(candidate);
        if (shown != null && stable >= 2 && distance > .13 && pending == null) {
            pending = candidate;
            return shown;
        }
        if (pending != null && distance > .13 && pending.distance(candidate) > .065) {
            // The phone is moving. Discard the old lock and follow the current sheet.
            stable = 0;
        }
        pending = null;
        stable = distance < .035 ? stable + 1 : 1;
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
