package com.darren.batterylens;

import java.util.List;
import java.util.Locale;

/** Produces concise, data-backed charging habit suggestions from observed device history. */
final class ChargeHabitTips {
    private ChargeHabitTips() { }

    static String tipFor(
            List<CalibrationStore.Session> sessions,
            InsightAnalysis insights,
            BatteryForecaster.Forecast forecast,
            int configuredLimitPct) {
        if (insights != null && insights.hotMs40 >= 20 * 60_000L) {
            long min = insights.hotMs40 / 60_000L;
            return String.format(Locale.getDefault(),
                    "Tip: battery spent %dm at ≥40°C in the last 24h. Avoid fast charging or heavy use while warm.",
                    min);
        }

        boolean unprotectedLimit = configuredLimitPct == 0 || configuredLimitPct >= 95;
        if (sessions != null && sessions.size() >= 3) {
            int fullCount = 0;
            int warmFullCount = 0;
            int recentTotal = Math.min(8, sessions.size());
            for (int i = sessions.size() - recentTotal; i < sessions.size(); i++) {
                CalibrationStore.Session s = sessions.get(i);
                if (s == null) continue;
                boolean highEnd = s.endSoc >= 95.0;
                if (highEnd) {
                    fullCount++;
                    if (Double.isFinite(s.maxTemp) && s.maxTemp >= 37.0) {
                        warmFullCount++;
                    }
                }
            }
            if (warmFullCount >= 2 && unprotectedLimit) {
                return "Tip: recent charges reached ≥95% while warm (≥37°C). Enabling an 80–85% protection limit helps slow capacity fade.";
            }
            if (fullCount >= 3 && unprotectedLimit) {
                return "Tip: most recent charges went above 95%. Setting an 85% limit on plugged-in days lowers high-voltage stress.";
            }
        }

        if (insights != null && insights.unusualIdle()) {
            return String.format(Locale.getDefault(),
                    "Tip: recent idle drain (%.1f%%/h) is above your earlier %.1f%%/h baseline. Check background wake apps.",
                    insights.recentIdleRate, insights.baselineIdleRate);
        }

        if (forecast != null && forecast.fadeValid && Double.isFinite(forecast.annualFadePct)
                && forecast.annualFadePct >= 8.0 && unprotectedLimit) {
            return String.format(Locale.getDefault(),
                    "Tip: estimated aging pace is ~%.1f%%/yr under current heat and full-charge habits; an 80–85%% cap helps reduce wear.",
                    forecast.annualFadePct);
        }
        return null;
    }
}
