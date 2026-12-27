package com.darren.batterylens;

import android.os.BatteryManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Identifies, labels, and compares chargers/cables by plug type and negotiated capability. */
final class ChargerProfiles {
    static final class Profile {
        final String key;
        String customName;
        final int plugType;
        double negotiatedMaxW;
        int maxVoltageMv;
        int sessionCount;
        double avgPeakPowerW;
        double bestPeakPowerW;
        double maxTempC;
        long lastSeenMs;

        Profile(String key, String customName, int plugType, double negotiatedMaxW, int maxVoltageMv,
                int sessionCount, double avgPeakPowerW, double bestPeakPowerW, double maxTempC, long lastSeenMs) {
            this.key = key == null ? "" : key;
            this.customName = customName == null ? "" : customName.trim();
            this.plugType = plugType;
            this.negotiatedMaxW = negotiatedMaxW;
            this.maxVoltageMv = maxVoltageMv;
            this.sessionCount = sessionCount;
            this.avgPeakPowerW = avgPeakPowerW;
            this.bestPeakPowerW = bestPeakPowerW;
            this.maxTempC = maxTempC;
            this.lastSeenMs = lastSeenMs;
        }

        boolean isUnderperforming() {
            return ChargerProfiles.isUnderperforming(this);
        }
    }

    private ChargerProfiles() { }

    static String plugToken(int plugType) {
        if ((plugType & BatteryManager.BATTERY_PLUGGED_AC) != 0) return "AC";
        if ((plugType & BatteryManager.BATTERY_PLUGGED_USB) != 0) return "USB";
        if ((plugType & BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0) return "WIRELESS";
        if ((plugType & 8) != 0) return "DOCK";
        return "UNKNOWN";
    }

    static int bucketWatts(double negotiatedMaxW) {
        if (!Double.isFinite(negotiatedMaxW) || negotiatedMaxW < 1.0) return 0;
        if (negotiatedMaxW < 8.0) return 5;
        if (negotiatedMaxW < 12.5) return 10;
        if (negotiatedMaxW < 16.5) return 15;
        if (negotiatedMaxW < 21.5) return 18;
        if (negotiatedMaxW < 29.0) return 25;
        if (negotiatedMaxW < 38.0) return 33;
        if (negotiatedMaxW < 52.0) return 45;
        if (negotiatedMaxW < 72.0) return 65;
        if (negotiatedMaxW < 92.0) return 80;
        if (negotiatedMaxW < 110.0) return 100;
        return (int) (Math.round(negotiatedMaxW / 20.0) * 20);
    }

    static int bucketVoltageV(int maxVoltageUvOrMv) {
        if (maxVoltageUvOrMv <= 0) return 0;
        int mv = maxVoltageUvOrMv > 100_000 ? maxVoltageUvOrMv / 1000 : maxVoltageUvOrMv;
        if (mv < 6_500) return 5;
        if (mv < 10_500) return 9;
        if (mv < 13_500) return 12;
        if (mv < 17_500) return 15;
        return 20;
    }

    /** Stable grouping key from plug type, bucketed negotiated wattage, and voltage tier. */
    static String profileKey(int plugType, double negotiatedMaxW, int maxChargingVoltageUvOrMv) {
        String plug = plugToken(plugType);
        if ("UNKNOWN".equals(plug)) return "";
        int wBucket = bucketWatts(negotiatedMaxW);
        int vBucket = bucketVoltageV(maxChargingVoltageUvOrMv);
        if (wBucket <= 0) return plug + ":auto";
        return vBucket > 0
                ? String.format(Locale.US, "%s:%dW:%dV", plug, wBucket, vBucket)
                : String.format(Locale.US, "%s:%dW", plug, wBucket);
    }

    static String displayName(Profile p, String localizedPlugLabel) {
        if (p == null) return localizedPlugLabel == null ? "" : localizedPlugLabel;
        if (p.customName != null && !p.customName.isEmpty()) return p.customName;
        String base = localizedPlugLabel != null && !localizedPlugLabel.isEmpty()
                ? localizedPlugLabel : plugToken(p.plugType);
        int wBucket = bucketWatts(p.negotiatedMaxW);
        int vBucket = bucketVoltageV(p.maxVoltageMv);
        if (wBucket > 0 && vBucket > 0) return base + " · " + wBucket + "W (" + vBucket + "V)";
        if (wBucket > 0) return base + " · " + wBucket + "W";
        return base;
    }

    /** Flags chargers consistently delivering less than 55% of a >=15W negotiated ceiling. */
    static boolean isUnderperforming(Profile p) {
        if (p == null || p.sessionCount < 1) return false;
        if (!Double.isFinite(p.negotiatedMaxW) || p.negotiatedMaxW < 15.0) return false;
        double measured = Double.isFinite(p.bestPeakPowerW) && p.bestPeakPowerW > 0
                ? p.bestPeakPowerW : p.avgPeakPowerW;
        return Double.isFinite(measured) && measured > 0.0 && measured < p.negotiatedMaxW * 0.55;
    }

    /** Aggregates saved sessions with stored custom names, ranked by real peak watts delivered. */
    static List<Profile> buildRanked(
            List<CalibrationStore.Session> sessions, Map<String, String> customNames,
            Map<String, Profile> persisted) {
        Map<String, Acc> map = new LinkedHashMap<>();
        if (persisted != null) {
            for (Profile p : persisted.values()) {
                if (p == null || p.key.isEmpty()) continue;
                Acc a = new Acc(p.key, p.plugType);
                a.customName = p.customName;
                a.negotiatedMaxW = p.negotiatedMaxW;
                a.maxVoltageMv = p.maxVoltageMv;
                a.lastSeenMs = p.lastSeenMs;
                map.put(p.key, a);
            }
        }
        if (sessions != null) {
            for (int i = 0; i < sessions.size(); i++) {
                CalibrationStore.Session s = sessions.get(i);
                if (s == null || s.plugType <= 0) continue;
                String key = s.chargerKey != null && !s.chargerKey.isEmpty()
                        ? s.chargerKey
                        : profileKey(s.plugType, s.negotiatedMaxW, s.maxChargingVoltageMv);
                if (key.isEmpty()) continue;
                Acc a = map.get(key);
                if (a == null) {
                    a = new Acc(key, s.plugType);
                    map.put(key, a);
                }
                a.add(s);
            }
        }
        if (map.isEmpty()) return Collections.emptyList();
        List<Profile> out = new ArrayList<>(map.size());
        for (Acc a : map.values()) {
            if (customNames != null && customNames.containsKey(a.key)) {
                String n = customNames.get(a.key);
                a.customName = n == null ? "" : n.trim();
            }
            if (a.sessionCount == 0 && (a.customName == null || a.customName.isEmpty())) continue;
            out.add(a.build());
        }
        Collections.sort(out, (x, y) -> {
            double px = Double.isFinite(x.avgPeakPowerW) ? x.avgPeakPowerW : -1.0;
            double py = Double.isFinite(y.avgPeakPowerW) ? y.avgPeakPowerW : -1.0;
            int cmp = Double.compare(py, px);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(y.sessionCount, x.sessionCount);
            return cmp != 0 ? cmp : x.key.compareTo(y.key);
        });
        return out;
    }

    private static final class Acc {
        final String key;
        final int plugType;
        String customName = "";
        double negotiatedMaxW = Double.NaN;
        int maxVoltageMv;
        int sessionCount;
        double peakSum;
        int peakCount;
        double bestPeak = Double.NaN;
        double maxTemp = Double.NaN;
        long lastSeenMs;

        Acc(String key, int plugType) {
            this.key = key;
            this.plugType = plugType;
        }

        void add(CalibrationStore.Session s) {
            sessionCount++;
            if (Double.isFinite(s.negotiatedMaxW) && s.negotiatedMaxW > 0) {
                negotiatedMaxW = Double.isFinite(negotiatedMaxW)
                        ? Math.max(negotiatedMaxW, s.negotiatedMaxW) : s.negotiatedMaxW;
            }
            if (s.maxChargingVoltageMv > maxVoltageMv) maxVoltageMv = s.maxChargingVoltageMv;
            if (Double.isFinite(s.peakPowerW) && s.peakPowerW > 0 && s.peakPowerW <= 300) {
                peakSum += s.peakPowerW;
                peakCount++;
                bestPeak = Double.isFinite(bestPeak) ? Math.max(bestPeak, s.peakPowerW) : s.peakPowerW;
            }
            if (Double.isFinite(s.maxTemp)) {
                maxTemp = Double.isFinite(maxTemp) ? Math.max(maxTemp, s.maxTemp) : s.maxTemp;
            }
            if (s.endTime > lastSeenMs) lastSeenMs = s.endTime;
        }

        Profile build() {
            return new Profile(
                    key, customName, plugType, negotiatedMaxW, maxVoltageMv, sessionCount,
                    peakCount > 0 ? peakSum / peakCount : Double.NaN,
                    bestPeak, maxTemp, lastSeenMs);
        }
    }
}
