package com.darren.batterylens;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChargeHabitTipsTest {

    @Test
    public void recommendsLimitWhenChargingRepeatedlyToFullWhileWarm() {
        List<CalibrationStore.Session> sessions = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            CalibrationStore.Session s = new CalibrationStore.Session();
            s.endSoc = 100.0;
            s.maxTemp = 38.5;
            sessions.add(s);
        }
        String tip = ChargeHabitTips.tipFor(sessions, null, null, 0);
        assertNotNull(tip);
        assertTrue(tip.contains("80–85%"));

        // Suppressed once user already sets an 85% limit
        assertNull(ChargeHabitTips.tipFor(sessions, null, null, 85));

        // Still surfaced if explicit limit is 95-100%
        assertNotNull(ChargeHabitTips.tipFor(sessions, null, null, 100));
    }

    @Test
    public void surfacesHotExposureTipFromInsights() {
        long t0 = 1_700_000_000_000L;
        List<TrendPoint> pts = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            pts.add(new TrendPoint(t0 + i * 5 * 60_000L, 10_000L + i * 5 * 60_000L, 1,
                    80.0 - i, -600.0, 41.0, false, true, true, false));
        }
        InsightAnalysis insights = new InsightAnalysis(pts, t0 + 30 * 60_000L);
        String tip = ChargeHabitTips.tipFor(null, insights, null, 85);
        assertNotNull(tip);
        assertTrue(tip.contains("40°C"));
    }
}
