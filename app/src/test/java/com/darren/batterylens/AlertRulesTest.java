package com.darren.batterylens;

import org.junit.Test;
import static org.junit.Assert.*;

public class AlertRulesTest {
    @Test public void targetFiresOnceUntilUnplugged() {
        AlertRules r = new AlertRules();
        assertEquals(1, r.evaluate(80, 30, true, 80, 42, 20));
        assertEquals(0, r.evaluate(81, 30, true, 80, 42, 20));
        assertEquals(0, r.evaluate(79, 30, true, 80, 42, 20));
        r.evaluate(79, 30, false, 80, 42, 20);
        assertEquals(1, r.evaluate(80, 30, true, 80, 42, 20));
    }
    @Test public void heatUsesHysteresis() {
        AlertRules r = new AlertRules();
        assertEquals(2, r.evaluate(50, 42, false, 80, 42, 20));
        assertEquals(0, r.evaluate(50, 40, false, 80, 42, 20));
        assertEquals(0, r.evaluate(50, 42, false, 80, 42, 20));
        r.evaluate(50, 38, false, 80, 42, 20);
        assertEquals(2, r.evaluate(50, 42, false, 80, 42, 20));
    }
    @Test public void lowBatteryIsOptionalAndNeverFiresOnCharger() {
        AlertRules r = new AlertRules();
        assertEquals(0, r.evaluate(10, 30, false, 80, 42, 0));
        assertEquals(0, r.evaluate(10, 30, true, 80, 42, 20));
        assertEquals(4, r.evaluate(10, 30, false, 80, 42, 20));
        assertEquals(0, r.evaluate(11, 30, false, 80, 42, 20));
    }
    @Test public void unknownValuesDoNotTriggerAlerts() {
        assertEquals(0, new AlertRules().evaluate(-1, Double.NaN, false, 80, 42, 20));
        assertEquals(0, new AlertRules().evaluate(101, Double.NaN, true, 80, 42, 20));
    }
    @Test public void restoredStateDoesNotRepeatAlert() {
        AlertRules r = new AlertRules(); r.targetSent = r.heatSent = r.lowSent = true;
        assertEquals(0, r.evaluate(90, 45, true, 80, 42, 20));
    }
    @Test public void thresholdsCanTriggerTogether() {
        assertEquals(6, new AlertRules().evaluate(15, 43, false, 80, 42, 20));
    }
    @Test public void quietHoursHandlesOvernightWrap() {
        assertTrue(AlertRules.isQuietHour(23 * 60, true, 22 * 60, 7 * 60));
        assertTrue(AlertRules.isQuietHour(2 * 60, true, 22 * 60, 7 * 60));
        assertFalse(AlertRules.isQuietHour(12 * 60, true, 22 * 60, 7 * 60));
        assertFalse(AlertRules.isQuietHour(23 * 60, false, 22 * 60, 7 * 60));
    }
    @Test public void overnightAndThrottleAlertsFireOncePerCycle() {
        assertTrue(AlertRules.isOvernightCharging(2, true, 85.0, 2L * 3_600_000L + 1000L));
        assertFalse(AlertRules.isOvernightCharging(14, true, 85.0, 3L * 3_600_000L));
        AlertRules r = new AlertRules();
        // First throttled sample starts streak; second fires EVENT_THROTTLE
        assertEquals(0, r.evaluateExtended(40, 30, true, true, false, 3.0, 25.0, 60_000L,
                14, 14 * 60, 100, false, true, 0, false, 80, 450));
        int second = r.evaluateExtended(40, 30, true, true, false, 3.0, 25.0, 120_000L,
                14, 14 * 60 + 1, 100, false, true, 0, false, 80, 450);
        assertTrue((second & AlertRules.EVENT_THROTTLE) != 0);
        // Does not repeat until unplugged
        int third = r.evaluateExtended(40, 30, true, true, false, 3.0, 25.0, 180_000L,
                14, 14 * 60 + 2, 100, false, true, 0, false, 80, 450);
        assertEquals(0, third & AlertRules.EVENT_THROTTLE);
    }
    @Test public void gamingHeatAndChargeByTriggerExpectedBits() {
        AlertRules r = new AlertRules();
        int ev = r.evaluateExtended(50, 41.0, true, true, true, 0.0, 25.0, 60_000L,
                15, 15 * 60, 120, false, true, 40, false, 80, 450);
        assertTrue((ev & AlertRules.EVENT_GAMING_HEAT) != 0);

        int lead = AlertRules.estimateMinutesToCharge(50, 80); // ~45 min
        int triggerMin = 450 - lead;
        int cb = r.evaluateExtended(50, 30.0, false, true, false, -2.0, Double.NaN, 0L,
                triggerMin / 60, triggerMin, 121, false, false, 0, true, 80, 450);
        assertTrue((cb & AlertRules.EVENT_CHARGE_BY) != 0);
    }
}
