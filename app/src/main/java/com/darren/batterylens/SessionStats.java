package com.darren.batterylens;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Aggregates completed charging sessions by power source for charger comparison. */
final class SessionStats {
    static final class SourceSummary {
        final int plugType;
        final int count;
        final double avgPeakPowerW;
        final double maxTempC;
        final double avgRatePctPerHour;

        SourceSummary(int plugType, int count, double avgPeakPowerW, double maxTempC, double avgRatePctPerHour) {
            this.plugType = plugType;
            this.count = count;
            this.avgPeakPowerW = avgPeakPowerW;
            this.maxTempC = maxTempC;
            this.avgRatePctPerHour = avgRatePctPerHour;
        }
    }

    private static final class Accumulator {
        final int plugType;
        int count;
        double peakSum;
        int peakCount;
        double maxTemp = Double.NaN;
        double rateSum;
        int rateCount;

        Accumulator(int plugType) {
            this.plugType = plugType;
        }

        void add(CalibrationStore.Session s) {
            count++;
            if (Double.isFinite(s.peakPowerW) && s.peakPowerW > 0 && s.peakPowerW <= 300) {
                peakSum += s.peakPowerW;
                peakCount++;
            }
            if (Double.isFinite(s.maxTemp)) {
                maxTemp = Double.isFinite(maxTemp) ? Math.max(maxTemp, s.maxTemp) : s.maxTemp;
            }
            long duration = s.durationMs();
            double delta = s.deltaSoc();
            if (duration >= 5 * 60_000L && delta >= 3.0) {
                double rate = delta * 3_600_000.0 / duration;
                if (Double.isFinite(rate) && rate > 0 && rate <= 500) {
                    rateSum += rate;
                    rateCount++;
                }
            }
        }

        SourceSummary build() {
            return new SourceSummary(
                    plugType,
                    count,
                    peakCount > 0 ? peakSum / peakCount : Double.NaN,
                    maxTemp,
                    rateCount > 0 ? rateSum / rateCount : Double.NaN);
        }
    }

    private SessionStats() { }

    /** Groups sessions with a known plug type, ordered by session count descending. */
    static List<SourceSummary> byPowerSource(List<CalibrationStore.Session> sessions) {
        if (sessions == null || sessions.isEmpty()) return Collections.emptyList();
        Map<Integer, Accumulator> groups = new LinkedHashMap<>();
        for (int i = 0; i < sessions.size(); i++) {
            CalibrationStore.Session s = sessions.get(i);
            if (s == null || s.plugType <= 0) continue;
            Accumulator acc = groups.get(s.plugType);
            if (acc == null) {
                acc = new Accumulator(s.plugType);
                groups.put(s.plugType, acc);
            }
            acc.add(s);
        }
        if (groups.isEmpty()) return Collections.emptyList();
        List<SourceSummary> result = new ArrayList<>(groups.size());
        for (Accumulator acc : groups.values()) {
            result.add(acc.build());
        }
        Collections.sort(result, (a, b) -> {
            int cmp = Integer.compare(b.count, a.count);
            return cmp != 0 ? cmp : Integer.compare(a.plugType, b.plugType);
        });
        return result;
    }
}
