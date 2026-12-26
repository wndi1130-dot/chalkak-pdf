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
    private static final int VERSION = 1;
    final File directory;
    private final AtomicFile index;

    Shelf(Context context) { this(new File(context.getNoBackupFilesDir(), "scans")); }

    Shelf(File directory) {
        this.directory = directory;
        this.index = new AtomicFile(new File(directory, "draft"));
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

    Draft capture(Draft prev, boolean replace, byte[] jpeg) throws IOException {
        String id = UUID.randomUUID().toString();
        AtomicFile photo = new AtomicFile(new File(directory, id + ".jpg"));
        atomic(photo, stream -> stream.write(jpeg));
        Page p = Imaging.analyze(photo.getBaseFile(), id);
        Draft next = replace ? prev.replace(p) : prev.add(p);
        save(next);
        return next;
    }

    void save(Draft draft) throws IOException {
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
            if (in.readInt() != VERSION) throw new IOException("Unknown draft format");
            int selected = in.readInt(), n = in.readInt();
            if (n < 0 || n > Draft.LIMIT) throw new IOException("Invalid page count");
            ArrayList<Page> pages = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Page page = new Page(in.readUTF(), in.readBoolean() ? quad(in) : null, quad(in),
                        in.readInt(), Page.Tone.valueOf(in.readUTF()), in.readBoolean());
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
        save(Draft.EMPTY);
        prune(Draft.EMPTY);
    }
}
