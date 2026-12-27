package com.darren.batterylens;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import org.json.JSONObject;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Signature-protected `lens-bridge-v1` IPC receiver for LensHub.
 * Exports BatteryLens JSON backups to a granted LensVault URI and publishes health summary pulses.
 */
public final class LensBridgeReceiver extends BroadcastReceiver {
    private static final String PERMISSION = "com.lenshub.permission.BRIDGE";
    private static final String HUB_PACKAGE = "com.lenshub.app";
    private static final String APP_ID = "batterylens";

    private static final String ACTION_EXPORT_BACKUP = "com.lenshub.action.EXPORT_BACKUP";
    private static final String ACTION_BACKUP_RESULT = "com.lenshub.action.BACKUP_RESULT";
    private static final String ACTION_REQUEST_SUMMARY = "com.lenshub.action.REQUEST_SUMMARY";
    private static final String ACTION_PUBLISH_SUMMARY = "com.lenshub.action.PUBLISH_SUMMARY";

    @Override
    public void onReceive(Context context, Intent intent) {
        final String action = intent.getAction();
        if (action == null) return;
        final Context app = context.getApplicationContext();
        final PendingResult pending = goAsync();

        if (ACTION_EXPORT_BACKUP.equals(action)) {
            final String requestId = intent.getStringExtra("extra_request_id");
            final Uri targetUri = extractTargetUri(intent);
            if (targetUri == null) {
                sendBackupResult(app, requestId, false, "Missing backup destination URI.", 0L);
                pending.finish();
                return;
            }
            CalibrationStore.exportBackupAsync(app, (ok, json, summary) -> {
                AppWorker.execute(() -> {
                    try {
                        if (!ok || json == null) {
                            sendBackupResult(app, requestId, false, summary != null ? summary : "Export failed.", 0L);
                            return;
                        }
                        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                        OutputStream out = app.getContentResolver().openOutputStream(targetUri, "wt");
                        if (out == null) out = app.getContentResolver().openOutputStream(targetUri, "w");
                        if (out == null) throw new IllegalStateException("Could not open LensVault output stream.");
                        try (OutputStream stream = out) {
                            stream.write(bytes);
                            stream.flush();
                        }
                        sendBackupResult(app, requestId, true, summary, bytes.length);
                        publishSummaryOnWorker(app);
                    } catch (Exception e) {
                        sendBackupResult(app, requestId, false, e.getMessage() != null ? e.getMessage() : "Write failed.", 0L);
                    } finally {
                        pending.finish();
                    }
                });
            });
        } else if (ACTION_REQUEST_SUMMARY.equals(action)) {
            AppWorker.execute(() -> {
                try {
                    publishSummaryOnWorker(app);
                } finally {
                    pending.finish();
                }
            });
        } else {
            pending.finish();
        }
    }

    private static Uri extractTargetUri(Intent intent) {
        Uri uri = intent.getData();
        if (uri != null) return uri;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra("extra_target_uri", Uri.class);
        }
        return intent.getParcelableExtra("extra_target_uri");
    }

    private static void publishSummaryOnWorker(Context app) {
        try {
            float designMah = CalibrationStore.designCapacity(app);
            CalibrationStore.Estimate est = CalibrationStore.ensureEstimateCachedOnWorker(app);
            float cycles = CalibrationStore.observedCycles(app);
            String metric;
            String headline;
            if (est != null && est.fccMah != null && Double.isFinite(est.fccMah) && est.fccMah > 0
                    && Float.isFinite(designMah) && designMah > 0) {
                double healthPct = (est.fccMah / designMah) * 100.0;
                metric = String.format(Locale.US, "%.0f%% health", healthPct);
                headline = String.format(Locale.US, "%.0f/%.0f mAh · %.1f cycles", est.fccMah, designMah, cycles);
            } else {
                metric = String.format(Locale.US, "%.1f cycles", cycles);
                headline = "Calibrating battery health";
            }
            JSONObject payload = new JSONObject()
                    .put("appId", APP_ID)
                    .put("metric", metric)
                    .put("headline", headline)
                    .put("detail", est != null ? ("Confidence: " + est.confidence) : "")
                    .put("updatedAtMs", System.currentTimeMillis());

            Intent out = new Intent(ACTION_PUBLISH_SUMMARY)
                    .setPackage(HUB_PACKAGE)
                    .putExtra("extra_app_id", APP_ID)
                    .putExtra("extra_summary_json", payload.toString());
            app.sendBroadcast(out, PERMISSION);
        } catch (Exception ignored) {
        }
    }

    private static void sendBackupResult(
            Context app, String requestId, boolean success, String message, long bytesWritten) {
        Intent out = new Intent(ACTION_BACKUP_RESULT)
                .setPackage(HUB_PACKAGE)
                .putExtra("extra_request_id", requestId == null ? "" : requestId)
                .putExtra("extra_app_id", APP_ID)
                .putExtra("extra_success", success)
                .putExtra("extra_message", message)
                .putExtra("extra_bytes", bytesWritten);
        app.sendBroadcast(out, PERMISSION);
    }
}
