package com.darren.batterylens;

import android.os.BatteryManager;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ChargerProfilesTest {

    @Test
    public void buildsStableProfileKeysAndDisplayNames() {
        assertEquals("AC:25W:9V", ChargerProfiles.profileKey(BatteryManager.BATTERY_PLUGGED_AC, 25.0, 9_000_000));
        assertEquals("USB:auto", ChargerProfiles.profileKey(BatteryManager.BATTERY_PLUGGED_USB, Double.NaN, 0));

        ChargerProfiles.Profile p = new ChargerProfiles.Profile(
                "AC:25W:9V", "", BatteryManager.BATTERY_PLUGGED_AC, 25.0, 9_000, 3, 21.0, 23.5, 37.0, 1000L);
        assertEquals("AC · 25W (9V)", ChargerProfiles.displayName(p, "AC"));

        p.customName = "Samsung 25W";
        assertEquals("Samsung 25W", ChargerProfiles.displayName(p, "AC"));
    }

    @Test
    public void flagsUnderperformingChargersAndRanksByRealWatts() {
        CalibrationStore.Session fast = new CalibrationStore.Session();
        fast.plugType = BatteryManager.BATTERY_PLUGGED_AC;
        fast.negotiatedMaxW = 25.0;
        fast.maxChargingVoltageMv = 9_000;
        fast.peakPowerW = 22.0;
        fast.chargerKey = "AC:25W:9V";
        fast.endTime = 2000L;

        CalibrationStore.Session slowCable = new CalibrationStore.Session();
        slowCable.plugType = BatteryManager.BATTERY_PLUGGED_AC;
        slowCable.negotiatedMaxW = 45.0;
        slowCable.maxChargingVoltageMv = 11_000;
        slowCable.peakPowerW = 8.0; // far below 55% of 45W
        slowCable.chargerKey = "AC:45W:12V";
        slowCable.endTime = 3000L;

        List<ChargerProfiles.Profile> ranked = ChargerProfiles.buildRanked(
                Arrays.asList(slowCable, fast),
                Collections.singletonMap("AC:45W:12V", "Car USB-C"),
                null);
        assertEquals(2, ranked.size());
        assertEquals("AC:25W:9V", ranked.get(0).key);
        assertFalse(ranked.get(0).isUnderperforming());
        assertEquals("Car USB-C", ranked.get(1).customName);
        assertTrue(ranked.get(1).isUnderperforming());
    }
}
