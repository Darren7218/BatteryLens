package com.darren.batterylens;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure battery wear math: internal resistance (ΔV/ΔI), health projection to 80%, and stress score. */
final class BatteryHealthAnalysis {
    static final class ResistanceSample {
        final long timeMs;
        final double ohm;
        final double deltaMv;
        final double deltaMa;
        final double soc;
        final double tempC;

        ResistanceSample(long timeMs, double ohm, double deltaMv, double deltaMa, double soc, double tempC) {
            this.timeMs = timeMs;
            this.ohm = ohm;
            this.deltaMv = deltaMv;
            this.deltaMa = deltaMa;
            this.soc = soc;
            this.tempC = tempC;
        }
    }

    static final class HealthProjection {
        final double slopePctPerYear;
        final double interceptPct;
        final double bandStdPct;
        final long anchorTimeMs;
        final double monthsTo80;
        final int sessionCount;
        final int spanDays;

        HealthProjection(double slopePctPerYear, double interceptPct, double bandStdPct,
                         long anchorTimeMs, double monthsTo80, int sessionCount, int spanDays) {
            this.slopePctPerYear = slopePctPerYear;
            this.interceptPct = interceptPct;
            this.bandStdPct = bandStdPct;
            this.anchorTimeMs = anchorTimeMs;
            this.monthsTo80 = monthsTo80;
            this.sessionCount = sessionCount;
            this.spanDays = spanDays;
        }

        double predictedAt(long timeMs) {
            double years = (timeMs - anchorTimeMs) / (365.25 * 86_400_000.0);
            return interceptPct + slopePctPerYear * years;
        }
    }

    static final class DailyStress {
        final long dayStartMs;
        final int score;
        final long highSocMs;
        final long warm35Ms;
        final long hot40Ms;
        final long deepDrainMs;
        final long fastHeatMs;

        DailyStress(long dayStartMs, int score, long highSocMs, long warm35Ms,
                    long hot40Ms, long deepDrainMs, long fastHeatMs) {
            this.dayStartMs = dayStartMs;
            this.score = score;
            this.highSocMs = highSocMs;
            this.warm35Ms = warm35Ms;
            this.hot40Ms = hot40Ms;
            this.deepDrainMs = deepDrainMs;
            this.fastHeatMs = fastHeatMs;
        }
    }

    private BatteryHealthAnalysis() { }

    /**
     * Estimates internal resistance R = ΔV / ΔI (Ω) from a sharp current transition (e.g. plug/unplug).
     * Rejects noisy, mismatched-polarity, or physically implausible readings.
     */
    static ResistanceSample estimateResistance(
            long timeMs, int prevVoltageMv, int curVoltageMv,
            double prevCurrentMa, double curCurrentMa,
            long elapsedGapMs, boolean sameBoot, double soc, double tempC) {
        if (!sameBoot || elapsedGapMs <= 0L || elapsedGapMs > 120_000L) return null;
        if (prevVoltageMv <= 2500 || curVoltageMv <= 2500) return null;
        if (!Double.isFinite(prevCurrentMa) || !Double.isFinite(curCurrentMa)) return null;
        double dI = curCurrentMa - prevCurrentMa;
        double dV = curVoltageMv - prevVoltageMv;
        if (Math.abs(dI) < 250.0 || Math.abs(dV) < 5.0 || Math.abs(dV) > 650.0) return null;
        // Ohm's law polarity check: rising charge current raises terminal voltage.
        double ohm = dV / dI;
        if (!Double.isFinite(ohm) || ohm < 0.01 || ohm > 1.50) return null;
        return new ResistanceSample(timeMs, ohm, dV, dI, soc, tempC);
    }

    static double medianOhm(List<ResistanceSample> samples) {
        if (samples == null || samples.isEmpty()) return Double.NaN;
        List<Double> vals = new ArrayList<>(samples.size());
        for (int i = 0; i < samples.size(); i++) {
            ResistanceSample s = samples.get(i);
            if (s != null && Double.isFinite(s.ohm) && s.ohm >= 0.01 && s.ohm <= 1.50) {
                vals.add(s.ohm);
            }
        }
        if (vals.isEmpty()) return Double.NaN;
        Collections.sort(vals);
        int n = vals.size();
        return n % 2 == 1 ? vals.get(n / 2) : 0.5 * (vals.get(n / 2 - 1) + vals.get(n / 2));
    }

    /** Computes linear health trend, 1-sigma confidence band, and projected months to 80%. */
    static HealthProjection projectHealth(List<CalibrationStore.Session> sessions, float designMah) {
        if (sessions == null || designMah <= 0f) return null;
        List<Long> ts = new ArrayList<>();
        List<Double> pcts = new ArrayList<>();
        long minT = Long.MAX_VALUE;
        long maxT = Long.MIN_VALUE;
        for (int i = 0; i < sessions.size(); i++) {
            CalibrationStore.Session s = sessions.get(i);
            if (s == null || !s.used || s.endTime <= 0L || !Double.isFinite(s.fccMah) || s.fccMah <= 0.0) continue;
            double pct = 100.0 * s.fccMah / designMah;
            if (!Double.isFinite(pct) || pct < 40.0 || pct > 120.0) continue;
            ts.add(s.endTime);
            pcts.add(pct);
            if (s.endTime < minT) minT = s.endTime;
            if (s.endTime > maxT) maxT = s.endTime;
        }
        int n = ts.size();
        if (n < 3) return null;
        double msPerYear = 365.25 * 86_400_000.0;
        long spanMs = Math.max(0L, maxT - minT);
        int spanDays = (int) Math.round(spanMs / 86_400_000.0);

        double sumX = 0.0, sumY = 0.0;
        for (int i = 0; i < n; i++) {
            sumX += (ts.get(i) - minT) / msPerYear;
            sumY += pcts.get(i);
        }
        double meanX = sumX / n;
        double meanY = sumY / n;
        double num = 0.0, den = 0.0;
        for (int i = 0; i < n; i++) {
            double dx = (ts.get(i) - minT) / msPerYear - meanX;
            num += dx * (pcts.get(i) - meanY);
            den += dx * dx;
        }
        double slope = (den > 1e-9 && spanDays >= 7) ? num / den : 0.0;
        double intercept = meanY - slope * meanX;
        double sqErr = 0.0;
        for (int i = 0; i < n; i++) {
            double x = (ts.get(i) - minT) / msPerYear;
            double err = pcts.get(i) - (intercept + slope * x);
            sqErr += err * err;
        }
        double std = n > 2 ? Math.sqrt(sqErr / (n - 2)) : 0.0;
        if (!Double.isFinite(std) || std < 0.8) std = 0.8;
        if (std > 8.0) std = 8.0;

        double monthsTo80 = Double.NaN;
        double latestPredicted = intercept + slope * ((maxT - minT) / msPerYear);
        if (n >= 4 && spanDays >= 14 && slope < -0.5 && latestPredicted > 80.0) {
            double years = (latestPredicted - 80.0) / (-slope);
            if (Double.isFinite(years) && years > 0.0 && years <= 20.0) {
                monthsTo80 = years * 12.0;
            }
        }
        return new HealthProjection(slope, intercept, std, minT, monthsTo80, n, spanDays);
    }

    static int stressScoreFromDurations(
            long highSocMs, long warm35Ms, long hot40Ms, long deepDrainMs, long fastHeatMs) {
        double hour = 3_600_000.0;
        double highSocPts = Math.min(25.0, (highSocMs / hour) * 4.0);
        double warmPts = Math.min(20.0, (warm35Ms / hour) * 5.0);
        double hotPts = Math.min(25.0, (hot40Ms / hour) * 25.0);
        double deepPts = Math.min(15.0, (deepDrainMs / hour) * 10.0);
        double fastHeatPts = Math.min(15.0, (fastHeatMs / hour) * 18.0);
        return (int) Math.max(0L, Math.min(100L, Math.round(highSocPts + warmPts + hotPts + deepPts + fastHeatPts)));
    }

    static String stressLabel(int score) {
        if (score < 20) return "Low";
        if (score < 45) return "Moderate";
        if (score < 70) return "High";
        return "Severe";
    }

    /** Computes a daily stress score (0–100) series over the provided trend window. */
    static List<DailyStress> computeDailyStressSeries(List<TrendPoint> points, int maxDays) {
        if (points == null || points.size() < 2) return Collections.emptyList();
        Map<Long, long[]> buckets = new LinkedHashMap<>();
        Calendar cal = Calendar.getInstance();
        for (int i = 1; i < points.size(); i++) {
            TrendPoint prev = points.get(i - 1);
            TrendPoint cur = points.get(i);
            if (prev == null || cur == null || !cur.connectsTo(prev)) continue;
            long dt = cur.elapsed - prev.elapsed;
            cal.setTimeInMillis(cur.time);
            cal.set(Calendar.HOUR_OF_DAY, 0);
            cal.set(Calendar.MINUTE, 0);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            long dayStart = cal.getTimeInMillis();
            long[] b = buckets.get(dayStart);
            if (b == null) {
                b = new long[5]; // highSoc, warm35, hot40, deepDrain, fastHeat
                buckets.put(dayStart, b);
            }
            if (MeasurementRules.validSoc(prev.soc) && MeasurementRules.validSoc(cur.soc)) {
                if (prev.soc >= 85.0 && cur.soc >= 85.0) b[0] += dt;
                if (!prev.plugged && !cur.plugged && prev.soc <= 15.0 && cur.soc <= 15.0) b[3] += dt;
            }
            if (Double.isFinite(prev.temperatureC) && Double.isFinite(cur.temperatureC)) {
                if (prev.temperatureC >= 35.0 && cur.temperatureC >= 35.0) b[1] += dt;
                if (prev.temperatureC >= 40.0 && cur.temperatureC >= 40.0) b[2] += dt;
                if (cur.plugged && Double.isFinite(cur.powerW) && cur.powerW >= ChargeSpeed.STANDARD_MAX_W
                        && cur.temperatureC >= 37.0) {
                    b[4] += dt;
                }
            }
        }
        List<DailyStress> out = new ArrayList<>(buckets.size());
        for (Map.Entry<Long, long[]> e : buckets.entrySet()) {
            long[] b = e.getValue();
            int score = stressScoreFromDurations(b[0], b[1], b[2], b[3], b[4]);
            out.add(new DailyStress(e.getKey(), score, b[0], b[1], b[2], b[3], b[4]));
        }
        Collections.sort(out, (a, b) -> Long.compare(a.dayStartMs, b.dayStartMs));
        if (maxDays > 0 && out.size() > maxDays) {
            return new ArrayList<>(out.subList(out.size() - maxDays, out.size()));
        }
        return out;
    }
}
