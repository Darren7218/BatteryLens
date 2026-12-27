package com.darren.batterylens;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Portable single-file JSON backup/restore codec (v2, backwards-compatible with v1). */
final class BackupCodec {
    static final String FORMAT_ID = "batterylens-backup";
    static final int SCHEMA_VERSION = 2;

    static final class BackupData {
        float designCapacityMah;
        boolean autoEnabled = true;
        int measurementLimit;
        int learnedLimit;
        boolean alertsEnabled;
        int chargeTarget = 80;
        int heatTarget = 42;
        int lowTarget;
        boolean hotspotMarker;
        boolean bypassMode;
        int themeMode;
        int retentionDays = AppSettings.DEFAULT_RETENTION_DAYS;
        boolean quietHoursEnabled;
        int quietStartMin = AppSettings.DEFAULT_QUIET_START_MIN;
        int quietEndMin = AppSettings.DEFAULT_QUIET_END_MIN;
        boolean overnightAlertEnabled = true;
        boolean throttleAlertEnabled = true;
        boolean bypassNotifyEnabled;
        int gamingHeatTarget = 40;
        boolean chargeByEnabled;
        int chargeByTarget = 80;
        int chargeByMin = AppSettings.DEFAULT_CHARGE_BY_MIN;
        float observedCycles;
        long observedSinceMs;
        float forecastScale = 1.0f;
        float forecastMaeHours = Float.NaN;
        int forecastCheckCount;
        List<CalibrationStore.Session> sessions = new ArrayList<>();
        List<TrendPoint> trends = new ArrayList<>();
        List<ChargerProfiles.Profile> chargerProfiles = new ArrayList<>();
        List<GamingSessionTracker.GamingSession> gamingSessions = new ArrayList<>();
        List<BatteryHealthAnalysis.ResistanceSample> resistanceSamples = new ArrayList<>();
    }

    private BackupCodec() { }

    static String encode(BackupData data) throws Exception {
        if (data == null) throw new IllegalArgumentException("BackupData cannot be null");
        JSONObject root = new JSONObject();
        root.put("format", FORMAT_ID);
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("exportedAtMs", System.currentTimeMillis());

        JSONObject settings = new JSONObject();
        settings.put("designCapacityMah", Double.isFinite(data.designCapacityMah) ? data.designCapacityMah : 0.0);
        settings.put("autoEnabled", data.autoEnabled);
        settings.put("measurementLimit", data.measurementLimit);
        settings.put("learnedLimit", data.learnedLimit);
        settings.put("alertsEnabled", data.alertsEnabled);
        settings.put("chargeTarget", data.chargeTarget);
        settings.put("heatTarget", data.heatTarget);
        settings.put("lowTarget", data.lowTarget);
        settings.put("hotspotMarker", data.hotspotMarker);
        settings.put("bypassMode", data.bypassMode);
        settings.put("themeMode", data.themeMode);
        settings.put("retentionDays", data.retentionDays);
        settings.put("quietHoursEnabled", data.quietHoursEnabled);
        settings.put("quietStartMin", data.quietStartMin);
        settings.put("quietEndMin", data.quietEndMin);
        settings.put("overnightAlertEnabled", data.overnightAlertEnabled);
        settings.put("throttleAlertEnabled", data.throttleAlertEnabled);
        settings.put("bypassNotifyEnabled", data.bypassNotifyEnabled);
        settings.put("gamingHeatTarget", data.gamingHeatTarget);
        settings.put("chargeByEnabled", data.chargeByEnabled);
        settings.put("chargeByTarget", data.chargeByTarget);
        settings.put("chargeByMin", data.chargeByMin);
        root.put("settings", settings);

        JSONObject runtime = new JSONObject();
        runtime.put("observedCycles", Float.isFinite(data.observedCycles) ? data.observedCycles : 0f);
        runtime.put("observedSinceMs", Math.max(0L, data.observedSinceMs));
        runtime.put("forecastScale", Float.isFinite(data.forecastScale) ? data.forecastScale : 1.0f);
        if (Float.isFinite(data.forecastMaeHours)) runtime.put("forecastMaeHours", data.forecastMaeHours);
        runtime.put("forecastCheckCount", Math.max(0, data.forecastCheckCount));
        root.put("runtime", runtime);

        JSONArray sessionArr = new JSONArray();
        if (data.sessions != null) {
            for (CalibrationStore.Session s : data.sessions) {
                if (s != null) sessionArr.put(s.toJson());
            }
        }
        root.put("sessions", sessionArr);

        JSONArray trendArr = new JSONArray();
        if (data.trends != null) {
            for (TrendPoint p : data.trends) {
                if (p != null) trendArr.put(p.toJson());
            }
        }
        root.put("trends", trendArr);

        JSONArray chargerArr = new JSONArray();
        if (data.chargerProfiles != null) {
            for (ChargerProfiles.Profile cp : data.chargerProfiles) {
                if (cp == null || cp.key.isEmpty()) continue;
                JSONObject o = new JSONObject();
                o.put("key", cp.key);
                o.put("name", cp.customName);
                o.put("plug", cp.plugType);
                if (Double.isFinite(cp.negotiatedMaxW) && cp.negotiatedMaxW > 0) o.put("maxW", cp.negotiatedMaxW);
                o.put("maxMv", cp.maxVoltageMv);
                o.put("lastSeen", cp.lastSeenMs);
                chargerArr.put(o);
            }
        }
        root.put("chargerProfiles", chargerArr);

        JSONArray gamingArr = new JSONArray();
        if (data.gamingSessions != null) {
            for (GamingSessionTracker.GamingSession gs : data.gamingSessions) {
                if (gs != null) gamingArr.put(gs.toJson());
            }
        }
        root.put("gamingSessions", gamingArr);

        JSONArray resArr = new JSONArray();
        if (data.resistanceSamples != null) {
            for (BatteryHealthAnalysis.ResistanceSample rs : data.resistanceSamples) {
                if (rs == null || !Double.isFinite(rs.ohm)) continue;
                JSONObject o = new JSONObject();
                o.put("time", rs.timeMs);
                o.put("ohm", rs.ohm);
                o.put("dMv", rs.deltaMv);
                o.put("dMa", rs.deltaMa);
                if (Double.isFinite(rs.soc)) o.put("soc", rs.soc);
                if (Double.isFinite(rs.tempC)) o.put("temp", rs.tempC);
                resArr.put(o);
            }
        }
        root.put("resistanceSamples", resArr);
        return root.toString(2);
    }

    static BackupData decode(String rawJson) throws Exception {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            throw new IllegalArgumentException("Backup file is empty");
        }
        JSONObject root = new JSONObject(rawJson);
        if (!FORMAT_ID.equals(root.optString("format"))) {
            throw new IllegalArgumentException("Not a BatteryLens backup file");
        }
        int ver = root.optInt("schemaVersion", 0);
        if (ver < 1 || ver > SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported backup version: " + ver);
        }

        BackupData out = new BackupData();
        JSONObject settings = root.optJSONObject("settings");
        if (settings != null) {
            double dc = settings.optDouble("designCapacityMah", 0.0);
            out.designCapacityMah = (Double.isFinite(dc) && dc >= 500 && dc <= 20000) ? (float) dc : 0f;
            out.autoEnabled = settings.optBoolean("autoEnabled", true);
            int ml = settings.optInt("measurementLimit", 0);
            out.measurementLimit = (ml == 0 || (ml >= 50 && ml <= 100)) ? ml : 0;
            int ll = settings.optInt("learnedLimit", 0);
            out.learnedLimit = (ll >= 50 && ll <= 100) ? ll : 0;
            out.alertsEnabled = settings.optBoolean("alertsEnabled", false);
            out.chargeTarget = settings.optInt("chargeTarget", 80);
            out.heatTarget = settings.optInt("heatTarget", 42);
            out.lowTarget = settings.optInt("lowTarget", 0);
            out.hotspotMarker = settings.optBoolean("hotspotMarker", false);
            out.bypassMode = settings.optBoolean("bypassMode", false);
            int tm = settings.optInt("themeMode", 0);
            out.themeMode = (tm >= 0 && tm <= 3) ? tm : 0;
            int rd = settings.optInt("retentionDays", AppSettings.DEFAULT_RETENTION_DAYS);
            out.retentionDays = (rd == 7 || rd == 30 || rd == 90 || rd == 365) ? rd : AppSettings.DEFAULT_RETENTION_DAYS;
            out.quietHoursEnabled = settings.optBoolean("quietHoursEnabled", false);
            out.quietStartMin = settings.optInt("quietStartMin", AppSettings.DEFAULT_QUIET_START_MIN);
            out.quietEndMin = settings.optInt("quietEndMin", AppSettings.DEFAULT_QUIET_END_MIN);
            out.overnightAlertEnabled = settings.optBoolean("overnightAlertEnabled", true);
            out.throttleAlertEnabled = settings.optBoolean("throttleAlertEnabled", true);
            out.bypassNotifyEnabled = settings.optBoolean("bypassNotifyEnabled", false);
            out.gamingHeatTarget = settings.optInt("gamingHeatTarget", 40);
            out.chargeByEnabled = settings.optBoolean("chargeByEnabled", false);
            out.chargeByTarget = settings.optInt("chargeByTarget", 80);
            out.chargeByMin = settings.optInt("chargeByMin", AppSettings.DEFAULT_CHARGE_BY_MIN);
        }

        JSONObject runtime = root.optJSONObject("runtime");
        if (runtime != null) {
            double oc = runtime.optDouble("observedCycles", 0.0);
            out.observedCycles = (Double.isFinite(oc) && oc >= 0.0) ? (float) oc : 0f;
            out.observedSinceMs = Math.max(0L, runtime.optLong("observedSinceMs", 0L));
            double fs = runtime.optDouble("forecastScale", 1.0);
            out.forecastScale = (Double.isFinite(fs) && fs >= 0.65 && fs <= 1.50) ? (float) fs : 1.0f;
            double fm = runtime.optDouble("forecastMaeHours", Double.NaN);
            out.forecastMaeHours = (Double.isFinite(fm) && fm >= 0.0) ? (float) fm : Float.NaN;
            out.forecastCheckCount = Math.max(0, runtime.optInt("forecastCheckCount", 0));
        }

        JSONArray sessionArr = root.optJSONArray("sessions");
        if (sessionArr != null) {
            for (int i = 0; i < sessionArr.length(); i++) {
                CalibrationStore.Session s = CalibrationStore.Session.fromJson(sessionArr.optJSONObject(i));
                if (s != null) out.sessions.add(s);
            }
        }

        JSONArray trendArr = root.optJSONArray("trends");
        if (trendArr != null) {
            for (int i = 0; i < trendArr.length(); i++) {
                TrendPoint p = TrendPoint.fromJson(trendArr.optJSONObject(i));
                if (p != null) out.trends.add(p);
            }
        }

        JSONArray chargerArr = root.optJSONArray("chargerProfiles");
        if (chargerArr != null) {
            for (int i = 0; i < chargerArr.length(); i++) {
                JSONObject o = chargerArr.optJSONObject(i);
                if (o == null) continue;
                String key = o.optString("key", "");
                if (key.isEmpty()) continue;
                out.chargerProfiles.add(new ChargerProfiles.Profile(
                        key, o.optString("name", ""), o.optInt("plug", 0),
                        o.optDouble("maxW", Double.NaN), o.optInt("maxMv", 0),
                        0, Double.NaN, Double.NaN, Double.NaN, o.optLong("lastSeen", 0L)));
            }
        }

        JSONArray gamingArr = root.optJSONArray("gamingSessions");
        if (gamingArr != null) {
            for (int i = 0; i < gamingArr.length(); i++) {
                GamingSessionTracker.GamingSession gs = GamingSessionTracker.GamingSession.fromJson(gamingArr.optJSONObject(i));
                if (gs != null) out.gamingSessions.add(gs);
            }
        }

        JSONArray resArr = root.optJSONArray("resistanceSamples");
        if (resArr != null) {
            for (int i = 0; i < resArr.length(); i++) {
                JSONObject o = resArr.optJSONObject(i);
                if (o == null) continue;
                double ohm = o.optDouble("ohm", Double.NaN);
                if (!Double.isFinite(ohm) || ohm < 0.01 || ohm > 1.50) continue;
                out.resistanceSamples.add(new BatteryHealthAnalysis.ResistanceSample(
                        o.optLong("time", 0L), ohm, o.optDouble("dMv", 0.0), o.optDouble("dMa", 0.0),
                        o.optDouble("soc", Double.NaN), o.optDouble("temp", Double.NaN)));
            }
        }
        return out;
    }
}
