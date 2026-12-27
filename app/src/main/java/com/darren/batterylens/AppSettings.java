package com.darren.batterylens;

import android.content.Context;
import android.content.SharedPreferences;

/** Centralized preferences for retention, smart alerts, gaming notifications, and auto-backup. */
final class AppSettings {
    static final String KEY_RETENTION_DAYS = "history_retention_days";
    static final String KEY_QUIET_ENABLED = "quiet_hours_enabled";
    static final String KEY_QUIET_START_MIN = "quiet_start_min";
    static final String KEY_QUIET_END_MIN = "quiet_end_min";
    static final String KEY_OVERNIGHT_ALERT = "overnight_alert_enabled";
    static final String KEY_THROTTLE_ALERT = "throttle_alert_enabled";
    static final String KEY_BYPASS_NOTIFY = "bypass_event_notify";
    static final String KEY_GAMING_HEAT = "gaming_heat_target";
    static final String KEY_CHARGE_BY_ENABLED = "charge_by_enabled";
    static final String KEY_CHARGE_BY_TARGET = "charge_by_target";
    static final String KEY_CHARGE_BY_MIN = "charge_by_min";
    static final String KEY_AUTO_BACKUP_URI = "auto_backup_tree_uri";
    static final String KEY_AUTO_BACKUP_LAST_MS = "auto_backup_last_ms";
    static final String KEY_ONBOARDING_DONE = "onboarding_done_v1";
    static final String KEY_WHATS_NEW_VER = "whats_new_seen_version";

    static final int DEFAULT_RETENTION_DAYS = 30;
    static final int DEFAULT_QUIET_START_MIN = 22 * 60; // 22:00
    static final int DEFAULT_QUIET_END_MIN = 7 * 60;    // 07:00
    static final int DEFAULT_CHARGE_BY_MIN = 7 * 60 + 30; // 07:30
    static final int CURRENT_VERSION_CODE = 9;

    private AppSettings() { }

    static SharedPreferences p(Context c) {
        return CalibrationStore.prefs(c);
    }

    static int retentionDays(Context c) {
        int d = p(c).getInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS);
        return (d == 7 || d == 30 || d == 90 || d == 365) ? d : DEFAULT_RETENTION_DAYS;
    }

    static void setRetentionDays(Context c, int days) {
        int safe = (days == 7 || days == 30 || days == 90 || days == 365) ? days : DEFAULT_RETENTION_DAYS;
        p(c).edit().putInt(KEY_RETENTION_DAYS, safe).apply();
    }

    static long retentionMs(Context c) {
        return retentionDays(c) * 86_400_000L;
    }

    static int maxPointsForRetention(int days) {
        if (days >= 365) return 35_000;
        if (days >= 90) return 22_000;
        if (days >= 30) return 10_000;
        return 2_500;
    }

    static boolean quietHoursEnabled(Context c) { return p(c).getBoolean(KEY_QUIET_ENABLED, false); }
    static int quietStartMin(Context c) { return p(c).getInt(KEY_QUIET_START_MIN, DEFAULT_QUIET_START_MIN); }
    static int quietEndMin(Context c) { return p(c).getInt(KEY_QUIET_END_MIN, DEFAULT_QUIET_END_MIN); }

    static boolean overnightAlertEnabled(Context c) { return p(c).getBoolean(KEY_OVERNIGHT_ALERT, true); }
    static boolean throttleAlertEnabled(Context c) { return p(c).getBoolean(KEY_THROTTLE_ALERT, true); }
    static boolean bypassNotifyEnabled(Context c) { return p(c).getBoolean(KEY_BYPASS_NOTIFY, false); }
    static int gamingHeatTarget(Context c) { return p(c).getInt(KEY_GAMING_HEAT, 40); }

    static boolean chargeByEnabled(Context c) { return p(c).getBoolean(KEY_CHARGE_BY_ENABLED, false); }
    static int chargeByTarget(Context c) { return p(c).getInt(KEY_CHARGE_BY_TARGET, 80); }
    static int chargeByMinOfDay(Context c) { return p(c).getInt(KEY_CHARGE_BY_MIN, DEFAULT_CHARGE_BY_MIN); }

    static String autoBackupTreeUri(Context c) { return p(c).getString(KEY_AUTO_BACKUP_URI, ""); }
    static void setAutoBackupTreeUri(Context c, String uri) {
        p(c).edit().putString(KEY_AUTO_BACKUP_URI, uri == null ? "" : uri).apply();
    }
    static long autoBackupLastMs(Context c) { return p(c).getLong(KEY_AUTO_BACKUP_LAST_MS, 0L); }
    static void setAutoBackupLastMs(Context c, long ms) {
        p(c).edit().putLong(KEY_AUTO_BACKUP_LAST_MS, ms).apply();
    }

    static boolean isOnboardingDone(Context c) { return p(c).getBoolean(KEY_ONBOARDING_DONE, false); }
    static void setOnboardingDone(Context c) { p(c).edit().putBoolean(KEY_ONBOARDING_DONE, true).apply(); }

    static int lastWhatsNewVersion(Context c) { return p(c).getInt(KEY_WHATS_NEW_VER, 0); }
    static void markWhatsNewSeen(Context c) { p(c).edit().putInt(KEY_WHATS_NEW_VER, CURRENT_VERSION_CODE).apply(); }

    static String formatMinutesOfDay(int minOfDay) {
        int clamped = ((minOfDay % 1440) + 1440) % 1440;
        int h = clamped / 60;
        int m = clamped % 60;
        return String.format(java.util.Locale.US, "%02d:%02d", h, m);
    }
}
