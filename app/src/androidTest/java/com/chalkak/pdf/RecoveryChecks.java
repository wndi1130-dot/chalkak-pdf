package com.chalkak.pdf;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.AtomicFile;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static android.provider.MediaStore.MediaColumns.*;
import static com.chalkak.pdf.DeviceChecks.check;

final class RecoveryChecks {
    @SuppressWarnings("deprecation")
    static boolean existsIncludingPending(ContentResolver resolver, Uri uri) throws IOException {
        String[] columns = {IS_PENDING};
        Cursor c;
        if (Build.VERSION.SDK_INT >= 30) {
            Bundle args = new Bundle();
            args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
            c = resolver.query(uri, columns, args, null);
        } else c = resolver.query(MediaStore.setIncludePending(uri), columns, null, null, null);
        if (c == null) throw new IOException("Cannot verify pending item");
        try { return c.moveToFirst(); } finally { c.close(); }
    }

    static void run(DeviceChecks test) throws Exception {
        Context context = test.getTargetContext();
        ContentResolver resolver = context.getContentResolver();
        File dir = new File(context.getNoBackupFilesDir(), "recovery-tests");
        Shelf shelf = new Shelf(dir);
        Library lib = new Library(resolver, shelf);
        List<String> problems = new ArrayList<>();
        AtomicFile journal = new AtomicFile(new File(dir, "export"));
        Uri savedUri = null;
        try {
            journal.delete();
            Draft draft = shelf.capture(Draft.EMPTY, false, DeviceChecks.fixture(1));
            File index = new File(dir, "draft");
            File bak = new File(dir, "draft.bak");
            // Simulate the previous release's page record without the review flag.
            Page beforeUpgrade = draft.current();
            Shelf.atomic(new AtomicFile(index), out -> {
                out.writeInt(1);
                out.writeInt(0);
                out.writeInt(1);
                out.writeUTF(beforeUpgrade.id);
                out.writeBoolean(false);
                for (float edge : beforeUpgrade.crop.coordinates()) out.writeFloat(edge);
                out.writeInt(beforeUpgrade.turns);
                out.writeUTF(beforeUpgrade.tone.name());
                out.writeBoolean(beforeUpgrade.blurry);
            });
            check(shelf.read().current().id.equals(beforeUpgrade.id), "Legacy draft not readable");
            check(index.renameTo(bak), "create legacy backup-only window");
            if (shelf.read().size() != 1) problems.add("backup-only draft");
            Shelf.atomic(new AtomicFile(index), out -> {
                out.writeInt(2);
                out.writeInt(0);
                out.writeInt(1);
                out.writeUTF(beforeUpgrade.id);
                out.writeBoolean(false);
                for (float edge : beforeUpgrade.crop.coordinates()) out.writeFloat(edge);
                out.writeInt(beforeUpgrade.turns);
                out.writeUTF(beforeUpgrade.tone.name());
                out.writeBoolean(false);
                out.writeBoolean(true);
            });
            check(shelf.read().current().needsCheck(), "Prior release did not retain warning");
            if (bak.exists()) check(bak.renameTo(index), "restore fixture");
            for (boolean legacy : new boolean[]{false, true}) {
                ContentValues info = new ContentValues();
                info.put(DISPLAY_NAME, "chalkak-pending-test.pdf");
                info.put(RELATIVE_PATH, Library.FOLDER);
                info.put(MIME_TYPE, "application/pdf");
                info.put(IS_PENDING, 1);
                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, info);
                check(uri != null, "create pending row");
                try {
                    Shelf.atomic(journal, out -> { out.writeUTF(uri.toString()); out.writeInt(1); });
                    if (legacy) check(journal.getBaseFile().renameTo(new File(dir, "export.bak")), "backup journal");
                    check(lib.recover() == null, "unpublished file exposed");
                    if (existsIncludingPending(resolver, uri)) problems.add(legacy ? "backup-only journal" : "pending row");
                    check(shelf.read().size() == 1, "pending rollback lost original");
                } finally {
                    if (existsIncludingPending(resolver, uri)) resolver.delete(uri, null, null);
                    journal.delete();
                }
            }
            Library.Saved saved = lib.save(draft, n -> {});
            savedUri = saved.uri;
            Library.Saved recovered = new Library(resolver, shelf).recover();
            if (recovered == null || !recovered.uri.equals(saved.uri)) problems.add("undelivered export");
            check(shelf.read().size() == 0, "export draft not cleared");
            Draft later = shelf.capture(Draft.EMPTY, false, DeviceChecks.fixture(2));
            if (lib.recover() != null || !shelf.source(later.current()).isFile()
                    || shelf.read().size() != 1) problems.add("older export replaced a later draft");
            boolean invalidNameRejected = false;
            try { lib.rename(saved, "a\r\nb"); }
            catch (IOException rejected) { invalidNameRejected = true; }
            if (!invalidNameRejected) problems.add("line break in file name");
            boolean trailingDotRejected = false;
            try { lib.rename(saved, "보고서."); }
            catch (IOException rejected) { trailingDotRejected = true; }
            if (!trailingDotRejected) problems.add("trailing dot in file name");
            // Truncated export journal must self-heal instead of blocking future saves forever.
            Shelf.atomic(journal, out -> out.writeByte(0x00));
            check(lib.recover() == null && !journal.getBaseFile().exists(), "corrupt journal blocked recovery");
            // Long receipt PDF cover must stay bounded instead of allocating a 14400px bitmap.
            Shelf receiptShelf = new Shelf(new File(dir, "cover-test"));
            Library receiptLib = new Library(resolver, receiptShelf);
            Uri receiptUri = null;
            try {
                android.graphics.Bitmap strip = android.graphics.Bitmap.createBitmap(180, 7200,
                        android.graphics.Bitmap.Config.ARGB_8888);
                strip.eraseColor(android.graphics.Color.WHITE);
                java.io.ByteArrayOutputStream stripJpg = new java.io.ByteArrayOutputStream();
                check(strip.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, stripJpg), "receipt jpeg");
                strip.recycle();
                Draft receiptDraft = receiptShelf.capture(Draft.EMPTY, false, stripJpg.toByteArray());
                Library.Saved receiptPdf = receiptLib.save(receiptDraft, n -> {});
                receiptUri = receiptPdf.uri;
                android.graphics.Bitmap cover = receiptLib.cover(receiptPdf);
                try {
                    check(Math.max(cover.getWidth(), cover.getHeight()) <= 1600, "long receipt cover not bounded");
                } finally { cover.recycle(); }
            } finally {
                if (receiptUri != null) resolver.delete(receiptUri, null, null);
                receiptLib.acknowledge();
                receiptShelf.clear();
            }
            android.graphics.Bitmap flat = android.graphics.Bitmap.createBitmap(320, 480,
                    android.graphics.Bitmap.Config.ARGB_8888);
            boolean rejected = false;
            try { Imaging.encodeRecovery(flat, 0); }
            catch (IOException blank) { rejected = true; }
            check(rejected && flat.isRecycled(), "Black fallback accepted");
            byte[] input = DeviceChecks.fixture(1);
            android.graphics.Bitmap still = android.graphics.BitmapFactory.decodeByteArray(input, 0, input.length);
            byte[] recoveredBytes = Imaging.encodeRecovery(still, 90);
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(recoveredBytes, 0, recoveredBytes.length, bounds);
            check(still.isRecycled() && bounds.outWidth == 2000 && bounds.outHeight == 1500, "Recovery orientation");
            Draft recoveredFrame = shelf.capture(later, false, recoveredBytes, null, true);
            check(recoveredFrame.size() == 2 && recoveredFrame.current().needsCheck()
                    && !ScanQuality.canKeep(recoveredFrame.current()), "Recovery did not ask for confirmation");
            test.note("Recovery problems: " + problems);
            check(problems.isEmpty(), problems.toString());
        } finally {
            if (savedUri != null) resolver.delete(savedUri, null, null);
            journal.delete();
            shelf.clear();
        }
    }
}
