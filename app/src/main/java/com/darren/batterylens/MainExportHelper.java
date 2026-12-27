package com.darren.batterylens;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Coordinates SAF exports, restores, weekly auto-backup folder picking, and report sharing. */
final class MainExportHelper {
    static final int REQ_EXPORT_CSV = 77;
    static final int REQ_EXPORT_BACKUP = 78;
    static final int REQ_RESTORE_BACKUP = 79;
    static final int REQ_PICK_BACKUP_TREE = 80;
    private static final int MAX_BACKUP_BYTES = 8 * 1024 * 1024;

    private final MainActivity host;
    private final UiKit ui;

    String pendingExportText;
    boolean pendingBackupExport;
    boolean awaitingDocumentPicker;

    MainExportHelper(MainActivity host, UiKit ui) {
        this.host = host;
        this.ui = ui;
    }

    private static String datedFileName(String prefix, String ext) {
        return prefix + "-" + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()) + "." + ext;
    }

    void exportTrends() {
        TrendStore.requestPoints(host, AppSettings.retentionMs(host), (points, revision) -> {
            if (host.isGone()) return;
            if (points.isEmpty()) {
                host.toastRes(R.string.toast_no_trends);
                return;
            }
            pendingExportText = CsvExports.trends(points);
            pendingBackupExport = false;
            awaitingDocumentPicker = true;
            host.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/csv").putExtra(Intent.EXTRA_TITLE, datedFileName("BatteryLens-live-readings", "csv")), REQ_EXPORT_CSV);
        });
    }

    void exportSessions() {
        CalibrationStore.requestHistoryAsync(host, (sessions, estimate, rev) -> {
            if (host.isGone()) return;
            if (sessions.isEmpty()) {
                host.toastRes(R.string.toast_no_sessions);
                return;
            }
            pendingExportText = CsvExports.sessions(sessions);
            pendingBackupExport = false;
            awaitingDocumentPicker = true;
            host.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/csv").putExtra(Intent.EXTRA_TITLE, datedFileName("BatteryLens-sessions", "csv")), REQ_EXPORT_CSV);
        });
    }

    void exportFullCsv() {
        AppWorker.execute(() -> {
            TrendRepository db = TrendStore.repository(host);
            List<CalibrationStore.Session> sessions = db.loadSessions();
            Map<String, ChargerProfiles.Profile> profiles = db.loadChargerProfiles();
            List<GamingSessionTracker.GamingSession> gaming = db.loadGamingSessions();
            String csv = CsvExports.sessionsFull(sessions, profiles, gaming);
            AppWorker.postMain(() -> {
                if (host.isGone()) return;
                if (sessions.isEmpty() && gaming.isEmpty()) {
                    host.toastRes(R.string.toast_no_sessions);
                    return;
                }
                pendingExportText = csv;
                pendingBackupExport = false;
                awaitingDocumentPicker = true;
                host.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/csv").putExtra(Intent.EXTRA_TITLE, datedFileName("BatteryLens-full-history", "csv")), REQ_EXPORT_CSV);
            });
        });
    }

    void exportBackup() {
        CalibrationStore.exportBackupAsync(host, (ok, json, note) -> {
            if (host.isGone()) return;
            if (!ok || json == null) {
                host.toast(note);
                return;
            }
            pendingExportText = json;
            pendingBackupExport = true;
            awaitingDocumentPicker = true;
            host.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, datedFileName("BatteryLens-backup", "json")), REQ_EXPORT_BACKUP);
        });
    }

    void requestRestoreBackup() {
        awaitingDocumentPicker = true;
        host.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"), REQ_RESTORE_BACKUP);
    }

    void pickAutoBackupFolder() {
        awaitingDocumentPicker = true;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        host.startActivityForResult(intent, REQ_PICK_BACKUP_TREE);
    }

    void shareReportCard(CalibrationStore.Session s, String chargerLabel) {
        if (s == null) return;
        AppWorker.execute(() -> {
            Uri uri = ChargeReportCard.renderAndSavePng(host, s, chargerLabel, ui.lightMode);
            AppWorker.postMain(() -> {
                if (host.isGone()) return;
                if (uri == null) {
                    host.toastRes(R.string.toast_file_write_failed);
                    return;
                }
                Intent share = new Intent(Intent.ACTION_SEND)
                        .setType("image/png")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    host.startActivity(Intent.createChooser(share, ui.str(R.string.btn_share_report)));
                } catch (RuntimeException ignored) {
                    host.toastRes(R.string.toast_file_write_failed);
                }
            });
        });
    }

    boolean handleActivityResult(int request, int result, Intent data, Runnable onRestored) {
        if (request == REQ_PICK_BACKUP_TREE) {
            awaitingDocumentPicker = false;
            if (result != Activity.RESULT_OK || data == null || data.getData() == null) return true;
            Uri tree = data.getData();
            try {
                int takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                host.getContentResolver().takePersistableUriPermission(tree, takeFlags);
            } catch (RuntimeException ignored) { }
            AppSettings.setAutoBackupTreeUri(host, tree.toString());
            host.toastRes(R.string.toast_auto_backup_folder_set);
            AutoBackupHelper.runNowAsync(host, (ok, note) -> {
                if (!host.isGone()) {
                    host.toast(note);
                    host.refreshBattery();
                }
            });
            return true;
        }
        if (request == REQ_RESTORE_BACKUP) {
            awaitingDocumentPicker = false;
            if (result != Activity.RESULT_OK || data == null || data.getData() == null) return true;
            confirmAndRestoreBackup(data.getData(), onRestored);
            return true;
        }
        if (request != REQ_EXPORT_CSV && request != REQ_EXPORT_BACKUP) return false;
        awaitingDocumentPicker = false;
        final String content = pendingExportText;
        final boolean isBackup = pendingBackupExport || request == REQ_EXPORT_BACKUP;
        pendingExportText = null;
        pendingBackupExport = false;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null || content == null) return true;
        final Uri uri = data.getData();
        AppWorker.execute(() -> {
            boolean success = false;
            try (OutputStream output = host.getContentResolver().openOutputStream(uri, "wt")) {
                if (output != null) {
                    output.write(content.getBytes(StandardCharsets.UTF_8));
                    success = true;
                }
            } catch (Exception ignored) { }
            final boolean saved = success;
            AppWorker.postMain(() -> {
                if (!host.isGone()) {
                    host.toastRes(saved
                            ? (isBackup ? R.string.toast_backup_exported : R.string.toast_csv_exported)
                            : (isBackup ? R.string.toast_backup_failed : R.string.toast_file_write_failed));
                }
            });
        });
        return true;
    }

    private void confirmAndRestoreBackup(final Uri uri, final Runnable onRestored) {
        String label = uri.getLastPathSegment();
        if (label == null || label.isEmpty()) label = "BatteryLens-backup.json";
        ui.dialogBuilder()
                .setTitle(R.string.dialog_restore_title)
                .setMessage(ui.str(R.string.dialog_restore_msg, label))
                .setNegativeButton(R.string.cancel_label, null)
                .setPositiveButton(R.string.btn_replace_restore, (d, w) -> AppWorker.execute(() -> {
                    String text = readUriText(uri);
                    if (text == null) {
                        AppWorker.postMain(() -> {
                            if (!host.isGone()) host.toast("Could not read backup file");
                        });
                        return;
                    }
                    CalibrationStore.restoreBackupAsync(host, text, (ok, note) -> {
                        if (host.isGone()) return;
                        host.toast(note);
                        if (ok && onRestored != null) onRestored.run();
                    });
                }))
                .show();
    }

    private String readUriText(Uri uri) {
        try (InputStream is = host.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int read;
            int total = 0;
            while ((read = is.read(buf)) != -1) {
                total += read;
                if (total > MAX_BACKUP_BYTES) return null;
                out.write(buf, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        }
    }
}
