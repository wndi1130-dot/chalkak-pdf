package com.chalkak.pdf;

import java.util.UUID;

public final class BlurReviewTest {
    public static void main(String[] args) { run(); }

    static void run() {
        Quad page = new Quad(.1f,.1f,.9f,.1f,.9f,.9f,.1f,.9f);
        Quad moved = page.move(2,.87f,.85f);
        Page blurry = new Page(UUID.randomUUID().toString(), page, page, 0, Page.Tone.PAPER, true, true);
        boolean keptWarning = blurry.crop(page).needsCheck() && blurry.crop(moved).needsCheck();
        boolean keptConfirmation = !blurry.checked().crop(moved).needsCheck()
                && !blurry.checked().crop(page).needsCheck();
        System.out.println("Blur review: warning kept=" + keptWarning + ", confirmation kept=" + keptConfirmation);
        if (!keptWarning || !keptConfirmation) throw new AssertionError("The crop edit changed focus review");
        Page clear = new Page(blurry.id, page, page, 0, Page.Tone.PAPER, false, true);
        if (clear.crop(moved).needsCheck() || clear.crop(page).needsCheck())
            throw new AssertionError("Manual boundary acceptance did not clear boundary flag");
    }
}
