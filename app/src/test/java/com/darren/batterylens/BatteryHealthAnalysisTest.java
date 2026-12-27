package com.darren.batterylens;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class BatteryHealthAnalysisTest {

    @Test
    public void estimatesInternalResistanceAndRejectsInvalidPolarity() {
        BatteryHealthAnalysis.ResistanceSample valid = BatteryHealthAnalysis.estimateResistance(
                1000L, 3900, 4050, -300.0, 1200.0, 30_000L, true, 55.0, 31.0);
        assertNotNull(valid);
        assertEquals(0.10, valid.ohm, 0.001);

        // Wrong polarity (voltage dropped while current rose)
        assertNull(BatteryHealthAnalysis.estimateResistance(
                1000L, 4050, 3900, -300.0, 1200.0, 30_000L, true, 55.0, 31.0));
        // Too small current jump
        assertNull(BatteryHealthAnalysis.estimateResistance(
                1000L, 3900, 3920, 100.0, 200.0, 30_000L, true, 55.0, 31.0));

        BatteryHealthAnalysis.ResistanceSample s2 = new BatteryHealthAnalysis.ResistanceSample(2000L, 0.14, 140, 1000, 60, 32);
        assertEquals(0.12, BatteryHealthAnalysis.medianOhm(Arrays.asList(valid, s2)), 0.001);
    }

    @Test
    public void projectsMonthsTo80PercentWhenDeclining() {
        long day = 86_400_000L;
        long base = 1_700_000_000_000L;
        float design = 5000f;
        double[] fccs = {4800, 4700, 4600, 4500}; // ~ -100 mAh / 30d = -2% / mo
        List<CalibrationStore.Session> sessions = new ArrayList<>();
        for (int i = 0; i < fccs.length; i++) {
            CalibrationStore.Session s = new CalibrationStore.Session();
            s.used = true;
            s.endTime = base + i * 30L * day;
            s.fccMah = fccs[i];
            sessions.add(s);
        }
        BatteryHealthAnalysis.HealthProjection proj = BatteryHealthAnalysis.projectHealth(sessions, design);
        assertNotNull(proj);
        assertTrue(proj.slopePctPerYear < -5.0);
        assertTrue(Double.isFinite(proj.monthsTo80));
        assertTrue(proj.monthsTo80 > 1.0 && proj.monthsTo80 < 12.0);
    }

    @Test
    public void dailyStressScoreClampsTo0To100() {
        assertEquals(0, BatteryHealthAnalysis.stressScoreFromDurations(0, 0, 0, 0, 0));
        assertEquals(100, BatteryHealthAnalysis.stressScoreFromDurations(
                10 * 3_600_000L, 10 * 3_600_000L, 10 * 3_600_000L, 10 * 3_600_000L, 10 * 3_600_000L));
        assertEquals("Low", BatteryHealthAnalysis.stressLabel(10));
        assertEquals("Moderate", BatteryHealthAnalysis.stressLabel(30));
        assertEquals("High", BatteryHealthAnalysis.stressLabel(55));
        assertEquals("Severe", BatteryHealthAnalysis.stressLabel(85));
    }
}
