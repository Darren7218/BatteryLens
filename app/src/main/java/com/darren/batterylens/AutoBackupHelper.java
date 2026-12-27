package com.darren.batterylens;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Automatic weekly SAF backup writer keeping the last 4 copies (zero AndroidX dependencies). */
final class AutoBackupHelper {
    static final long WEEKLY_INTERVAL_MS = 7L * 86_400_000L;
    static final int MAX_COPIES = 4;
    private static final String PREFIX = "BatteryLens-auto-";

    interface Callback {
        void onDone(boolean ok, String note);
    }

    private AutoBackupHelper() { }

    static boolean isDue(Context c, long nowMs) {
        String uri = AppSettings.autoBackupTreeUri(c);
        if (uri == null || uri.isEmpty()) return false;
        long last = AppSettings.autoBackupLastMs(c);
        return last <= 0L || nowMs < last || nowMs - last >= WEEKLY_INTERVAL_MS;
    }

    static void maybeRunOnWorker(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext();
        long now = System.currentTimeMillis();
        if (!isDue(app, now)) return;
        runBackupSync(app, now);
    }

    static void runNowAsync(Context c, Callback callback) {
        Context app = c.getApplicationContext();
        AppWorker.execute(() -> {
            String note = runBackupSync(app, System.currentTimeMillis());
            boolean ok = note != null && note.startsWith("Auto backup saved");
            if (callback != null) AppWorker.postMain(() -> callback.onDone(ok, note));
        });
    }

    private static String runBackupSync(Context app, long nowMs) {
        String treeStr = AppSettings.autoBackupTreeUri(app);
        if (treeStr == null || treeStr.isEmpty()) return "No backup folder selected";
        try {
            Uri treeUri = Uri.parse(treeStr);
            String parentDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
            String fileName = PREFIX + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(nowMs)) + ".json";
            String json = CalibrationStore.buildBackupJsonOnWorker(app);
            if (json == null || json.isEmpty()) return "Could not prepare backup data";

            ContentResolver cr = app.getContentResolver();
            Uri target = DocumentsContract.createDocument(cr, parentUri, "application/json", fileName);
            if (target == null) return "Could not create backup file in folder";
            try (OutputStream os = cr.openOutputStream(target, "wt")) {
                if (os == null) return "Could not open backup output stream";
                os.write(json.getBytes(StandardCharsets.UTF_8));
            }
            pruneOldCopies(cr, treeUri, parentDocId);
            AppSettings.setAutoBackupLastMs(app, nowMs);
            return "Auto backup saved: " + fileName;
        } catch (Exception e) {
            return "Auto backup failed: " + (e.getMessage() != null ? e.getMessage() : "folder permission lost");
        }
    }

    private static void pruneOldCopies(ContentResolver cr, Uri treeUri, String parentDocId) {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        List<DocEntry> found = new ArrayList<>();
        String[] proj = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
        };
        try (Cursor c = cr.query(childrenUri, proj, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String docId = c.getString(0);
                    String name = c.getString(1);
                    long mod = c.getLong(2);
                    if (docId != null && name != null && name.startsWith(PREFIX) && name.endsWith(".json")) {
                        found.add(new DocEntry(docId, name, mod));
                    }
                }
            }
        } catch (Exception ignored) {
            return;
        }
        if (found.size() <= MAX_COPIES) return;
        Collections.sort(found, (a, b) -> {
            int cmp = Long.compare(b.lastModified, a.lastModified);
            return cmp != 0 ? cmp : b.name.compareTo(a.name);
        });
        for (int i = MAX_COPIES; i < found.size(); i++) {
            try {
                Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, found.get(i).docId);
                DocumentsContract.deleteDocument(cr, docUri);
            } catch (Exception ignored) { }
        }
    }

    private static final class DocEntry {
        final String docId;
        final String name;
        final long lastModified;

        DocEntry(String docId, String name, long lastModified) {
            this.docId = docId;
            this.name = name;
            this.lastModified = lastModified;
        }
    }
}
