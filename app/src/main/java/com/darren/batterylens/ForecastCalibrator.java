package com.darren.batterylens;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.List;
import java.util.Locale;

/**
 * Online EMA calibrator that compares earlier time-to-empty forecasts against realized unplugged
 * discharge rates on the device, keeping a persistent correction multiplier and rolling MAE.
 */
final class ForecastCalibrator {
    private static final String KEY_SCALE = "fc_scale";
    private static final String KEY_MAE = "fc_mae_h";
    private static final String KEY_COUNT = "fc_count";
    private static final String KEY_PEND_ELAPSED = "fc_pending_elapsed";
    private static final String KEY_PEND_BOOT = "fc_pending_boot";
    private static final String KEY_PEND_SOC = "fc_pending_soc";
    private static final String KEY_PEND_TTE = "fc_pending_tte";
    private static final String KEY_LATEST_TTE = "fc_latest_tte";
    private static final String KEY_LATEST_TS = "fc_latest_ts";
    private static final String KEY_LATEST_SOC = "fc_latest_soc";

    private static final float ALPHA = 0.22f;
    private static final long MAX_WIDGET_CACHE_AGE_MS = 45 * 60_000L;
    static final long BG_REFRESH_INTERVAL_MS = 15 * 60_000L;
    static final long BG_REFRESH_MIN_GAP_MS = 3 * 60_000L;

    static final class CalibrationStep {
        final float newScale;
        final float newMae;
        final int newCount;
        final boolean consumed;
        final boolean invalidated;

        CalibrationStep(float newScale, float newMae, int newCount, boolean consumed, boolean invalidated) {
            this.newScale = newScale;
            this.newMae = newMae;
            this.newCount = newCount;
            this.consumed = consumed;
            this.invalidated = invalidated;
        }
    }

    private ForecastCalibrator() { }

    /** Pure evaluation of a pending TTE forecast against subsequent unplugged discharge observations. */
    static CalibrationStep evaluateStep(
            float currentScale, float currentMae, int currentCount,
            long pendingElapsed, int pendingBoot, float pendingSoc, float pendingTte,
            long nowElapsed, int nowBoot, float nowSoc,
            boolean pluggedNow, boolean stayedUnplugged) {
        float safeScale = clamp(Float.isFinite(currentScale) ? currentScale : 1.0f, 0.65f, 1.50f);
        float safeMae = (currentCount > 0 && Float.isFinite(currentMae) && currentMae >= 0f) ? currentMae : Float.NaN;
        int safeCount = Math.max(0, currentCount);

        if (pendingElapsed <= 0L || pendingTte <= 0f || !Float.isFinite(pendingSoc) || !Float.isFinite(nowSoc)) {
            return new CalibrationStep(safeScale, safeMae, safeCount, false, true);
        }
        if (pluggedNow || !stayedUnplugged || pendingBoot != nowBoot || nowElapsed < pendingElapsed) {
            return new CalibrationStep(safeScale, safeMae, safeCount, false, true);
        }

        double dtHours = (nowElapsed - pendingElapsed) / 3_600_000.0;
        double drop = pendingSoc - nowSoc;
        if (dtHours < 0.5 || drop < 2.0) {
            // Too brief or too small a drop; wait longer unless checkpoint grew stale.
            boolean expired = dtHours > 12.0;
            return new CalibrationStep(safeScale, safeMae, safeCount, false, expired);
        }
        if (pendingTte < 0.1f || pendingTte > 72.0f) {
            return new CalibrationStep(safeScale, safeMae, safeCount, false, true);
        }

        double realizedRate = drop / dtHours;
        double realizedTte = clampDouble(pendingSoc / Math.max(0.25, realizedRate), 0.05, 72.0);
        double ratio = clampDouble(realizedTte / pendingTte, 0.55, 1.80);
        double err = Math.abs(pendingTte - realizedTte);

        float nextScale = clamp((1.0f - ALPHA) * safeScale + ALPHA * (float) ratio, 0.65f, 1.50f);
        float nextMae = Float.isFinite(safeMae)
                ? (1.0f - ALPHA) * safeMae + ALPHA * (float) err
                : (float) err;
        return new CalibrationStep(nextScale, nextMae, safeCount + 1, true, false);
    }

    /** Gradually phases in the learned device multiplier over the first 4 verified checks. */
    static double applyScale(double rawTteHours, float scale, int count) {
        if (!Double.isFinite(rawTteHours)) return Double.NaN;
        float safeScale = clamp(Float.isFinite(scale) ? scale : 1.0f, 0.65f, 1.50f);
        double weight = Math.min(1.0, Math.max(0, count) / 4.0);
        double factor = 1.0 + weight * (safeScale - 1.0);
        return clampDouble(rawTteHours * factor, 0.05, 72.0);
    }

    /** Updates online calibration state on AppWorker and returns the calibrated TTE. */
    static synchronized double onForecastOnWorker(
            Context c, List<TrendPoint> points, BatteryReadings live,
            double rawTteHours, boolean tteValid) {
        if (c == null) return rawTteHours;
        Context app = c.getApplicationContext();
        SharedPreferences rt = CalibrationStore.runtimePrefs(app);

        float scale = rt.getFloat(KEY_SCALE, 1.0f);
        float mae = rt.getFloat(KEY_MAE, Float.NaN);
        int count = rt.getInt(KEY_COUNT, 0);

        boolean hasLiveSoc = live != null && MeasurementRules.validSoc(live.soc);
        boolean pluggedNow = live != null ? live.isPlugged()
                : (points != null && !points.isEmpty() && points.get(points.size() - 1).plugged);
        long nowElapsed = SystemClock.elapsedRealtime();
        int nowBoot = TrendStore.bootCount(app);
        float nowSoc = hasLiveSoc ? (float) live.soc
                : (points != null && !points.isEmpty() && MeasurementRules.validSoc(points.get(points.size() - 1).soc)
                        ? (float) points.get(points.size() - 1).soc : Float.NaN);
        if (!hasLiveSoc && points != null && !points.isEmpty()) {
            nowElapsed = points.get(points.size() - 1).elapsed;
            nowBoot = points.get(points.size() - 1).boot;
        }

        long pendElapsed = rt.getLong(KEY_PEND_ELAPSED, 0L);
        int pendBoot = rt.getInt(KEY_PEND_BOOT, -1);
        float pendSoc = rt.getFloat(KEY_PEND_SOC, Float.NaN);
        float pendTte = rt.getFloat(KEY_PEND_TTE, Float.NaN);

        SharedPreferences.Editor ed = rt.edit();
        boolean dirty = false;
        boolean hasPending = pendElapsed > 0L && Float.isFinite(pendTte);

        if (hasPending) {
            boolean stayedUnplugged = verifyUnpluggedSince(points, pendElapsed, pendBoot, nowElapsed, nowBoot);
            CalibrationStep step = evaluateStep(
                    scale, mae, count,
                    pendElapsed, pendBoot, pendSoc, pendTte,
                    nowElapsed, nowBoot, nowSoc,
                    pluggedNow, stayedUnplugged);
            if (step.consumed || step.invalidated) {
                scale = step.newScale;
                mae = step.newMae;
                count = step.newCount;
                ed.putFloat(KEY_SCALE, scale)
                        .putInt(KEY_COUNT, count)
                        .remove(KEY_PEND_ELAPSED)
                        .remove(KEY_PEND_BOOT)
                        .remove(KEY_PEND_SOC)
                        .remove(KEY_PEND_TTE);
                if (Float.isFinite(mae)) ed.putFloat(KEY_MAE, mae);
                hasPending = false;
                dirty = true;
            }
        }

        if (!hasPending && tteValid && !pluggedNow && Double.isFinite(rawTteHours)
                && rawTteHours >= 0.1 && rawTteHours <= 72.0 && Float.isFinite(nowSoc)) {
            ed.putLong(KEY_PEND_ELAPSED, nowElapsed)
                    .putInt(KEY_PEND_BOOT, nowBoot)
                    .putFloat(KEY_PEND_SOC, nowSoc)
                    .putFloat(KEY_PEND_TTE, (float) rawTteHours);
            dirty = true;
        }

        double calibrated = applyScale(rawTteHours, scale, count);
        if (tteValid && !pluggedNow && Double.isFinite(calibrated) && Float.isFinite(nowSoc)) {
            ed.putFloat(KEY_LATEST_TTE, (float) calibrated)
                    .putLong(KEY_LATEST_TS, System.currentTimeMillis())
                    .putFloat(KEY_LATEST_SOC, nowSoc);
            dirty = true;
        } else if (pluggedNow && rt.contains(KEY_LATEST_TTE)) {
            ed.remove(KEY_LATEST_TTE).remove(KEY_LATEST_TS).remove(KEY_LATEST_SOC);
            dirty = true;
        }

        if (dirty) ed.apply();
        return tteValid ? calibrated : rawTteHours;
    }

    private static boolean verifyUnpluggedSince(
            List<TrendPoint> points, long pendElapsed, int pendBoot, long nowElapsed, int nowBoot) {
        if (pendBoot != nowBoot || nowElapsed < pendElapsed) return false;
        if (points == null || points.isEmpty()) return true;
        for (int i = points.size() - 1; i >= 0; i--) {
            TrendPoint p = points.get(i);
            if (p == null || p.boot != pendBoot || p.elapsed < pendElapsed) break;
            if (p.plugged) return false;
        }
        return true;
    }

    /** Returns recent calibrated TTE hours for unplugged widgets, or NaN if stale/charging. */
    static double recentForecastTteHours(Context c, double liveSoc, boolean plugged) {
        if (c == null || plugged) return Double.NaN;
        SharedPreferences rt = CalibrationStore.runtimePrefs(c.getApplicationContext());
        float tte = rt.getFloat(KEY_LATEST_TTE, Float.NaN);
        long ts = rt.getLong(KEY_LATEST_TS, 0L);
        float cachedSoc = rt.getFloat(KEY_LATEST_SOC, Float.NaN);
        if (!Float.isFinite(tte) || tte < 0.05f || tte > 72.0f) return Double.NaN;
        long ageMs = System.currentTimeMillis() - ts;
        if (ts <= 0L || ageMs < 0L || ageMs > MAX_WIDGET_CACHE_AGE_MS) return Double.NaN;
        if (MeasurementRules.validSoc(liveSoc) && Float.isFinite(cachedSoc)
                && Math.abs(liveSoc - cachedSoc) > 6.0) {
            return Double.NaN;
        }
        return tte;
    }

    static float scale(Context c) {
        return CalibrationStore.runtimePrefs(c.getApplicationContext()).getFloat(KEY_SCALE, 1.0f);
    }

    static float maeHours(Context c) {
        return CalibrationStore.runtimePrefs(c.getApplicationContext()).getFloat(KEY_MAE, Float.NaN);
    }

    static int checkCount(Context c) {
        return CalibrationStore.runtimePrefs(c.getApplicationContext()).getInt(KEY_COUNT, 0);
    }

    /** Returns true when a background monitor/watchdog wake should refresh the unplugged TTE forecast. */
    static boolean shouldRefreshBackground(
            boolean plugged, long nowElapsedMs, long lastRefreshElapsedMs, double liveSoc, double lastRefreshSoc) {
        if (plugged) return false;
        if (lastRefreshElapsedMs <= 0L || nowElapsedMs < lastRefreshElapsedMs) return true;
        long elapsedGap = nowElapsedMs - lastRefreshElapsedMs;
        if (elapsedGap >= BG_REFRESH_INTERVAL_MS) return true;
        return elapsedGap >= BG_REFRESH_MIN_GAP_MS
                && MeasurementRules.validSoc(liveSoc)
                && MeasurementRules.validSoc(lastRefreshSoc)
                && Math.abs(liveSoc - lastRefreshSoc) >= 5.0;
    }

    static synchronized void resetCalibration(Context c) {
        if (c == null) return;
        CalibrationStore.runtimePrefs(c.getApplicationContext()).edit()
                .remove(KEY_SCALE)
                .remove(KEY_MAE)
                .remove(KEY_COUNT)
                .remove(KEY_PEND_ELAPSED)
                .remove(KEY_PEND_BOOT)
                .remove(KEY_PEND_SOC)
                .remove(KEY_PEND_TTE)
                .remove(KEY_LATEST_TTE)
                .remove(KEY_LATEST_TS)
                .remove(KEY_LATEST_SOC)
                .apply();
    }

    static synchronized void restoreCalibration(Context c, float scale, float mae, int count) {
        SharedPreferences.Editor ed = CalibrationStore.runtimePrefs(c.getApplicationContext()).edit()
                .putFloat(KEY_SCALE, clamp(Float.isFinite(scale) ? scale : 1.0f, 0.65f, 1.50f))
                .putInt(KEY_COUNT, Math.max(0, count))
                .remove(KEY_PEND_ELAPSED).remove(KEY_PEND_BOOT).remove(KEY_PEND_SOC).remove(KEY_PEND_TTE)
                .remove(KEY_LATEST_TTE).remove(KEY_LATEST_TS).remove(KEY_LATEST_SOC);
        if (count > 0 && Float.isFinite(mae) && mae >= 0f) ed.putFloat(KEY_MAE, mae);
        else ed.remove(KEY_MAE);
        ed.apply();
    }

    static String diagnosticsSummary(Context c) {
        SharedPreferences rt = CalibrationStore.runtimePrefs(c.getApplicationContext());
        int count = rt.getInt(KEY_COUNT, 0);
        float mae = rt.getFloat(KEY_MAE, Float.NaN);
        float scale = rt.getFloat(KEY_SCALE, 1.0f);
        if (count <= 0 || !Float.isFinite(mae)) {
            return "Learning (0 checks)";
        }
        return String.format(Locale.US, "±%.1f h (%d %s, ×%.2f)",
                mae, count, count == 1 ? "check" : "checks", scale);
    }

    private static float clamp(float v, float lo, float hi) {
        if (!Float.isFinite(v)) return lo;
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static double clampDouble(double v, double lo, double hi) {
        if (!Double.isFinite(v)) return lo;
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
