package com.darren.batterylens;

/** Stateful alert hysteresis plus quiet hours, overnight detection, throttle, and charge-by checks. */
final class AlertRules {
    static final int EVENT_TARGET = 1;
    static final int EVENT_HEAT = 2;
    static final int EVENT_LOW = 4;
    static final int EVENT_OVERNIGHT = 8;
    static final int EVENT_THROTTLE = 16;
    static final int EVENT_GAMING_HEAT = 32;
    static final int EVENT_CHARGE_BY = 64;

    static final class AlertEntry {
        final long timeMs;
        final String kind;
        final String title;
        final String message;

        AlertEntry(long timeMs, String kind, String title, String message) {
            this.timeMs = timeMs;
            this.kind = kind == null ? "" : kind;
            this.title = title == null ? "" : title;
            this.message = message == null ? "" : message;
        }
    }

    boolean targetSent, heatSent, lowSent;
    boolean overnightSent, throttleSent, gamingHeatSent, chargeBySent;
    int throttleStreak;
    int lastChargeByDay = -1;

    int evaluate(double soc, double temp, boolean plugged, int target, int heat, int low) {
        if (!plugged || soc < target - 2) targetSent = false;
        if (Double.isFinite(temp) && temp < heat - 3) heatSent = false;
        if (plugged || soc > low + 3) lowSent = false;
        int events = 0;
        if (plugged && MeasurementRules.validSoc(soc) && soc >= target && !targetSent) {
            events |= EVENT_TARGET; targetSent = true;
        }
        if (Double.isFinite(temp) && temp >= heat && !heatSent) { events |= EVENT_HEAT; heatSent = true; }
        if (low > 0 && !plugged && MeasurementRules.validSoc(soc) && soc <= low && !lowSent) {
            events |= EVENT_LOW; lowSent = true;
        }
        return events;
    }

    /** True when minute-of-day (0..1439) falls inside [startMin, endMin), supporting overnight wrap. */
    static boolean isQuietHour(int minuteOfDay, boolean enabled, int startMin, int endMin) {
        if (!enabled) return false;
        int cur = ((minuteOfDay % 1440) + 1440) % 1440;
        int s = ((startMin % 1440) + 1440) % 1440;
        int e = ((endMin % 1440) + 1440) % 1440;
        if (s == e) return false;
        if (s < e) return cur >= s && cur < e;
        return cur >= s || cur < e;
    }

    /** Detects sustained overnight charging (plugged >= 2h between 22:00–06:59 at >= 80%). */
    static boolean isOvernightCharging(int hourOfDay, boolean plugged, double soc, long pluggedDurationMs) {
        if (!plugged || !MeasurementRules.validSoc(soc) || soc < 80.0) return false;
        boolean nightHour = hourOfDay >= 22 || hourOfDay < 7;
        return nightHour && pluggedDurationMs >= 2L * 3_600_000L;
    }

    int evaluateExtended(
            double soc, double temp, boolean plugged, boolean screenOn, boolean bypassActive,
            double livePowerW, double negotiatedMaxW, long pluggedDurationMs,
            int hourOfDay, int minuteOfDay, int dayOfYear,
            boolean overnightEnabled, boolean throttleEnabled, int gamingHeatTarget,
            boolean chargeByEnabled, int chargeByTarget, int chargeByMin) {
        int events = 0;

        if (!plugged) {
            overnightSent = false;
            throttleSent = false;
            throttleStreak = 0;
        } else {
            if (overnightEnabled && !overnightSent
                    && isOvernightCharging(hourOfDay, true, soc, pluggedDurationMs)) {
                overnightSent = true;
                events |= EVENT_OVERNIGHT;
            }
            if (throttleEnabled && !bypassActive
                    && ChargeSpeed.isThrottledBelowNegotiated(soc, temp, livePowerW, negotiatedMaxW)) {
                throttleStreak++;
                if (throttleStreak >= 2 && !throttleSent) {
                    throttleSent = true;
                    events |= EVENT_THROTTLE;
                }
            } else {
                throttleStreak = 0;
            }
        }

        if (gamingHeatTarget > 0 && Double.isFinite(temp)) {
            if (temp < gamingHeatTarget - 3.0 || !plugged || !screenOn) {
                gamingHeatSent = false;
            } else if (temp >= gamingHeatTarget && !gamingHeatSent) {
                gamingHeatSent = true;
                events |= EVENT_GAMING_HEAT;
            }
        }

        if (chargeByEnabled && !plugged && MeasurementRules.validSoc(soc) && soc < chargeByTarget) {
            if (lastChargeByDay != dayOfYear) chargeBySent = false;
            int minNeeded = estimateMinutesToCharge(soc, chargeByTarget);
            int triggerMin = chargeByMin - minNeeded;
            int delta = ((minuteOfDay - triggerMin) % 1440 + 1440) % 1440;
            if (!chargeBySent && delta >= 0 && delta <= 20) {
                chargeBySent = true;
                lastChargeByDay = dayOfYear;
                events |= EVENT_CHARGE_BY;
            }
        }
        return events;
    }

    /** Conservative plug-in lead-time estimate (~0.75 min per % plus 10 min buffer). */
    static int estimateMinutesToCharge(double currentSoc, int targetSoc) {
        double gap = Math.max(0.0, targetSoc - currentSoc);
        return Math.max(15, Math.min(240, (int) Math.round(gap * 1.15 + 10.0)));
    }
}
