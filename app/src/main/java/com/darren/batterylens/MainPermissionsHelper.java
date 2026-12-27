package com.darren.batterylens;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/** Handles permissions, system settings navigation, onboarding, and What's New dialogs. */
final class MainPermissionsHelper {
    static final int REQ_NOTIFICATIONS = 42;
    private final MainActivity host;
    private final UiKit ui;

    MainPermissionsHelper(MainActivity host, UiKit ui) {
        this.host = host;
        this.ui = ui;
    }

    void requestNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences p = CalibrationStore.prefs(host);
        if (p.getBoolean(MainActivity.KEY_NOTIF_PROMPTED, false)) return;
        p.edit().putBoolean(MainActivity.KEY_NOTIF_PROMPTED, true).apply();
        host.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
    }

    void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            CalibrationStore.prefs(host).edit().putBoolean(MainActivity.KEY_NOTIF_PROMPTED, true).apply();
            host.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }
    }

    boolean areNotificationsAllowed() {
        NotificationManager nm = (NotificationManager) host.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    void openNotificationSettings() {
        if (Build.VERSION.SDK_INT >= 26) {
            host.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, host.getPackageName()));
        } else {
            openAppSettings();
        }
    }

    void openAppSettings() {
        host.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + host.getPackageName())));
    }

    void openBatteryOptimizationSettings() {
        try {
            host.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (RuntimeException ignored) {
            openAppSettings();
        }
    }

    void openBatteryUsageSettings() {
        try {
            host.startActivity(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY));
        } catch (RuntimeException ignored) {
            try {
                host.startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (RuntimeException alsoIgnored) {
                openAppSettings();
            }
        }
    }

    void maybeShowOnboardingOrWhatsNew() {
        if (!AppSettings.isOnboardingDone(host)) {
            AppSettings.setOnboardingDone(host);
            AppSettings.markWhatsNewSeen(host);
            showOnboardingDialog();
            return;
        }
        if (AppSettings.lastWhatsNewVersion(host) < AppSettings.CURRENT_VERSION_CODE) {
            AppSettings.markWhatsNewSeen(host);
            showWhatsNewDialog();
        }
    }

    void showOnboardingDialog() {
        ui.dialogBuilder()
                .setTitle(R.string.onboarding_title)
                .setMessage(R.string.onboarding_msg)
                .setNeutralButton(R.string.btn_skip, null)
                .setNegativeButton(R.string.btn_battery_opt, (d, w) -> openBatteryOptimizationSettings())
                .setPositiveButton(R.string.btn_set_capacity, (d, w) -> host.showPage(3))
                .show();
    }

    void showWhatsNewDialog() {
        ui.dialogBuilder()
                .setTitle(R.string.whats_new_title)
                .setMessage(R.string.whats_new_body)
                .setPositiveButton(R.string.done_label, null)
                .show();
    }
}
