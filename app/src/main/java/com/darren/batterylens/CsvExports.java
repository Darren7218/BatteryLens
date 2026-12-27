package com.darren.batterylens;

import java.util.List;
import java.util.Map;

/** Portable, locale-independent CSV output. Missing readings remain empty cells. */
final class CsvExports {
    private CsvExports() { }

    static String trends(List<TrendPoint> points) {
        StringBuilder csv = new StringBuilder("time_utc_ms,elapsed_ms,boot,level_percent,current_ma,temperature_c,plugged,interactive,hotspot_marked,power_w\n");
        for (TrendPoint p : points) csv.append(p.time).append(',').append(p.elapsed).append(',').append(p.boot).append(',')
                .append(MeasurementRules.validSoc(p.soc) ? p.soc : "").append(',')
                .append(Double.isFinite(p.currentMa) ? p.currentMa : "").append(',')
                .append(Double.isFinite(p.temperatureC) ? p.temperatureC : "").append(',').append(p.plugged).append(',')
                .append(p.screenKnown ? p.interactive : "").append(',').append(p.hotspotMarked).append(',')
                .append(Double.isFinite(p.powerW) ? p.powerW : "").append('\n');
        return csv.toString();
    }

    static String sessions(List<CalibrationStore.Session> sessions) {
        StringBuilder csv = new StringBuilder("start_time_utc_ms,end_time_utc_ms,start_percent,end_percent,capacity_mah,eligible,observations,min_temp_c,max_temp_c,source,reason,endpoint_capacity_mah,fit_spread,fit_pairs,load_reversals,paused_ms,charge_duration_ms,plug_type,hotspot_marked,start_voltage_mv,end_voltage_mv,peak_power_w\n");
        for (CalibrationStore.Session s : sessions) {
            csv.append(s.startTime).append(',').append(s.endTime).append(',').append(s.startSoc).append(',').append(s.endSoc).append(',')
                    .append(Double.isFinite(s.fccMah) ? s.fccMah : "").append(',').append(s.used).append(',').append(s.samples).append(',')
                    .append(Double.isFinite(s.minTemp) ? s.minTemp : "").append(',').append(Double.isFinite(s.maxTemp) ? s.maxTemp : "").append(',')
                    .append(cell(s.source)).append(',').append(cell(s.reason)).append(',')
                    .append(Double.isFinite(s.endpointFccMah) ? s.endpointFccMah : "").append(',')
                    .append(Double.isFinite(s.fitSpread) ? s.fitSpread : "").append(',')
                    .append(s.fitPairs).append(',').append(s.reversals).append(',').append(s.pausedMs).append(',')
                    .append(s.durationMs()).append(',').append(s.plugType).append(',').append(s.hotspotMarked).append(',')
                    .append(s.startVoltageMv > 0 ? s.startVoltageMv : "").append(',')
                    .append(s.endVoltageMv > 0 ? s.endVoltageMv : "").append(',')
                    .append(Double.isFinite(s.peakPowerW) ? s.peakPowerW : "").append('\n');
        }
        return csv.toString();
    }

    static String sessionsFull(
            List<CalibrationStore.Session> sessions,
            Map<String, ChargerProfiles.Profile> profiles,
            List<GamingSessionTracker.GamingSession> gamingSessions) {
        StringBuilder csv = new StringBuilder(
                "record_type,start_time_utc_ms,end_time_utc_ms,start_percent,end_percent,duration_ms,"
                        + "capacity_mah,eligible,avg_power_w,peak_power_w,negotiated_max_w,fast_ms,bypass_ms,"
                        + "split_low_start_pct,split_low_ms,split_50_80_ms,avg_temp_c,max_temp_c,charger_key,charger_name,source,reason\n");
        if (sessions != null) {
            for (CalibrationStore.Session s : sessions) {
                if (s == null) continue;
                ChargerProfiles.Profile cp = profiles != null ? profiles.get(s.chargerKey) : null;
                String chargerName = cp != null ? ChargerProfiles.displayName(cp, ChargerProfiles.plugToken(s.plugType))
                        : ChargerProfiles.plugToken(s.plugType);
                csv.append("charge").append(',').append(s.startTime).append(',').append(s.endTime).append(',')
                        .append(s.startSoc).append(',').append(s.endSoc).append(',').append(s.durationMs()).append(',')
                        .append(Double.isFinite(s.fccMah) ? s.fccMah : "").append(',').append(s.used).append(',')
                        .append(Double.isFinite(s.avgPowerW) ? s.avgPowerW : "").append(',')
                        .append(Double.isFinite(s.peakPowerW) ? s.peakPowerW : "").append(',')
                        .append(Double.isFinite(s.negotiatedMaxW) ? s.negotiatedMaxW : "").append(',')
                        .append(s.fastChargeMs).append(',').append(s.bypassChargeMs).append(',')
                        .append(s.splitLowStartSoc >= 0 ? s.splitLowStartSoc : "").append(',')
                        .append(s.splitLowMs > 0 ? s.splitLowMs : "").append(',')
                        .append(s.split50To80Ms > 0 ? s.split50To80Ms : "").append(',')
                        .append(Double.isFinite(s.avgTempC) ? s.avgTempC : "").append(',')
                        .append(Double.isFinite(s.maxTemp) ? s.maxTemp : "").append(',')
                        .append(cell(s.chargerKey)).append(',').append(cell(chargerName)).append(',')
                        .append(cell(s.source)).append(',').append(cell(s.reason)).append('\n');
            }
        }
        if (gamingSessions != null) {
            for (GamingSessionTracker.GamingSession g : gamingSessions) {
                if (g == null) continue;
                csv.append("gaming").append(',').append(g.startTime).append(',').append(g.endTime).append(',')
                        .append(Double.isFinite(g.startSoc) ? g.startSoc : "").append(',')
                        .append(Double.isFinite(g.endSoc) ? g.endSoc : "").append(',')
                        .append(g.durationMs).append(',').append(',').append(',')
                        .append(',').append(',').append(',').append(',').append(g.bypassMs).append(',')
                        .append(',').append(',').append(',')
                        .append(Double.isFinite(g.avgTempC) ? g.avgTempC : "").append(',')
                        .append(Double.isFinite(g.peakTempC) ? g.peakTempC : "").append(',')
                        .append(',').append(',').append("screen_on_plugged").append(',')
                        .append(cell(String.format(java.util.Locale.US, "bypass %.0f%%", g.bypassPct()))).append('\n');
            }
        }
        return csv.toString();
    }

    private static String cell(String value) {
        return "\"" + (value == null ? "" : value.replace("\"", "\"\"")) + "\"";
    }
}
