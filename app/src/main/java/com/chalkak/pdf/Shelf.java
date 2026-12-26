package com.chalkak.pdf;

import android.content.Context;
import android.util.AtomicFile;

import java.io.*;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Owned by the single document worker. Commit the page index before pruning any previous JPEG. */
final class Shelf {
    private static final int VERSION = 3;
    final File directory;
    private final AtomicFile index;

    private final Context context;
    private final boolean persistent;

    Shelf(Context context) { this(context, new File(context.getNoBackupFilesDir(), "scans"), false); }

    Shelf(File directory) { this(null, directory, false); }

    Shelf(Context context, File directory) { this(context, directory, false); }

    private Shelf(Context context, File directory, boolean persistent) {
        this.context = context == null || context.getApplicationContext() == null ? context : context.getApplicationContext();
        this.directory = directory;
        this.persistent = persistent;
        index = new AtomicFile(new File(directory, "draft"));
    }

    Shelf archive() { return new Shelf(context, new File(directory, "kept"), true); }

    boolean sameExport(String revision) throws IOException {
        if (persistent) return true;
        Draft live = read();
        return live.size() == 0 || (revision != null && revision.equals(live.revision()));
    }

    void afterExport() {
        if (persistent) return;
        try { clear(); }
        catch (IOException ignored) { /* The published PDF is valid. The draft is safe to retry. */ }
    }

    // Copy first, commit the archive next, and only then retire the working draft.
    Draft store(Draft incoming, Shelf working) throws IOException {
        if (!persistent || working.persistent || incoming.size() == 0) throw new IOException("Invalid archive operation");
        Draft existing = read();
        Draft next = existing.appendUnique(incoming);
        for (Page page : incoming.excluding(existing).pages) {
            File src = working.source(page);
            File dest = source(page);
            long size = src.length();
            if (size == 0) throw new IOException("Missing page");
            atomic(new AtomicFile(dest), out -> {
                try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(src))) {
                    byte[] buffer = new byte[65536];
                    for (int n; (n = input.read(buffer)) != -1;) out.write(buffer, 0, n);
                }
            });
            if (dest.length() != size) throw new IOException("Incomplete archive copy");
        }
        save(next);
        Draft confirmed = read();
        if (confirmed.size() != next.size() || incoming.excluding(confirmed).size() != 0)
            throw new IOException("Archive commit failed");
        // If this cleanup is interrupted, restoreWorking discards the duplicate references on restart.
        try { working.clear(); }
        catch (IOException ignored) {
            // Already committed and verified. Reconciliation handles a full disk without duplicating this batch.
        }
        return confirmed;
    }

    Draft restoreWorking(Draft stored) throws IOException {
        if (persistent) throw new IOException("Expected a draft");
        Draft original = read();
        Draft restored = original.excluding(stored);
        if (restored != original) save(restored);
        prune(restored);
        return restored;
    }

    File source(Page page) { return new File(directory, page.id + ".jpg"); }

    interface Writer { void write(DataOutputStream stream) throws IOException; }

    static void atomic(AtomicFile dest, Writer action) throws IOException {
        FileOutputStream raw = dest.startWrite();
        try {
            DataOutputStream stream = new DataOutputStream(new BufferedOutputStream(raw));
            action.write(stream);
            stream.flush();
            raw.getFD().sync();
            dest.finishWrite(raw);
        } catch (IOException | RuntimeException | Error e) {
            dest.failWrite(raw);
            throw e;
        }
    }

    Page prepare(byte[] jpeg) throws IOException { return prepare(jpeg, null, false); }

    Page fromPdf(byte[] jpeg) throws IOException {
        String id = writePhoto(jpeg);
        return new Page(id, Quad.FULL, Quad.FULL, 0, Page.Tone.COLOR, false);
    }

    private String writePhoto(byte[] jpeg) throws IOException {
        String id = UUID.randomUUID().toString();
        AtomicFile photo = new AtomicFile(new File(directory, id + ".jpg"));
        atomic(photo, stream -> stream.write(jpeg));
        return id;
    }

    private Page prepare(byte[] jpeg, Quad hint, boolean recovered) throws IOException {
        String id = writePhoto(jpeg);
        return Imaging.analyze(context, new File(directory, id + ".jpg"), id, hint, recovered);
    }

    Draft capture(Draft prev, boolean replace, byte[] jpeg) throws IOException {
        return capture(prev, replace, jpeg, null);
    }

    Draft capture(Draft prev, boolean replace, byte[] jpeg, Quad hint) throws IOException {
        return capture(prev, replace, jpeg, hint, false);
    }

    Draft capture(Draft prev, boolean replace, byte[] jpeg, Quad hint, boolean recovered) throws IOException {
        Page p = prepare(jpeg, hint, recovered);
        try {
            if (recovered) p = new Page(p.id, p.detected, p.crop, p.turns, p.tone, p.blurry, true);
            // Retaking an empty draft adds a page instead of replacing a missing one.
            boolean replacing = replace && prev.size() > 0;
            Draft next = replacing ? prev.replace(p) : prev.add(p);
            save(next);
            return next;
        } catch (IOException | RuntimeException | Error e) {
            source(p).delete();
            throw e;
        }
    }

    void save(Draft draft) throws IOException {
        if (!persistent && draft.size() > Draft.LIMIT) throw new IOException("Draft limit");
        atomic(index, s -> {
            s.writeInt(VERSION);
            s.writeInt(draft.index);
            s.writeInt(draft.size());
            for (Page p : draft.pages) {
                s.writeUTF(p.id);
                s.writeBoolean(p.detected != null);
                if (p.detected != null) for (float v : p.detected.coordinates()) s.writeFloat(v);
                for (float v : p.crop.coordinates()) s.writeFloat(v);
                s.writeInt(p.turns);
                s.writeUTF(p.tone.name());
                s.writeBoolean(p.blurry);
                s.writeBoolean(p.review);
                s.writeBoolean(p.checked);
                s.writeBoolean(p.priorCrop != null);
                if (p.priorCrop != null) {
                    for (float v : p.priorCrop.coordinates()) s.writeFloat(v);
                    s.writeUTF(p.priorTone.name());
                    s.writeBoolean(p.priorReview);
                    s.writeBoolean(p.priorChecked);
                }
            }
        });
    }

    private Quad quad(DataInputStream in) throws IOException {
        float[] xy = new float[8];
        for (int i = 0; i < 8; i++) xy[i] = in.readFloat();
        return new Quad(xy);
    }

    Draft read() throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(index.openRead()))) {
            int version = in.readInt();
            if (version < 1 || version > VERSION) throw new IOException("Unknown draft format");
            int selected = in.readInt(), n = in.readInt();
            if (n < 0 || n > (persistent ? Draft.ARCHIVE_CAPACITY : Draft.LIMIT)) throw new IOException("Invalid page count");
            ArrayList<Page> pages = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String id = in.readUTF();
                Quad detected = in.readBoolean() ? quad(in) : null, crop = quad(in);
                int turns = in.readInt();
                Page.Tone tone = Page.Tone.valueOf(in.readUTF());
                boolean blurry = in.readBoolean(), review = version >= 2 ? in.readBoolean() : detected == null;
                boolean checked = version >= 3 && in.readBoolean();
                boolean hasPrior = version >= 3 && in.readBoolean();
                Quad prior = hasPrior ? quad(in) : null;
                Page.Tone priorTone = hasPrior ? Page.Tone.valueOf(in.readUTF()) : null;
                boolean priorReview = hasPrior && in.readBoolean();
                boolean priorChecked = hasPrior && in.readBoolean();
                Page page = new Page(id, detected, crop, turns, tone, blurry, review, checked,
                        prior, priorTone, priorReview, priorChecked);
                if (!source(page).isFile()) throw new IOException("Original photo unavailable");
                pages.add(page);
            }
            return new Draft(pages, selected);
        } catch (FileNotFoundException e) {
            if (index.getBaseFile().exists() || new File(directory, "draft.bak").exists()) throw e;
            return Draft.EMPTY;
        } catch (IllegalArgumentException e) { throw new IOException("Invalid draft", e); }
    }

    void prune(Draft keep) {
        Set<String> active = new HashSet<>();
        for (Page p : keep.pages) active.add(source(p).getName());
        File[] files = directory.listFiles();
        if (files != null) for (File f : files) {
            String name = f.getName();
            if (name.matches("[a-f0-9-]{36}\\.jpg(\\.new)?") && !active.contains(name)) f.delete();
        }
    }

    void clear() throws IOException {
        index.delete();
        if (index.getBaseFile().exists() || new File(directory, "draft.bak").exists())
            throw new IOException("Could not retire draft");
        prune(Draft.EMPTY);
    }
}
