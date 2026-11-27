package com.darren.batterylens;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ForecastCalibratorTest {

    @Test
    public void evaluateStepLearnsCorrectionWhenRealizedDrainDiffersFromForecast() {
        long t0 = 1_000_000L;
        long twoHours = 2 * 3_600_000L;
        // Forecast predicted 8.0h TTE from 80% SoC, but phone dropped 20% over 2.0h (10%/h -> 8.0h -> wait let's drop 10% over 2.0h -> 5%/h -> 16h realized!).
        ForecastCalibrator.CalibrationStep step = ForecastCalibrator.evaluateStep(
                1.0f, Float.NaN, 0,
                t0, 5, 80f, 8.0f,
                t0 + twoHours, 5, 70f,
                false, true);

        assertTrue(step.consumed);
        assertFalse(step.invalidated);
        assertEquals(1, step.newCount);
        assertTrue("Expected scale > 1.0 when battery lasted longer than predicted", step.newScale > 1.1f);
        assertEquals(8.0f, step.newMae, 0.05f);

        // Phase-in weights smoothly over first 4 checks
        double scaledAtOne = ForecastCalibrator.applyScale(10.0, step.newScale, 1);
        double scaledAtFour = ForecastCalibrator.applyScale(10.0, step.newScale, 4);
        assertTrue(scaledAtOne > 10.0 && scaledAtFour > scaledAtOne);
    }

    @Test
    public void evaluateStepInvalidatesOnChargeOrRebootAndWaitsOnBriefIntervals() {
        long t0 = 1_000_000L;
        // Brief 10-minute interval waits without consuming or invalidating
        ForecastCalibrator.CalibrationStep brief = ForecastCalibrator.evaluateStep(
                1.05f, 0.8f, 3,
                t0, 5, 80f, 10.0f,
                t0 + 10 * 60_000L, 5, 79f,
                false, true);
        assertFalse(brief.consumed);
        assertFalse(brief.invalidated);
        assertEquals(3, brief.newCount);

        // Charging invalidates pending checkpoint without corrupting learned scale/count
        ForecastCalibrator.CalibrationStep plugged = ForecastCalibrator.evaluateStep(
                1.05f, 0.8f, 3,
                t0, 5, 80f, 10.0f,
                t0 + 3_600_000L, 5, 75f,
                true, true);
        assertFalse(plugged.consumed);
        assertTrue(plugged.invalidated);
        assertEquals(1.05f, plugged.newScale, 1e-5f);
        assertEquals(3, plugged.newCount);

        // Reboot invalidates pending checkpoint
        ForecastCalibrator.CalibrationStep rebooted = ForecastCalibrator.evaluateStep(
                1.05f, 0.8f, 3,
                t0, 5, 80f, 10.0f,
                t0 + 3_600_000L, 6, 70f,
                false, true);
        assertFalse(rebooted.consumed);
        assertTrue(rebooted.invalidated);
    }

    @Test
    public void backgroundRefreshPolicyRespectsPlugStateGapAndSocDrop() {
        long t0 = 600_000L;
        assertFalse(ForecastCalibrator.shouldRefreshBackground(true, t0 + 3_600_000L, t0, 80.0, 80.0));
        assertTrue(ForecastCalibrator.shouldRefreshBackground(false, t0, Long.MIN_VALUE, 80.0, Double.NaN));
        assertFalse(ForecastCalibrator.shouldRefreshBackground(false, t0 + 5 * 60_000L, t0, 78.0, 80.0));
        assertTrue(ForecastCalibrator.shouldRefreshBackground(false, t0 + 4 * 60_000L, t0, 74.0, 80.0));
        assertTrue(ForecastCalibrator.shouldRefreshBackground(false, t0 + 16 * 60_000L, t0, 79.0, 80.0));
    }
}
