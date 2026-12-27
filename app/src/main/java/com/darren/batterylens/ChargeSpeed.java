package com.darren.batterylens;

import android.os.BatteryManager;

/** Classifies live battery-side charging power (W) and Android negotiated charger ceilings. */
final class ChargeSpeed {
    enum Tier {
        NONE,
        NOT_GAINING,
        SLOW,
        STANDARD,
        FAST,
        SUPER_FAST
    }

    static final double SLOW_MAX_W = 5.0;
    static final double STANDARD_MAX_W = 13.0;
    static final double FAST_MAX_W = 22.0;
    static final double BYPASS_CURRENT_AUTO_MA = 60.0;
    static final double BYPASS_CURRENT_MANUAL_MA = 120.0;

    private ChargeSpeed() { }

    static Tier classify(boolean plugged, int status, double currentNowMa, double batteryPowerW) {
        if (!plugged
                || status == BatteryManager.BATTERY_STATUS_FULL
                || status == BatteryManager.BATTERY_STATUS_NOT_CHARGING) {
            return Tier.NONE;
        }
        if (Double.isFinite(currentNowMa) && currentNowMa <= 0.0) {
            return Tier.NOT_GAINING;
        }
        if (!Double.isFinite(batteryPowerW) || batteryPowerW <= 0.0) {
            return Tier.NONE;
        }
        if (batteryPowerW < SLOW_MAX_W) return Tier.SLOW;
        if (batteryPowerW < STANDARD_MAX_W) return Tier.STANDARD;
        if (batteryPowerW < FAST_MAX_W) return Tier.FAST;
        return Tier.SUPER_FAST;
    }

    static boolean isFast(Tier tier) {
        return tier == Tier.FAST || tier == Tier.SUPER_FAST;
    }

    static double negotiatedWatts(int maxCurrentUa, int maxVoltageUv) {
        if (maxCurrentUa < 100_000 || maxCurrentUa > 25_000_000
                || maxVoltageUv < 3_000_000 || maxVoltageUv > 25_000_000) {
            return Double.NaN;
        }
        double watts = ((double) maxCurrentUa * (double) maxVoltageUv) / 1_000_000_000_000.0;
        return (watts >= 0.5 && watts <= 300.0) ? watts : Double.NaN;
    }

    static double signedWatts(int currentNowUa, int voltageMv) {
        if (currentNowUa == Integer.MIN_VALUE || voltageMv == Integer.MIN_VALUE || voltageMv <= 0) {
            return Double.NaN;
        }
        return ((double) currentNowUa * (double) voltageMv) / 1_000_000_000.0;
    }

    static boolean isThrottledBelowNegotiated(
            double soc, double tempC, double livePowerW, double negotiatedMaxW) {
        return MeasurementRules.validSoc(soc) && soc < 75.0
                && (!Double.isFinite(tempC) || tempC < 38.0)
                && Double.isFinite(negotiatedMaxW) && negotiatedMaxW >= 15.0
                && Double.isFinite(livePowerW) && livePowerW > 0.0 && livePowerW < SLOW_MAX_W;
    }

    /** Detects hardware bypass charging where external power runs the phone without charging the battery. */
    static boolean isBypassCharging(
            boolean plugged, int status, double soc, double currentNowMa,
            int protectionLimitPct, boolean manualBypassEnabled) {
        if (!plugged || !MeasurementRules.validSoc(soc) || soc >= 98.0
                || status == BatteryManager.BATTERY_STATUS_FULL) {
            return false;
        }
        boolean statusStopped = (status == BatteryManager.BATTERY_STATUS_NOT_CHARGING);
        if (manualBypassEnabled) {
            return statusStopped
                    || (Double.isFinite(currentNowMa) && Math.abs(currentNowMa) <= BYPASS_CURRENT_MANUAL_MA);
        }
        if (soc < 15.0) return false;
        boolean atLimit = MeasurementRules.pausedLimit(protectionLimitPct, soc, true) >= 0;
        if (atLimit) return false;
        return statusStopped
                || (Double.isFinite(currentNowMa) && Math.abs(currentNowMa) <= BYPASS_CURRENT_AUTO_MA);
    }

    static String shortLabel(Tier tier) {
        if (tier == null) return "";
        switch (tier) {
            case SUPER_FAST: return "Super fast";
            case FAST: return "Fast";
            case STANDARD: return "Standard";
            case SLOW: return "Slow";
            case NOT_GAINING: return "No gain";
            case NONE:
            default: return "";
        }
    }

    static String notificationState(Tier tier) {
        if (tier == null) return "Charging";
        switch (tier) {
            case SUPER_FAST: return "Super fast";
            case FAST: return "Fast charge";
            case SLOW: return "Slow charge";
            case NOT_GAINING: return "Not gaining";
            case STANDARD:
            case NONE:
            default: return "Charging";
        }
    }
}
