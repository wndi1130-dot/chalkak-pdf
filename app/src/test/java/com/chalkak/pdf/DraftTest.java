package com.chalkak.pdf;

import java.util.*;

import static com.chalkak.pdf.JpegPdfTest.check;

final class DraftTest {
    static void run() {
        Random random = new Random(518);
        Draft d = Draft.EMPTY;
        List<String> expected = new ArrayList<>();
        for (int step = 0; step < 2500; step++) {
            Draft original = d;
            List<Page> before = new ArrayList<>(original.pages);
            int op = expected.isEmpty() ? 0 : random.nextInt(5);
            if (op == 0 && expected.size() < Draft.LIMIT) {
                Page page = new Page(new UUID(0, step).toString(), null, Quad.FULL, 0, Page.Tone.COLOR, false);
                d = d.add(page);
                expected.add(page.id);
                check(d.index == d.size() - 1, "Wrong addition position");
            } else if (op == 1) {
                expected.remove(d.index);
                d = d.remove();
            } else if (op == 2) {
                int target = random.nextInt(expected.size());
                expected.add(target, expected.remove(d.index));
                d = d.move(target);
            } else if (op == 3) {
                d = d.select(random.nextInt(expected.size()));
            } else {
                d = d.replace(d.current().rotate());
            }
            check(d.size() == expected.size(), "Missing page");
            for (int i = 0; i < expected.size(); i++) check(expected.get(i).equals(d.pages.get(i).id), "Page drift");
            check(before.equals(original.pages), "Draft changed before commit");
            if (d.size() > 0) check(d.current().id.equals(expected.get(d.index)), "Lost selection");
        }
        boolean rejected = false;
        try { new Page("../outside", null, Quad.FULL, 0, Page.Tone.COLOR, false); }
        catch (IllegalArgumentException valid) { rejected = true; }
        check(rejected, "Invalid file name");
        System.out.println("PASS drafts: 2,500 mixed page operations and invalid path");
    }
}
