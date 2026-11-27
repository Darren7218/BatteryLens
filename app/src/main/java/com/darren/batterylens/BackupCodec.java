package com.darren.batterylens;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Portable single-file JSON backup/restore codec for sessions, trends, and user preferences. */
final class BackupCodec {
    static final String FORMAT_ID = "batterylens-backup";
    static final int SCHEMA_VERSION = 1;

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
        int themeMode;
        float observedCycles;
        long observedSinceMs;
        float forecastScale = 1.0f;
        float forecastMaeHours = Float.NaN;
        int forecastCheckCount;
        List<CalibrationStore.Session> sessions = new ArrayList<>();
        List<TrendPoint> trends = new ArrayList<>();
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
        settings.put("themeMode", data.themeMode);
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
            int tm = settings.optInt("themeMode", 0);
            out.themeMode = (tm >= 0 && tm <= 2) ? tm : 0;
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
        return out;
    }
}
