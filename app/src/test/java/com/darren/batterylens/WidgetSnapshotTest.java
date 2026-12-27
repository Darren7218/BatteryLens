package com.darren.batterylens;

import android.os.BatteryManager;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WidgetSnapshotTest {

    @Test
    public void resolveSizeUsesFallbackWhenBoundsMissingAndAdaptsOnResize() {
        assertEquals(WidgetSnapshot.WidgetSize.COMPACT_2X1,
                WidgetSnapshot.resolveSize(WidgetSnapshot.WidgetSize.COMPACT_2X1, 0, 0));
        assertEquals(WidgetSnapshot.WidgetSize.WIDE_4X1,
                WidgetSnapshot.resolveSize(WidgetSnapshot.WidgetSize.WIDE_4X1, -1, 60));

        assertEquals(WidgetSnapshot.WidgetSize.COMPACT_2X1,
                WidgetSnapshot.resolveSize(WidgetSnapshot.WidgetSize.DASHBOARD_4X2, 140, 56));
        assertEquals(WidgetSnapshot.WidgetSize.SQUARE_2X2,
                WidgetSnapshot.resolveSize(WidgetSnapshot.WidgetSize.COMPACT_2X1, 150, 120));
        assertEquals(WidgetSnapshot.WidgetSize.WIDE_4X1,
                WidgetSnapshot.resolveSize(WidgetSnapshot.WidgetSize.DASHBOARD_4X2, 290, 56));
        assertEquals(WidgetSnapshot.WidgetSize.DASHBOARD_4X2,
                WidgetSnapshot.resolveSize(WidgetSnapshot.WidgetSize.COMPACT_2X1, 290, 130));
    }

    @Test
    public void buildChargingActiveSessionProducesMintSnapshot() {
        WidgetSnapshot s = WidgetSnapshot.build(
                68.4,
                BatteryManager.BATTERY_STATUS_CHARGING,
                BatteryManager.BATTERY_PLUGGED_AC,
                1850.0,
                7.6,
                34.2,
                true,
                true,
                true,
                42.0,
                4380.0,
                4,
                0.02,
                4565f,
                "Consistent");

        assertEquals("68%", s.levelText);
        assertEquals(68, s.progress);
        assertEquals("CHARGING", s.shortBadge);
        assertEquals("CHARGING · AC", s.fullBadge);
        assertEquals(WidgetSnapshot.Tone.MINT, s.stateTone);
        assertEquals(WidgetSnapshot.Tone.MINT, s.progressTone);
        assertEquals("7.6 W", s.powerText);
        assertEquals("+1850 mA", s.currentText);
        assertEquals("34.2°C", s.tempText);
        assertEquals("96%", s.healthTileText);
        assertEquals("● Live", s.monitorBadgeText);
        assertEquals("Recording · 42% → 68% (+26%)", s.footerText);
        assertEquals("Recording · 42%→68%", s.squareFooter);
        assertEquals("7.6 W · 34.2°C", s.widePrimary);
        assertEquals("Recording · 42%→68%", s.wideSecondary);
        assertTrue(s.compactMeta.contains("34.2°C"));
        assertTrue(s.compactMeta.contains("Health 96%"));
    }

    @Test
    public void buildPausedAtLimitAndCheckedHealthUsesBlueState() {
        WidgetSnapshot s = WidgetSnapshot.build(
                80.0,
                BatteryManager.BATTERY_STATUS_NOT_CHARGING,
                BatteryManager.BATTERY_PLUGGED_USB,
                0.0,
                0.0,
                29.5,
                true,
                true,
                false,
                -1,
                4380.0,
                3,
                0.03,
                4565f,
                "Consistent");

        assertEquals("80%", s.levelText);
        assertEquals("PAUSED", s.shortBadge);
        assertEquals("PAUSED AT LIMIT", s.fullBadge);
        assertEquals(WidgetSnapshot.Tone.BLUE, s.stateTone);
        assertEquals(WidgetSnapshot.Tone.BLUE, s.progressTone);
        assertTrue(s.footerText.startsWith("Health 95.9% · 4,380 mAh · Consistent"));
    }

    @Test
    public void buildLowBatteryAndHotThermalUseWarningTones() {
        WidgetSnapshot warn = WidgetSnapshot.build(
                18.0,
                BatteryManager.BATTERY_STATUS_DISCHARGING,
                0,
                -420.0,
                1.6,
                31.0,
                false,
                false,
                false,
                -1,
                null,
                0,
                Double.NaN,
                0f,
                "Low");

        assertEquals("ON BATTERY", warn.shortBadge);
        assertEquals(WidgetSnapshot.Tone.AMBER, warn.stateTone);
        assertEquals("-420 mA", warn.currentText);
        assertEquals("Learning", warn.healthTileText);
        assertEquals("○ Off", warn.monitorBadgeText);
        assertEquals("Monitor paused · tap to open", warn.footerText);

        WidgetSnapshot critical = WidgetSnapshot.build(
                10.0,
                BatteryManager.BATTERY_STATUS_DISCHARGING,
                0,
                Double.NaN,
                Double.NaN,
                43.5,
                true,
                true,
                false,
                -1,
                4300.0,
                1,
                Double.NaN,
                0f,
                "Low");

        assertEquals("LOW", critical.shortBadge);
        assertEquals(WidgetSnapshot.Tone.CORAL, critical.stateTone);
        assertEquals("4,300 mAh", critical.healthTileText);
        assertEquals("Preliminary: 4,300 mAh (1/3 checks)", critical.footerText);
    }

    @Test
    public void buildUnpluggedWithForecastIncludesShortEtaAcrossWidgets() {
        WidgetSnapshot s = WidgetSnapshot.build(
                72.0,
                BatteryManager.BATTERY_STATUS_DISCHARGING,
                0,
                -350.0,
                1.4,
                29.0,
                true,
                true,
                false,
                -1,
                4380.0,
                4,
                0.02,
                4565f,
                "Consistent",
                6.33);

        assertEquals("~6h 20m left · Health 95.9% · 4,380 mAh", s.footerText);
        assertEquals("~6h 20m left · 96%", s.squareFooter);
        assertEquals("~6h 20m left · Health 96%", s.wideSecondary);
    }

    @Test
    public void buildChargingIncludesChargeEtaAndBitmaskPlug() {
        long thirtyTwoMin = 32 * 60_000L;
        WidgetSnapshot active = WidgetSnapshot.build(
                55.0,
                BatteryManager.BATTERY_STATUS_CHARGING,
                8, // dock bitmask
                1200.0,
                5.0,
                32.0,
                true,
                true,
                true,
                30.0,
                4380.0,
                4,
                0.02,
                4565f,
                "Consistent",
                Double.NaN,
                thirtyTwoMin);
        assertEquals("CHARGING · DOCK", active.fullBadge);
        assertEquals("Recording · 30% → 55% (+25%) · ~32m to full", active.footerText);
        assertEquals("Recording · 30%→55%", active.squareFooter);

        WidgetSnapshot passive = WidgetSnapshot.build(
                55.0,
                BatteryManager.BATTERY_STATUS_CHARGING,
                BatteryManager.BATTERY_PLUGGED_AC,
                1200.0,
                5.0,
                32.0,
                true,
                true,
                false,
                -1,
                4380.0,
                4,
                0.02,
                4565f,
                "Consistent",
                Double.NaN,
                thirtyTwoMin);
        assertEquals("~32m to full · Health 95.9% · 4,380 mAh", passive.footerText);
        assertEquals("~32m to full · 96%", passive.squareFooter);
        assertEquals("~32m to full · Health 96%", passive.wideSecondary);
    }

    @Test
    public void buildFastAndSuperFastBadgesReflectLiveWatts() {
        WidgetSnapshot fast = WidgetSnapshot.build(
                45.0,
                BatteryManager.BATTERY_STATUS_CHARGING,
                BatteryManager.BATTERY_PLUGGED_AC,
                4100.0,
                18.4,
                35.0,
                true,
                true,
                false,
                -1,
                null,
                0,
                Double.NaN,
                0f,
                "Low");
        assertEquals("FAST", fast.shortBadge);
        assertEquals("FAST · AC", fast.fullBadge);

        WidgetSnapshot superFast = WidgetSnapshot.build(
                30.0,
                BatteryManager.BATTERY_STATUS_CHARGING,
                BatteryManager.BATTERY_PLUGGED_AC,
                6000.0,
                26.5,
                36.0,
                true,
                true,
                false,
                -1,
                null,
                0,
                Double.NaN,
                0f,
                "Low");
        assertEquals("SUPER FAST", superFast.shortBadge);
        assertEquals("SUPER FAST · AC", superFast.fullBadge);
    }

    @Test
    public void buildBypassChargingProducesBlueBypassBadge() {
        WidgetSnapshot bypass = WidgetSnapshot.build(
                52.0,
                BatteryManager.BATTERY_STATUS_NOT_CHARGING,
                BatteryManager.BATTERY_PLUGGED_AC,
                0.0,
                0.0,
                34.2,
                true,
                true,
                false,
                -1,
                4380.0,
                4,
                0.02,
                4565f,
                "Consistent",
                Double.NaN,
                -1L,
                true);
        assertEquals("BYPASS", bypass.shortBadge);
        assertEquals("BYPASS · AC", bypass.fullBadge);
        assertEquals(WidgetSnapshot.Tone.BLUE, bypass.stateTone);
        assertEquals("Bypass · direct USB power · Health 95.9%", bypass.footerText);
        assertEquals("Bypass · Health 96%", bypass.squareFooter);

        WidgetSnapshot idleWithBypass24h = WidgetSnapshot.build(
                64.0,
                BatteryManager.BATTERY_STATUS_DISCHARGING,
                0,
                -280.0,
                1.1,
                31.0,
                true,
                true,
                false,
                -1,
                4380.0,
                4,
                0.02,
                4565f,
                "Consistent",
                Double.NaN,
                -1L,
                false,
                75 * 60_000L);
        assertTrue(idleWithBypass24h.footerText.contains("Bypass 1h 15m"));
        assertTrue(idleWithBypass24h.wideSecondary.contains("Byp 1h 15m"));
    }
}
