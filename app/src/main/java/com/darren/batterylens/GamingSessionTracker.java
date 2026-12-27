package com.darren.batterylens;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Tracks screen-on plugged gaming sessions and compares bypass vs normal charging heat. */
final class GamingSessionTracker {
    static final long MIN_SESSION_MS = 5 * 60_000L;

    static final class GamingSession {
        long startTime;
        long endTime;
        long durationMs;
        long bypassMs;
        double startSoc = Double.NaN;
        double endSoc = Double.NaN;
        double avgTempC = Double.NaN;
        double peakTempC = Double.NaN;
        transient long dbId = -1L;

        double bypassPct() {
            if (durationMs <= 0L) return 0.0;
            return Math.max(0.0, Math.min(100.0, 100.0 * bypassMs / durationMs));
        }

        boolean isBypassDominant() {
            return bypassPct() >= 50.0;
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("st", startTime);
                o.put("et", endTime);
                o.put("dur", durationMs);
                o.put("byp", bypassMs);
                if (Double.isFinite(startSoc)) o.put("ss", startSoc);
                if (Double.isFinite(endSoc)) o.put("es", endSoc);
                if (Double.isFinite(avgTempC)) o.put("at", avgTempC);
                if (Double.isFinite(peakTempC)) o.put("pt", peakTempC);
            } catch (Exception ignored) { }
            return o;
        }

        static GamingSession fromJson(JSONObject o) {
            if (o == null || o.optLong("dur", 0L) <= 0L) return null;
            GamingSession s = new GamingSession();
            s.startTime = o.optLong("st", 0L);
            s.endTime = o.optLong("et", 0L);
            s.durationMs = o.optLong("dur", 0L);
            s.bypassMs = Math.max(0L, o.optLong("byp", 0L));
            s.startSoc = o.optDouble("ss", Double.NaN);
            s.endSoc = o.optDouble("es", Double.NaN);
            s.avgTempC = o.optDouble("at", Double.NaN);
            s.peakTempC = o.optDouble("pt", Double.NaN);
            return s;
        }
    }

    static final class HeatComparison {
        final int bypassSessions;
        final int normalSessions;
        final double bypassAvgTempC;
        final double normalAvgTempC;
        final double bypassPeakTempC;
        final double normalPeakTempC;
        final double savedAvgTempC;
        final double savedPeakTempC;

        HeatComparison(int bypassSessions, int normalSessions,
                       double bypassAvgTempC, double normalAvgTempC,
                       double bypassPeakTempC, double normalPeakTempC) {
            this.bypassSessions = bypassSessions;
            this.normalSessions = normalSessions;
            this.bypassAvgTempC = bypassAvgTempC;
            this.normalAvgTempC = normalAvgTempC;
            this.bypassPeakTempC = bypassPeakTempC;
            this.normalPeakTempC = normalPeakTempC;
            this.savedAvgTempC = Double.isFinite(normalAvgTempC) && Double.isFinite(bypassAvgTempC)
                    ? normalAvgTempC - bypassAvgTempC : Double.NaN;
            this.savedPeakTempC = Double.isFinite(normalPeakTempC) && Double.isFinite(bypassPeakTempC)
                    ? normalPeakTempC - bypassPeakTempC : Double.NaN;
        }

        boolean hasComparison() {
            return bypassSessions > 0 && normalSessions > 0 && Double.isFinite(savedPeakTempC);
        }
    }

    private GamingSessionTracker() { }

    static boolean isBypassSample(TrendPoint p) {
        if (p == null || !p.plugged) return false;
        if (p.bypassActive) return true;
        return MeasurementRules.validSoc(p.soc) && p.soc < 98.0
                && Double.isFinite(p.currentMa)
                && Math.abs(p.currentMa) <= ChargeSpeed.BYPASS_CURRENT_AUTO_MA;
    }

    /** Extracts screen-on plugged sessions lasting >= 5 min from continuous trend points. */
    static List<GamingSession> extractFromTrends(List<TrendPoint> points) {
        if (points == null || points.size() < 2) return Collections.emptyList();
        List<GamingSession> out = new ArrayList<>();
        GamingSession active = null;
        double tempSum = 0.0;
        int tempCount = 0;

        for (int i = 1; i < points.size(); i++) {
            TrendPoint prev = points.get(i - 1);
            TrendPoint cur = points.get(i);
            boolean gamingPair = prev != null && cur != null
                    && cur.connectsTo(prev)
                    && prev.plugged && cur.plugged
                    && prev.screenKnown && cur.screenKnown
                    && prev.interactive && cur.interactive;
            if (gamingPair) {
                long dt = cur.elapsed - prev.elapsed;
                if (active == null) {
                    active = new GamingSession();
                    active.startTime = prev.time;
                    active.startSoc = prev.soc;
                    tempSum = 0.0;
                    tempCount = 0;
                    if (Double.isFinite(prev.temperatureC)) {
                        tempSum += prev.temperatureC;
                        tempCount++;
                        active.peakTempC = prev.temperatureC;
                    }
                }
                active.endTime = cur.time;
                active.endSoc = cur.soc;
                active.durationMs += dt;
                if (isBypassSample(prev) && isBypassSample(cur)) {
                    active.bypassMs += dt;
                }
                if (Double.isFinite(cur.temperatureC)) {
                    tempSum += cur.temperatureC;
                    tempCount++;
                    active.peakTempC = Double.isFinite(active.peakTempC)
                            ? Math.max(active.peakTempC, cur.temperatureC) : cur.temperatureC;
                }
            } else if (active != null) {
                finalizeSession(active, tempSum, tempCount, out);
                active = null;
            }
        }
        if (active != null) {
            finalizeSession(active, tempSum, tempCount, out);
        }
        return out;
    }

    private static void finalizeSession(GamingSession s, double tempSum, int tempCount, List<GamingSession> out) {
        if (s.durationMs >= MIN_SESSION_MS) {
            s.avgTempC = tempCount > 0 ? tempSum / tempCount : Double.NaN;
            out.add(s);
        }
    }

    /** Compares bypass-dominant gaming sessions (>=50%) vs normal charging gaming sessions (<20%). */
    static HeatComparison compareBypassHeat(List<GamingSession> sessions) {
        if (sessions == null || sessions.isEmpty()) {
            return new HeatComparison(0, 0, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
        }
        int bypCount = 0, normCount = 0;
        double bypAvgSum = 0.0, normAvgSum = 0.0;
        int bypAvgN = 0, normAvgN = 0;
        double bypPeakSum = 0.0, normPeakSum = 0.0;
        int bypPeakN = 0, normPeakN = 0;

        for (int i = 0; i < sessions.size(); i++) {
            GamingSession s = sessions.get(i);
            if (s == null || s.durationMs < MIN_SESSION_MS) continue;
            double pct = s.bypassPct();
            if (pct >= 50.0) {
                bypCount++;
                if (Double.isFinite(s.avgTempC)) { bypAvgSum += s.avgTempC; bypAvgN++; }
                if (Double.isFinite(s.peakTempC)) { bypPeakSum += s.peakTempC; bypPeakN++; }
            } else if (pct < 20.0) {
                normCount++;
                if (Double.isFinite(s.avgTempC)) { normAvgSum += s.avgTempC; normAvgN++; }
                if (Double.isFinite(s.peakTempC)) { normPeakSum += s.peakTempC; normPeakN++; }
            }
        }
        return new HeatComparison(
                bypCount, normCount,
                bypAvgN > 0 ? bypAvgSum / bypAvgN : Double.NaN,
                normAvgN > 0 ? normAvgSum / normAvgN : Double.NaN,
                bypPeakN > 0 ? bypPeakSum / bypPeakN : Double.NaN,
                normPeakN > 0 ? normPeakSum / normPeakN : Double.NaN);
    }

    /** Merges persisted gaming sessions with newly derived ones without duplicating overlapping starts. */
    static List<GamingSession> merge(List<GamingSession> stored, List<GamingSession> derived) {
        List<GamingSession> out = new ArrayList<>();
        if (stored != null) out.addAll(stored);
        if (derived != null) {
            for (GamingSession d : derived) {
                if (d == null) continue;
                boolean duplicate = false;
                for (int i = 0; i < out.size(); i++) {
                    GamingSession s = out.get(i);
                    if (Math.abs(s.startTime - d.startTime) <= 5 * 60_000L) {
                        if (d.durationMs > s.durationMs) out.set(i, d);
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate) out.add(d);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.endTime, a.endTime));
        return out;
    }
}
