package com.darren.batterylens;

import android.os.BatteryManager;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ChargeSpeedTest {

    @Test
    public void classifiesPowerTiersAndNonChargingStates() {
        assertEquals(ChargeSpeed.Tier.NONE,
                ChargeSpeed.classify(false, BatteryManager.BATTERY_STATUS_DISCHARGING, -400.0, 1.5));
        assertEquals(ChargeSpeed.Tier.NONE,
                ChargeSpeed.classify(true, BatteryManager.BATTERY_STATUS_FULL, 0.0, 0.0));
        assertEquals(ChargeSpeed.Tier.NONE,
                ChargeSpeed.classify(true, BatteryManager.BATTERY_STATUS_NOT_CHARGING, 0.0, 0.0));
        assertEquals(ChargeSpeed.Tier.NOT_GAINING,
                ChargeSpeed.classify(true, BatteryManager.BATTERY_STATUS_CHARGING, -250.0, 1.1));

        assertEquals(ChargeSpeed.Tier.SLOW,
                ChargeSpeed.classify(true, BatteryManager.BATTERY_STATUS_CHARGING, 700.0, 3.2));
        assertEquals(ChargeSpeed.Tier.STANDARD,
                ChargeSpeed.classify(true, BatteryManager.BATTERY_STATUS_CHARGING, 2000.0, 9.0));
        assertEquals(ChargeSpeed.Tier.FAST,
                ChargeSpeed.classify(true, BatteryManager.BATTERY_STATUS_CHARGING, 4000.0, 18.0));
        assertEquals(ChargeSpeed.Tier.SUPER_FAST,
                ChargeSpeed.classify(true, BatteryManager.BATTERY_STATUS_CHARGING, 5500.0, 26.5));

        assertFalse(ChargeSpeed.isFast(ChargeSpeed.Tier.STANDARD));
        assertTrue(ChargeSpeed.isFast(ChargeSpeed.Tier.FAST));
        assertTrue(ChargeSpeed.isFast(ChargeSpeed.Tier.SUPER_FAST));
    }

    @Test
    public void computesNegotiatedChargerWattsFromMicroUnits() {
        // 9V * 2.77A (~25W USB-PD PPS)
        double w25 = ChargeSpeed.negotiatedWatts(2_770_000, 9_000_000);
        assertEquals(24.93, w25, 0.01);

        // Missing or out-of-range firmware values stay NaN
        assertTrue(Double.isNaN(ChargeSpeed.negotiatedWatts(-1, 9_000_000)));
        assertTrue(Double.isNaN(ChargeSpeed.negotiatedWatts(2_000_000, -1)));
        assertTrue(Double.isNaN(ChargeSpeed.negotiatedWatts(10_000, 5_000_000)));
    }

    @Test
    public void signedWattsAndThrottleCheckHandleDischargeHeatAndTaper() {
        assertEquals(18.0, ChargeSpeed.signedWatts(4_000_000, 4_500), 0.01);
        assertEquals(-2.0, ChargeSpeed.signedWatts(-500_000, 4_000), 0.01);
        assertTrue(Double.isNaN(ChargeSpeed.signedWatts(Integer.MIN_VALUE, 4_000)));

        assertTrue(ChargeSpeed.isThrottledBelowNegotiated(45.0, 31.0, 3.2, 25.0));
        assertFalse(ChargeSpeed.isThrottledBelowNegotiated(82.0, 31.0, 3.2, 25.0)); // high SoC taper
        assertFalse(ChargeSpeed.isThrottledBelowNegotiated(45.0, 40.0, 3.2, 25.0)); // thermal limit
        assertFalse(ChargeSpeed.isThrottledBelowNegotiated(45.0, 31.0, 18.0, 25.0)); // normal fast charge
    }

    @Test
    public void detectsBypassChargingWithoutConfusingProtectionLimits() {
        // Auto-detects plugged bypass while gaming at mid-level SoC (e.g. 52% at ~0 mA or NOT_CHARGING)
        assertTrue(ChargeSpeed.isBypassCharging(true, BatteryManager.BATTERY_STATUS_NOT_CHARGING, 52.0, -15.0, 80, false));
        assertTrue(ChargeSpeed.isBypassCharging(true, BatteryManager.BATTERY_STATUS_CHARGING, 52.0, 12.0, 80, false));

        // 80% / 85% protection stops stay normal "paused at limit" unless manual gaming bypass mode is enabled
        assertFalse(ChargeSpeed.isBypassCharging(true, BatteryManager.BATTERY_STATUS_NOT_CHARGING, 80.0, 0.0, 80, false));
        assertFalse(ChargeSpeed.isBypassCharging(true, BatteryManager.BATTERY_STATUS_NOT_CHARGING, 85.0, 0.0, 0, false));
        assertTrue(ChargeSpeed.isBypassCharging(true, BatteryManager.BATTERY_STATUS_NOT_CHARGING, 80.0, 0.0, 80, true));

        // Active fast charging or unplugged states are never classified as bypass
        assertFalse(ChargeSpeed.isBypassCharging(true, BatteryManager.BATTERY_STATUS_CHARGING, 52.0, 3200.0, 80, true));
        assertFalse(ChargeSpeed.isBypassCharging(false, BatteryManager.BATTERY_STATUS_DISCHARGING, 52.0, -500.0, 80, true));
    }
}
