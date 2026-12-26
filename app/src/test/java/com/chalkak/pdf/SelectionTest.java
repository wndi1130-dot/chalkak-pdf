package com.chalkak.pdf;

import java.util.*;
import static com.chalkak.pdf.JpegPdfTest.check;

final class SelectionTest {
    static void run() {
        List<Page> records = new ArrayList<>();
        for (int i = 0; i < 102; i++)
            records.add(new Page(new UUID(2, i).toString(), Quad.FULL, Quad.FULL, 0, Page.Tone.PAPER, false));
        Draft kept = Draft.EMPTY;
        for (Page p : records) {
            Draft previous = Draft.EMPTY.add(p);
            kept = kept.appendUnique(previous).appendUnique(previous);
            check(previous.excluding(kept).size() == 0, "Duplicate after interrupted archive");
        }
        check(kept.size() == 102, "Archive truncated at PDF limit");
        Selection s = new Selection();
        s.toggle(records.get(3));
        s.toggle(records.get(1));
        check(s.chosen(kept).current() == records.get(1), "Default order");
        s.setTapOrder(true);
        check(s.chosen(kept).current() == records.get(3), "Tap order");
        Draft afterEdit = kept.select(3).replace(records.get(3).rotate());
        check(s.chosen(afterEdit).current().turns == 1 && kept.pages.get(3).turns == 0, "Edited selection");
        ArrayList<String> ids = s.ids();
        s.clear();
        s.restore(afterEdit, ids);
        check(s.chosen(afterEdit).size() == 2 && s.remaining(afterEdit).size() == 100, "Lost selection");
        check(s.chosen(afterEdit).current().turns == 1, "Restored order");
        s.clear();
        for (int i = 0; i < 100; i++) check(s.toggle(records.get(i)), "Valid selection rejected");
        check(!s.toggle(records.get(100)) && s.size() == 100, "PDF limit bypassed");
        check(s.toggle(records.get(1)) && s.toggle(records.get(101)), "Replace selected item");
        Draft small = new Draft(records.subList(0, 12), 0);
        s.all(small);
        check(s.chosen(small).size() == 12 && s.remaining(small).size() == 0, "All");
        System.out.println("PASS tray: merge, replay, two orderings, edits, restore, selection limit and deletion");
    }
}
