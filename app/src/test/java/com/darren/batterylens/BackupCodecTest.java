package com.darren.batterylens;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class BackupCodecTest {

    @Test
    public void roundTripPreservesSettingsRuntimeSessionsAndTrends() throws Exception {
        BackupCodec.BackupData src = new BackupCodec.BackupData();
        src.designCapacityMah = 4565f;
        src.autoEnabled = true;
        src.measurementLimit = 85;
        src.learnedLimit = 85;
        src.alertsEnabled = true;
        src.chargeTarget = 85;
        src.heatTarget = 40;
        src.lowTarget = 15;
        src.hotspotMarker = true;
        src.bypassMode = true;
        src.themeMode = UiKit.THEME_MATERIAL_YOU;
        src.retentionDays = 90;
        src.quietHoursEnabled = true;
        src.quietStartMin = 23 * 60;
        src.quietEndMin = 7 * 60;
        src.overnightAlertEnabled = false;
        src.throttleAlertEnabled = true;
        src.bypassNotifyEnabled = true;
        src.gamingHeatTarget = 38;
        src.chargeByEnabled = true;
        src.chargeByTarget = 85;
        src.chargeByMin = 420;
        src.observedCycles = 12.34f;
        src.observedSinceMs = 1_700_000_000_000L;
        src.forecastScale = 1.12f;
        src.forecastMaeHours = 0.85f;
        src.forecastCheckCount = 6;

        CalibrationStore.Session s = new CalibrationStore.Session();
        s.startTime = 1_700_000_000_000L;
        s.endTime = 1_700_003_600_000L;
        s.startSoc = 25;
        s.endSoc = 85;
        s.startUah = 1_100_000L;
        s.endUah = 3_740_000L;
        s.fccMah = 4400.0;
        s.peakPowerW = 24.5;
        s.source = "auto";
        s.quality = "Good";
        s.used = true;
        s.samples = 24;
        src.sessions.add(s);

        src.trends.add(new TrendPoint(1_700_004_000_000L, 500_000L, 3, 84.0, -320.0, 31.5, false, true, true, false, -1.2, 4120, false));
        src.chargerProfiles.add(new ChargerProfiles.Profile("AC:25W:9V", "Samsung 25W", 1, 25.0, 9000, 1, 22.0, 24.5, 37.0, 1_700_003_600_000L));
        GamingSessionTracker.GamingSession gs = new GamingSessionTracker.GamingSession();
        gs.startTime = 1_700_001_000_000L;
        gs.endTime = 1_700_002_200_000L;
        gs.durationMs = 1_200_000L;
        gs.bypassMs = 900_000L;
        gs.peakTempC = 35.8;
        src.gamingSessions.add(gs);
        src.resistanceSamples.add(new BatteryHealthAnalysis.ResistanceSample(1_700_004_000_000L, 0.11, 110.0, 1000.0, 84.0, 31.5));

        String encoded = BackupCodec.encode(src);
        BackupCodec.BackupData decoded = BackupCodec.decode(encoded);

        assertEquals(4565f, decoded.designCapacityMah, 0.01f);
        assertTrue(decoded.autoEnabled);
        assertEquals(85, decoded.measurementLimit);
        assertEquals(85, decoded.learnedLimit);
        assertTrue(decoded.alertsEnabled);
        assertEquals(85, decoded.chargeTarget);
        assertEquals(40, decoded.heatTarget);
        assertEquals(15, decoded.lowTarget);
        assertTrue(decoded.hotspotMarker);
        assertTrue(decoded.bypassMode);
        assertEquals(UiKit.THEME_MATERIAL_YOU, decoded.themeMode);
        assertEquals(90, decoded.retentionDays);
        assertTrue(decoded.quietHoursEnabled);
        assertEquals(23 * 60, decoded.quietStartMin);
        assertEquals(7 * 60, decoded.quietEndMin);
        assertTrue(decoded.bypassNotifyEnabled);
        assertEquals(38, decoded.gamingHeatTarget);
        assertTrue(decoded.chargeByEnabled);
        assertEquals(85, decoded.chargeByTarget);
        assertEquals(420, decoded.chargeByMin);
        assertEquals(12.34f, decoded.observedCycles, 0.01f);
        assertEquals(1_700_000_000_000L, decoded.observedSinceMs);
        assertEquals(1.12f, decoded.forecastScale, 0.001f);
        assertEquals(0.85f, decoded.forecastMaeHours, 0.001f);
        assertEquals(6, decoded.forecastCheckCount);
        assertEquals(1, decoded.sessions.size());
        assertEquals(4400.0, decoded.sessions.get(0).fccMah, 0.01);
        assertEquals(24.5, decoded.sessions.get(0).peakPowerW, 0.01);
        assertTrue(decoded.sessions.get(0).used);
        assertEquals(1, decoded.trends.size());
        assertEquals(84.0, decoded.trends.get(0).soc, 0.01);
        assertEquals(31.5, decoded.trends.get(0).temperatureC, 0.01);
        assertEquals(4120, decoded.trends.get(0).voltageMv);
        assertEquals(1, decoded.chargerProfiles.size());
        assertEquals("Samsung 25W", decoded.chargerProfiles.get(0).customName);
        assertEquals(1, decoded.gamingSessions.size());
        assertEquals(900_000L, decoded.gamingSessions.get(0).bypassMs);
        assertEquals(1, decoded.resistanceSamples.size());
        assertEquals(0.11, decoded.resistanceSamples.get(0).ohm, 0.001);
    }

    @Test
    public void decodeAcceptsV1BackupSchema() throws Exception {
        String v1 = "{\"format\":\"batterylens-backup\",\"schemaVersion\":1,\"settings\":{\"designCapacityMah\":5000,\"themeMode\":1}}";
        BackupCodec.BackupData decoded = BackupCodec.decode(v1);
        assertEquals(5000f, decoded.designCapacityMah, 0.01f);
        assertEquals(UiKit.THEME_LIGHT, decoded.themeMode);
        assertEquals(AppSettings.DEFAULT_RETENTION_DAYS, decoded.retentionDays);
    }

    @Test
    public void decodeRejectsForeignOrCorruptJson() {
        for (String bad : new String[]{"", "not json", "{\"format\":\"other\",\"schemaVersion\":1}", "{\"format\":\"batterylens-backup\",\"schemaVersion\":99}"}) {
            try {
                BackupCodec.decode(bad);
                fail("Expected exception for: " + bad);
            } catch (Exception ignored) { }
        }
    }
}
