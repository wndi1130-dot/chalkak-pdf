package com.chalkak.pdf;

import java.util.*;

/** Stable identifiers keep taps independent of view recycling, edits and sorting. */
final class Selection {
    private final LinkedHashSet<String> checked = new LinkedHashSet<>();
    private boolean tapOrder;

    boolean tapOrder() { return tapOrder; }
    void setTapOrder(boolean value) { tapOrder = value; }
    int size() { return checked.size(); }
    boolean has(Page page) { return checked.contains(page.id); }
    void clear() { checked.clear(); }
    ArrayList<String> ids() { return new ArrayList<>(checked); }

    boolean toggle(Page page) {
        if (checked.remove(page.id)) return true;
        if (checked.size() == Draft.LIMIT) return false;
        checked.add(page.id);
        return true;
    }

    void all(Draft archive) {
        if (archive.size() > Draft.LIMIT) throw new IllegalArgumentException("Select a smaller set");
        checked.clear();
        for (Page page : archive.pages) checked.add(page.id);
    }

    void restore(Draft archive, List<String> ids) {
        checked.clear();
        if (ids == null) return;
        Set<String> existing = new HashSet<>();
        for (Page p : archive.pages) existing.add(p.id);
        for (String id : ids) if (existing.contains(id) && size() < Draft.LIMIT) checked.add(id);
    }

    Draft chosen(Draft archive) {
        List<Page> pages = new ArrayList<>();
        if (tapOrder) {
            Map<String, Page> map = new HashMap<>();
            for (Page p : archive.pages) if (has(p)) map.put(p.id, p);
            for (String id : checked) if (map.containsKey(id)) pages.add(map.get(id));
        } else {
            for (Page p : archive.pages) if (has(p)) pages.add(p);
        }
        return new Draft(pages, 0);
    }

    Draft remaining(Draft archive) {
        List<Page> pages = new ArrayList<>();
        for (Page p : archive.pages) if (!has(p)) pages.add(p);
        return new Draft(pages, 0);
    }
}
