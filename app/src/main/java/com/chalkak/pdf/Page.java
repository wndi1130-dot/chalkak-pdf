package com.chalkak.pdf;

import java.util.UUID;

/** The original JPEG remains unchanged until the draft is discarded or exported. */
final class Page {
    enum Tone {
        PAPER("문서"), COLOR("원본색"), MONO("흑백"), CLEAN("서류 정리");
        final String title;
        Tone(String title) { this.title = title; }
    }

    final String id;
    final Quad detected;
    final Quad crop;
    final int turns;
    final Tone tone;
    final boolean blurry;
    final boolean review;
    final boolean checked;
    final Quad priorCrop;
    final Tone priorTone;
    final boolean priorReview, priorChecked;

    Page(String id, Quad detected, Quad crop, int turns, Tone tone, boolean blurry) {
        this(id, detected, crop, turns, tone, blurry, false);
    }

    Page(String id, Quad detected, Quad crop, int turns, Tone tone, boolean blurry, boolean review) {
        this(id, detected, crop, turns, tone, blurry, review, false, null, null, false, false);
    }

    Page(String id, Quad detected, Quad crop, int turns, Tone tone, boolean blurry, boolean review,
         boolean checked, Quad priorCrop, Tone priorTone, boolean priorReview, boolean priorChecked) {
        if ((priorCrop == null) != (priorTone == null)) throw new IllegalArgumentException("Incomplete restore point");
        if (!UUID.fromString(id).toString().equals(id) || crop == null || tone == null
                || turns < 0 || turns > 3) throw new IllegalArgumentException("Invalid page");
        this.id = id;
        this.detected = detected;
        this.crop = crop;
        this.turns = turns;
        this.tone = tone;
        this.blurry = blurry;
        this.review = review;
        this.checked = checked;
        this.priorCrop = priorCrop;
        this.priorTone = priorTone;
        this.priorReview = priorReview;
        this.priorChecked = priorChecked;
    }

    boolean needsCheck() { return !checked && (review || blurry); }
    boolean canCompare() { return priorCrop != null || !crop.equals(Quad.FULL) || tone != Tone.COLOR; }

    Page checked() {
        return new Page(id, detected, crop, turns, tone, blurry, review, true, priorCrop, priorTone, priorReview, priorChecked);
    }

    Page wholeOrPrevious() {
        if (priorCrop != null)
            return new Page(id, detected, priorCrop, turns, priorTone, blurry, priorReview, priorChecked, null, null, false, false);
        if (!canCompare()) return this;
        return new Page(id, detected, Quad.FULL, turns, Tone.COLOR, blurry, false, checked, crop, tone, review, checked);
    }

    Page crop(Quad quad) {
        // Applying a boundary settles its geometry, never a separate blur warning.
        boolean unchanged = quad.equals(crop);
        return new Page(id, detected, quad, turns, tone, blurry, false, checked,
                unchanged ? priorCrop : null, unchanged ? priorTone : null,
                unchanged && priorReview, unchanged && priorChecked);
    }

    Page rotate() {
        return new Page(id, detected, crop, (turns + 1) % 4, tone, blurry, review,
                checked, priorCrop, priorTone, priorReview, priorChecked);
    }

    Page tone(Tone value) {
        return new Page(id, detected, crop, turns, value, blurry, review,
                checked, priorCrop, priorTone, priorReview, priorChecked);
    }
}
