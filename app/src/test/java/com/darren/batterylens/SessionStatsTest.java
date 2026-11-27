package com.darren.batterylens;

import android.os.BatteryManager;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SessionStatsTest {

    private CalibrationStore.Session makeSession(int plug, double deltaSoc, long durationMs, double peakW, double maxTemp) {
        CalibrationStore.Session s = new CalibrationStore.Session();
        s.plugType = plug;
        s.startSoc = 20.0;
        s.endSoc = 20.0 + deltaSoc;
        s.chargeDurationMs = durationMs;
        s.peakPowerW = peakW;
        s.maxTemp = maxTemp;
        return s;
    }

    @Test
    public void groupsAndSortsSessionsByPowerSource() {
        List<CalibrationStore.Session> list = new ArrayList<>();
        list.add(makeSession(0, 40.0, 3_600_000L, 10.0, 32.0)); // Unknown plug ignored
        list.add(makeSession(BatteryManager.BATTERY_PLUGGED_USB, 30.0, 3_600_000L, 4.5, 31.0));
        list.add(makeSession(BatteryManager.BATTERY_PLUGGED_AC, 50.0, 3_600_000L, 22.0, 37.5));
        list.add(makeSession(BatteryManager.BATTERY_PLUGGED_AC, 40.0, 1_800_000L, 26.0, 39.0));

        List<SessionStats.SourceSummary> rows = SessionStats.byPowerSource(list);
        assertEquals(2, rows.size());

        SessionStats.SourceSummary ac = rows.get(0);
        assertEquals(BatteryManager.BATTERY_PLUGGED_AC, ac.plugType);
        assertEquals(2, ac.count);
        assertEquals(24.0, ac.avgPeakPowerW, 0.01);
        assertEquals(39.0, ac.maxTempC, 0.01);
        assertEquals(65.0, ac.avgRatePctPerHour, 0.01); // (50%/h + 80%/h) / 2

        SessionStats.SourceSummary usb = rows.get(1);
        assertEquals(BatteryManager.BATTERY_PLUGGED_USB, usb.plugType);
        assertEquals(1, usb.count);
        assertEquals(4.5, usb.avgPeakPowerW, 0.01);
        assertTrue(Double.isFinite(usb.avgRatePctPerHour));
    }
}
