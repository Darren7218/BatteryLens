package com.darren.batterylens;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Signature-protected `lens-bridge-v3` guided restore preview-and-confirm Activity for BatteryLens.
 */
public final class LensRestoreActivity extends Activity {
    private static final String PERMISSION = "com.lenshub.permission.BRIDGE";
    private static final String HUB_PACKAGE = "com.lenshub.app";
    private static final String ACTION_RESTORE_RESULT = "com.lenshub.action.RESTORE_RESULT";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Uri uri = extractUri(getIntent());
        if (uri == null) {
            sendResult(false, "Missing backup URI.");
            finish();
            return;
        }
        String rawJson;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("Empty stream.");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > 16 * 1024 * 1024) throw new IllegalStateException("Backup exceeds 16 MB.");
                out.write(buf, 0, n);
            }
            rawJson = new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            sendResult(false, "Could not read backup.");
            finish();
            return;
        }
        int sessions = 0;
        try {
            JSONObject obj = new JSONObject(rawJson);
            JSONArray arr = obj.optJSONArray("sessions");
            if (arr != null) sessions = arr.length();
        } catch (Exception e) {
            sendResult(false, "Invalid BatteryLens JSON.");
            finish();
            return;
        }
        final String finalJson = rawJson;
        new AlertDialog.Builder(this)
                .setTitle("Restore BatteryLens Backup?")
                .setMessage("Sessions found: " + sessions + "\n\nThis restores your saved calibration history.")
                .setPositiveButton("Restore Now", (d, w) -> CalibrationStore.restoreBackupAsync(
                        getApplicationContext(),
                        finalJson,
                        (ok, msg) -> runOnUiThread(() -> {
                            sendResult(ok, msg != null ? msg : (ok ? "Restored." : "Restore failed."));
                            Toast.makeText(this, ok ? "BatteryLens restored." : String.valueOf(msg), Toast.LENGTH_LONG).show();
                            finish();
                        })
                ))
                .setNegativeButton("Cancel", (d, w) -> { sendResult(false, "Cancelled."); finish(); })
                .setOnCancelListener(d -> { sendResult(false, "Cancelled."); finish(); })
                .show();
    }

    private void sendResult(boolean success, String message) {
        Intent out = new Intent(ACTION_RESTORE_RESULT)
                .setPackage(HUB_PACKAGE)
                .putExtra("extra_app_id", "batterylens")
                .putExtra("extra_success", success)
                .putExtra("extra_message", message);
        sendBroadcast(out, PERMISSION);
    }

    @SuppressWarnings("deprecation")
    private static Uri extractUri(Intent intent) {
        if (intent == null) return null;
        if (intent.getData() != null) return intent.getData();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra("extra_target_uri", Uri.class);
        }
        return intent.getParcelableExtra("extra_target_uri");
    }
}
