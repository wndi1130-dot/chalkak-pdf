package com.chalkak.pdf;

import java.util.UUID;

/** The original JPEG remains unchanged until the draft is discarded or exported. */
final class Page {
    enum Tone {
        PAPER("문서"), COLOR("원본"), MONO("흑백");
        final String title;
        Tone(String title) { this.title = title; }
    }

    final String id;
    final Quad detected;
    final Quad crop;
    final int turns;
    final Tone tone;
    final boolean blurry;

    Page(String id, Quad detected, Quad crop, int turns, Tone tone, boolean blurry) {
        if (!UUID.fromString(id).toString().equals(id) || crop == null || tone == null
                || turns < 0 || turns > 3) throw new IllegalArgumentException("Invalid page");
        this.id = id;
        this.detected = detected;
        this.crop = crop;
        this.turns = turns;
        this.tone = tone;
        this.blurry = blurry;
    }

    Page crop(Quad quad) { return new Page(id, detected, quad, turns, tone, blurry); }
    Page rotate() { return new Page(id, detected, crop, (turns + 1) % 4, tone, blurry); }
    Page tone(Tone value) { return new Page(id, detected, crop, turns, value, blurry); }
}
