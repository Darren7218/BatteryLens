package com.darren.batterylens;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.Collections;
import java.util.List;

/** Serialized storage queue with fast in-memory throttling, resistance sampling, and bypass cache. */
final class TrendStore {
    static final long RETENTION_MS = 30L * 24 * 60 * 60_000L;
    private static TrendRepository repository; // AppWorker-only.
    private static TrendPoint last; // AppWorker-only.
    private static volatile long revision;
    private static volatile long bypass24hMsCache;

    // Fast-path filter fields to avoid Binder IPC and Runnable allocations between 5-minute samples.
    private static volatile long fastLastElapsed = Long.MIN_VALUE;
    private static volatile boolean fastLastPlugged;
    private static volatile boolean fastLastInteractive;
    private static volatile boolean fastLastHotspot;
    private static volatile boolean fastLastBypass;
    private static volatile int cachedBootCount = Integer.MIN_VALUE;
    private static long lastBgForecastElapsed = Long.MIN_VALUE; // AppWorker-only.
    private static double lastBgForecastSoc = Double.NaN; // AppWorker-only.

    interface PointsCallback { void onPoints(List<TrendPoint> points, long revision); }
    interface InsightsCallback { void onInsights(InsightAnalysis analysis, long revision); }
    interface InsightsForecastCallback { void onResult(InsightAnalysis analysis, BatteryForecaster.Forecast forecast, long revision); }
    interface ClearCallback { void onCleared(boolean success); }
    interface StressCallback { void onStress(List<BatteryHealthAnalysis.DailyStress> series, List<BatteryHealthAnalysis.ResistanceSample> resistance); }
    interface GamingCallback { void onGaming(List<GamingSessionTracker.GamingSession> sessions); }

    static TrendRepository repository(Context c) {
        if (repository == null) repository = new TrendRepository(c.getApplicationContext());
        return repository;
    }

    static long revision() { return revision; }
    static long cachedBypass24hMs() { return bypass24hMsCache; }

    static int bootCount(Context c) {
        int b = cachedBootCount;
        if (b != Integer.MIN_VALUE) return b;
        b = Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        cachedBootCount = b;
        return b;
    }

    static void observe(Context c, BatteryReadings r) {
        if (r == null) return;
        PowerManager power = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        boolean screenKnown = power != null;
        boolean interactive = power != null && power.isInteractive();
        boolean hotspot = c.getSharedPreferences(CalibrationStore.PREFS, 0)
                .getBoolean("hotspot_marker", false);
        observe(c, r, screenKnown, interactive, hotspot);
    }

    static void observe(Context c, BatteryReadings r, boolean screenKnown, boolean interactive, boolean hotspot) {
        if (r == null) return;
        long elapsed = SystemClock.elapsedRealtime();
        boolean plugged = r.isPlugged();
        boolean bypass = CalibrationStore.isBypassActive(c, r);
        long prevElapsed = fastLastElapsed;
        if (prevElapsed != Long.MIN_VALUE
                && elapsed >= prevElapsed
                && elapsed - prevElapsed < TrendSamplingPolicy.SAMPLE_MS
                && plugged == fastLastPlugged
                && interactive == fastLastInteractive
                && hotspot == fastLastHotspot
                && bypass == fastLastBypass) {
            return;
        }

        Context app = c.getApplicationContext();
        long now = System.currentTimeMillis();
        int boot = bootCount(app);
        TrendPoint point = new TrendPoint(now, elapsed, boot, r.soc, r.currentNowMa(),
                r.temperatureC(), plugged, interactive, screenKnown, hotspot,
                r.signedBatteryPowerW(), r.voltageMv, bypass);
        AppWorker.execute(() -> observeOnWorker(app, point));
    }

    /** Worker-thread entrypoint for callers already executing on AppWorker. */
    static void observeOnWorker(Context app, TrendPoint point) {
        if (point == null) return;
        try {
            TrendRepository db = repository(app);
            if (last == null) last = db.latest();
            TrendPoint prev = last;

            // Detect internal resistance ΔV/ΔI whenever a sharp plug/unplug transition occurs.
            if (prev != null && prev.plugged != point.plugged && prev.boot == point.boot) {
                BatteryHealthAnalysis.ResistanceSample rs = BatteryHealthAnalysis.estimateResistance(
                        point.time, prev.voltageMv, point.voltageMv,
                        prev.currentMa, point.currentMa,
                        point.elapsed - prev.elapsed, true, point.soc, point.temperatureC);
                if (rs != null) {
                    db.appendResistanceSample(rs);
                }
            }

            boolean forceBypassChange = prev != null && prev.bypassActive != point.bypassActive;
            if (!forceBypassChange && !TrendSamplingPolicy.shouldRecord(prev, point)) {
                if (prev != null) syncFastFilter(prev);
                return;
            }
            int days = AppSettings.retentionDays(app);
            long earliest = point.time - (days * 86_400_000L);
            db.add(point, earliest, point.time, AppSettings.maxPointsForRetention(days));

            // Persist finished gaming segments whenever screen turns off or charger unplugs.
            if (prev != null && prev.plugged && prev.interactive && (!point.plugged || !point.interactive)) {
                List<TrendPoint> recent = db.points(point.time, 12L * 3_600_000L);
                List<GamingSessionTracker.GamingSession> derived = GamingSessionTracker.extractFromTrends(recent);
                for (GamingSessionTracker.GamingSession gs : derived) {
                    db.upsertGamingSession(gs);
                }
            }

            last = point;
            syncFastFilter(point);
            revision++;
        } catch (RuntimeException ignored) {
            last = null;
            fastLastElapsed = Long.MIN_VALUE;
        }
    }

    private static void syncFastFilter(TrendPoint p) {
        fastLastElapsed = p.elapsed;
        fastLastPlugged = p.plugged;
        fastLastInteractive = p.interactive;
        fastLastHotspot = p.hotspotMarked;
        fastLastBypass = p.bypassActive;
    }

    static void requestPoints(Context c, long windowMs, PointsCallback callback) {
        Context app = c.getApplicationContext();
        AppWorker.execute(() -> {
            List<TrendPoint> points;
            long maxWindow = Math.max(RETENTION_MS, AppSettings.retentionMs(app));
            try { points = repository(app).points(System.currentTimeMillis(), Math.min(windowMs, maxWindow)); }
            catch (RuntimeException ignored) { points = Collections.emptyList(); }
            final List<TrendPoint> result = points;
            long snapshotRevision = revision;
            AppWorker.postMain(() -> callback.onPoints(result, snapshotRevision));
        });
    }

    static void requestInsights(Context c, InsightsCallback callback) {
        Context app = c.getApplicationContext();
        AppWorker.execute(() -> {
            long now = System.currentTimeMillis();
            InsightAnalysis analysis;
            try { analysis = new InsightAnalysis(repository(app).points(now, 24 * 3_600_000L), now); }
            catch (RuntimeException ignored) { analysis = new InsightAnalysis(Collections.emptyList(), now); }
            bypass24hMsCache = analysis.bypassMs;
            InsightAnalysis result = analysis;
            long snapshotRevision = revision;
            AppWorker.postMain(() -> callback.onInsights(result, snapshotRevision));
        });
    }

    static void requestInsightsWithForecast(Context c, BatteryReadings liveReadings, InsightsForecastCallback callback) {
        Context app = c.getApplicationContext();
        AppWorker.execute(() -> {
            long now = System.currentTimeMillis();
            List<TrendPoint> points;
            try { points = repository(app).points(now, 24 * 3_600_000L); }
            catch (RuntimeException ignored) { points = Collections.emptyList(); }
            InsightAnalysis analysis = new InsightAnalysis(points, now);
            bypass24hMsCache = analysis.bypassMs;
            int chosen = CalibrationStore.chosenChargeLimit(app);
            int limit = chosen > 0 ? chosen : CalibrationStore.learnedChargeLimit(app);
            BatteryForecaster.Forecast forecast = BatteryForecaster.forecast(
                    app, points, liveReadings, CalibrationStore.observedCycles(app), limit);
            long snapshotRevision = revision;
            AppWorker.postMain(() -> callback.onResult(analysis, forecast, snapshotRevision));
        });
    }

    static void requestStressAndResistance(Context c, StressCallback callback) {
        Context app = c.getApplicationContext();
        AppWorker.execute(() -> {
            List<BatteryHealthAnalysis.DailyStress> stress;
            List<BatteryHealthAnalysis.ResistanceSample> resistance;
            try {
                TrendRepository db = repository(app);
                List<TrendPoint> pts = db.points(System.currentTimeMillis(), 30L * 86_400_000L);
                stress = BatteryHealthAnalysis.computeDailyStressSeries(pts, 30);
                resistance = db.loadResistanceSamples();
            } catch (RuntimeException ignored) {
                stress = Collections.emptyList();
                resistance = Collections.emptyList();
            }
            List<BatteryHealthAnalysis.DailyStress> sOut = stress;
            List<BatteryHealthAnalysis.ResistanceSample> rOut = resistance;
            AppWorker.postMain(() -> callback.onStress(sOut, rOut));
        });
    }

    static void requestGamingSessions(Context c, GamingCallback callback) {
        Context app = c.getApplicationContext();
        AppWorker.execute(() -> {
            List<GamingSessionTracker.GamingSession> merged;
            try {
                TrendRepository db = repository(app);
                List<GamingSessionTracker.GamingSession> stored = db.loadGamingSessions();
                List<TrendPoint> recent = db.points(System.currentTimeMillis(), 7L * 86_400_000L);
                List<GamingSessionTracker.GamingSession> derived = GamingSessionTracker.extractFromTrends(recent);
                merged = GamingSessionTracker.merge(stored, derived);
            } catch (RuntimeException ignored) {
                merged = Collections.emptyList();
            }
            List<GamingSessionTracker.GamingSession> out = merged;
            AppWorker.postMain(() -> callback.onGaming(out));
        });
    }

    static void purgeOldData(Context c, ClearCallback callback) {
        Context app = c.getApplicationContext();
        AppWorker.execute(() -> {
            boolean ok;
            try {
                int days = AppSettings.retentionDays(app);
                long earliest = System.currentTimeMillis() - days * 86_400_000L;
                repository(app).purgeOlderThan(earliest, AppSettings.maxPointsForRetention(days));
                revision++;
                ok = true;
            } catch (RuntimeException ignored) {
                ok = false;
            }
            boolean done = ok;
            if (callback != null) AppWorker.postMain(() -> callback.onCleared(done));
        });
    }

    /** Throttled worker-thread refresh so unplugged widget ETAs and self-calibration stay up to date. */
    static void maybeRefreshForecastOnWorker(Context c, BatteryReadings live, boolean force) {
        if (c == null || live == null || live.isPlugged()) return;
        Context app = c.getApplicationContext();
        long nowElapsed = SystemClock.elapsedRealtime();
        if (!force && !ForecastCalibrator.shouldRefreshBackground(
                live.isPlugged(), nowElapsed, lastBgForecastElapsed, live.soc, lastBgForecastSoc)) {
            return;
        }
        try {
            List<TrendPoint> points = repository(app).points(System.currentTimeMillis(), 24 * 3_600_000L);
            int chosen = CalibrationStore.chosenChargeLimit(app);
            int limit = chosen > 0 ? chosen : CalibrationStore.learnedChargeLimit(app);
            BatteryForecaster.forecast(app, points, live, CalibrationStore.observedCycles(app), limit);
            lastBgForecastElapsed = nowElapsed;
            lastBgForecastSoc = live.soc;
        } catch (RuntimeException ignored) { }
    }

    static void clear(Context c, ClearCallback callback) {
        Context app = c.getApplicationContext();
        AppWorker.execute(() -> {
            boolean success;
            try {
                repository(app).clear();
                last = null;
                fastLastElapsed = Long.MIN_VALUE;
                bypass24hMsCache = 0L;
                lastBgForecastElapsed = Long.MIN_VALUE;
                lastBgForecastSoc = Double.NaN;
                revision++;
                success = true;
            } catch (RuntimeException ignored) {
                success = false;
            }
            boolean cleared = success;
            AppWorker.postMain(() -> callback.onCleared(cleared));
        });
    }

    /** Resets in-memory worker filter after restoring readings from a backup file. */
    static void onRestoredOnWorker() {
        last = null;
        fastLastElapsed = Long.MIN_VALUE;
        lastBgForecastElapsed = Long.MIN_VALUE;
        lastBgForecastSoc = Double.NaN;
        revision++;
    }
}
