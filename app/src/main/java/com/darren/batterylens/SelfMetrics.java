package com.darren.batterylens;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Tracks BatteryLens's own wakeups, samples, and DB/notification work for self-usage diagnostics. */
final class SelfMetrics {
    private static final String KEY_DAY = "sm_day";
    private static final String KEY_SAMPLES = "sm_samples";
    private static final String KEY_WAKEUPS = "sm_wakeups";
    private static final String KEY_DB = "sm_db";
    private static final String KEY_NOTIF = "sm_notif";
    private static final String KEY_WIDGET = "sm_widget";
    private static final String KEY_CPU_MS = "sm_cpu_ms";

    static final class Snapshot {
        final int samples;
        final int wakeups;
        final int dbWrites;
        final int notifUpdates;
        final int widgetUpdates;
        final long cpuMs;

        Snapshot(int samples, int wakeups, int dbWrites, int notifUpdates, int widgetUpdates, long cpuMs) {
            this.samples = samples;
            this.wakeups = wakeups;
            this.dbWrites = dbWrites;
            this.notifUpdates = notifUpdates;
            this.widgetUpdates = widgetUpdates;
            this.cpuMs = cpuMs;
        }

        /** Rough transparent estimate of daily battery share (%) from sample/wakeup/CPU counts. */
        double estimatedBatteryPct() {
            double pct = (wakeups * 0.00018) + (samples * 0.00012)
                    + (dbWrites * 0.00008) + (cpuMs / 1000.0 * 0.0012);
            return Math.min(5.0, Math.max(0.0, pct));
        }

        String summaryLine() {
            return String.format(Locale.US, "~%.2f%% est. today (%d samples, %d wakes, %d DB)",
                    estimatedBatteryPct(), samples, wakeups, dbWrites);
        }
    }

    private static volatile boolean loaded;
    private static int dayKey;
    private static int samples;
    private static int wakeups;
    private static int dbWrites;
    private static int notifUpdates;
    private static int widgetUpdates;
    private static long cpuMs;
    private static int dirtyOps;

    private SelfMetrics() { }

    private static int todayKey() {
        String s = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
        try { return Integer.parseInt(s); } catch (NumberFormatException ignored) { return 0; }
    }

    private static synchronized void ensureLoaded(Context c) {
        int today = todayKey();
        if (!loaded) {
            SharedPreferences rt = CalibrationStore.runtimePrefs(c);
            dayKey = rt.getInt(KEY_DAY, today);
            if (dayKey == today) {
                samples = rt.getInt(KEY_SAMPLES, 0);
                wakeups = rt.getInt(KEY_WAKEUPS, 0);
                dbWrites = rt.getInt(KEY_DB, 0);
                notifUpdates = rt.getInt(KEY_NOTIF, 0);
                widgetUpdates = rt.getInt(KEY_WIDGET, 0);
                cpuMs = rt.getLong(KEY_CPU_MS, 0L);
            } else {
                resetForDay(today);
            }
            loaded = true;
        } else if (dayKey != today) {
            resetForDay(today);
        }
    }

    private static void resetForDay(int today) {
        dayKey = today;
        samples = wakeups = dbWrites = notifUpdates = widgetUpdates = 0;
        cpuMs = 0L;
        dirtyOps = 1;
    }

    private static void maybeFlush(Context c, boolean force) {
        dirtyOps++;
        if (!force && dirtyOps < 10) return;
        dirtyOps = 0;
        CalibrationStore.runtimePrefs(c).edit()
                .putInt(KEY_DAY, dayKey)
                .putInt(KEY_SAMPLES, samples)
                .putInt(KEY_WAKEUPS, wakeups)
                .putInt(KEY_DB, dbWrites)
                .putInt(KEY_NOTIF, notifUpdates)
                .putInt(KEY_WIDGET, widgetUpdates)
                .putLong(KEY_CPU_MS, cpuMs)
                .apply();
    }

    static synchronized void recordSample(Context c, long workCpuMs) {
        if (c == null) return;
        ensureLoaded(c);
        samples++;
        if (workCpuMs > 0L && workCpuMs < 60_000L) cpuMs += workCpuMs;
        maybeFlush(c, false);
    }

    static synchronized void recordWakeup(Context c) {
        if (c == null) return;
        ensureLoaded(c);
        wakeups++;
        maybeFlush(c, false);
    }

    static synchronized void recordDbWrite(Context c) {
        if (c == null) return;
        ensureLoaded(c);
        dbWrites++;
        maybeFlush(c, false);
    }

    static synchronized void recordNotificationUpdate(Context c) {
        if (c == null) return;
        ensureLoaded(c);
        notifUpdates++;
        maybeFlush(c, false);
    }

    static synchronized void recordWidgetUpdate(Context c) {
        if (c == null) return;
        ensureLoaded(c);
        widgetUpdates++;
        maybeFlush(c, false);
    }

    static synchronized Snapshot snapshot(Context c) {
        if (c == null) return new Snapshot(0, 0, 0, 0, 0, 0L);
        ensureLoaded(c);
        return new Snapshot(samples, wakeups, dbWrites, notifUpdates, widgetUpdates, cpuMs);
    }

    static synchronized void flush(Context c) {
        if (c == null || !loaded) return;
        maybeFlush(c, true);
    }
}
