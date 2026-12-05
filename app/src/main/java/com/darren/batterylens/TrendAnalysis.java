package com.darren.batterylens;

import java.util.List;

final class TrendAnalysis {
    final long observedMs;
    final long chargingMs;
    final double drainPerHour, chargeGainPerHour, peakChargeW, minTemp, maxTemp, avgTemp;
    final int count;

    TrendAnalysis(List<TrendPoint> points) {
        long observed = 0, discharge = 0, charging = 0, gainMs = 0;
        double drop = 0, gainTotal = 0, tempSum = 0;
        int tempCount = 0;
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        double peakW = Double.NaN;
        for (int i = 0; i < points.size(); i++) {
            TrendPoint p = points.get(i);
            if (p.plugged && Double.isFinite(p.powerW) && p.powerW > 0.0) {
                peakW = Double.isFinite(peakW) ? Math.max(peakW, p.powerW) : p.powerW;
            }
            if (Double.isFinite(p.temperatureC)) {
                low = Math.min(low, p.temperatureC);
                high = Math.max(high, p.temperatureC);
                tempSum += p.temperatureC;
                tempCount++;
            }
            if (i == 0) continue;
            TrendPoint before = points.get(i - 1);
            if (!p.connectsTo(before)) continue;
            long dt = p.elapsed - before.elapsed;
            observed += dt;
            double delta = before.soc - p.soc;
            if (!p.plugged && !before.plugged && MeasurementRules.validSoc(p.soc)
                    && MeasurementRules.validSoc(before.soc) && delta >= 0 && delta <= 5) {
                discharge += dt;
                drop += delta;
            } else if (p.plugged && before.plugged) {
                charging += dt;
                double gain = p.soc - before.soc;
                if (MeasurementRules.validSoc(p.soc) && MeasurementRules.validSoc(before.soc)
                        && gain >= 0 && gain <= 10) {
                    gainMs += dt;
                    gainTotal += gain;
                }
            }
        }
        observedMs = observed;
        chargingMs = charging;
        count = points.size();
        // Avoid presenting one percentage-step over a short interval as a reliable rate.
        drainPerHour = discharge >= 30 * 60_000L && drop >= 2 ? drop * 3_600_000.0 / discharge : Double.NaN;
        chargeGainPerHour = gainMs >= 15 * 60_000L && gainTotal >= 2 ? gainTotal * 3_600_000.0 / gainMs : Double.NaN;
        minTemp = Double.isFinite(low) ? low : Double.NaN;
        maxTemp = Double.isFinite(high) ? high : Double.NaN;
        avgTemp = tempCount > 0 ? tempSum / tempCount : Double.NaN;
        peakChargeW = peakW;
    }
}
