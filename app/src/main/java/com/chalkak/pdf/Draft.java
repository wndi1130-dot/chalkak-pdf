package com.chalkak.pdf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Draft {
    static final int LIMIT = 100;
    static final int ARCHIVE_CAPACITY = 10000;
    static final Draft EMPTY = new Draft(Collections.emptyList(), 0);
    final List<Page> pages;
    final int index;

    Draft(List<Page> pages, int selected) {
        if (pages.size() > ARCHIVE_CAPACITY || selected < 0 || selected >= Math.max(1, pages.size()))
            throw new IllegalArgumentException("Page out of range");
        this.pages = Collections.unmodifiableList(new ArrayList<>(pages));
        index = selected;
    }

    int checksNeeded() {
        int total = 0;
        for (Page p : pages) if (p.needsCheck()) total++;
        return total;
    }

    int position(String id) {
        for (int i=0;i<pages.size();i++) if (pages.get(i).id.equals(id)) return i;
        return -1;
    }

    String revision() {
        StringBuilder key = new StringBuilder();
        for (Page p : pages) {
            key.append(p.id).append('/').append(p.turns).append('/').append(p.tone.name());
            for (float c : p.crop.coordinates()) key.append('/').append(Float.floatToIntBits(c));
            key.append('|');
        }
        return key.toString();
    }

    // Export-only view. Page ids, order, manual crops, turns and the stored archive stay intact.
    Draft cleanCopy() {
        if (size() > LIMIT) throw new IllegalArgumentException("Too many pages to export");
        List<Page> copy = new ArrayList<>(pages.size());
        for (Page page : pages) copy.add(page.tone(Page.Tone.CLEAN));
        return new Draft(copy, index);
    }

    int size() { return pages.size(); }
    Page current() { return pages.get(index); }
    Draft select(int i) { return new Draft(pages, i); }

    Draft add(Page p) {
        if (size() >= LIMIT) throw new IllegalArgumentException("Draft limit");
        List<Page> next = new ArrayList<>(pages);
        next.add(p);
        return new Draft(next, next.size() - 1);
    }

    Draft appendUnique(Draft incoming) {
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (Page p : pages) ids.add(p.id);
        List<Page> next = new ArrayList<>(pages);
        for (Page p : incoming.pages) if (ids.add(p.id)) next.add(p);
        return new Draft(next, 0);
    }

    Draft excluding(Draft saved) {
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (Page p : saved.pages) ids.add(p.id);
        List<Page> next = new ArrayList<>();
        for (Page p : pages) if (!ids.contains(p.id)) next.add(p);
        if (next.size() == pages.size()) return this;
        return new Draft(next, Math.min(index, Math.max(0, next.size() - 1)));
    }

    Draft replace(Page p) {
        if (pages.isEmpty()) throw new IllegalStateException("Empty draft");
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
        if (pages.isEmpty() || to < 0 || to >= pages.size())
            throw new IllegalArgumentException("Page out of range");
        List<Page> next = new ArrayList<>(pages);
        next.add(to, next.remove(index));
        return new Draft(next, to);
    }
}
