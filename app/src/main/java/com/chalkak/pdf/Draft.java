package com.chalkak.pdf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Draft {
    static final int LIMIT = 100;
    static final Draft EMPTY = new Draft(Collections.emptyList(), 0);
    final List<Page> pages;
    final int index;

    Draft(List<Page> pages, int selected) {
        if (pages.size() > LIMIT || selected < 0 || selected >= Math.max(1, pages.size()))
            throw new IllegalArgumentException("Page out of range");
        this.pages = Collections.unmodifiableList(new ArrayList<>(pages));
        index = selected;
    }

    int size() { return pages.size(); }
    Page current() { return pages.get(index); }
    Draft select(int i) { return new Draft(pages, i); }

    Draft add(Page p) {
        List<Page> next = new ArrayList<>(pages);
        next.add(p);
        return new Draft(next, next.size() - 1);
    }

    Draft replace(Page p) {
        List<Page> next = new ArrayList<>(pages);
        next.set(index, p);
        return new Draft(next, index);
    }

    Draft remove() {
        List<Page> next = new ArrayList<>(pages);
        next.remove(index);
        return new Draft(next, Math.max(0, Math.min(index, next.size() - 1)));
    }

    Draft move(int to) {
        List<Page> next = new ArrayList<>(pages);
        next.add(to, next.remove(index));
        return new Draft(next, to);
    }
}
