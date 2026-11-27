package com.darren.batterylens;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ChartScrubTest {

    @Test
    public void findNearestValidIndexSkipsMissingPointsAndClampsEdges() {
        long[] times = {1_000L, 2_000L, 3_000L, 4_000L, 5_000L};
        boolean[] valid = {true, false, false, true, true};

        assertEquals(0, LiveChartView.findNearestValidIndex(times, valid, 1_000L, 5_000L, 100f, 500f, 0f));
        // Midpoint x=300 corresponds to t=3000 (invalid); closer valid point at t=4000 is index 3 when touchX=360.
        assertEquals(3, LiveChartView.findNearestValidIndex(times, valid, 1_000L, 5_000L, 100f, 500f, 360f));
        assertEquals(4, LiveChartView.findNearestValidIndex(times, valid, 1_000L, 5_000L, 100f, 500f, 999f));
        assertEquals(-1, LiveChartView.findNearestValidIndex(times, new boolean[5], 1_000L, 5_000L, 100f, 500f, 200f));
    }

    @Test
    public void healthChartPointIndexClampsAndSelectsNearest() {
        assertEquals(-1, HealthChartView.findNearestPointIndex(0, 40f, 300f, 150f));
        assertEquals(0, HealthChartView.findNearestPointIndex(1, 40f, 300f, 200f));
        assertEquals(0, HealthChartView.findNearestPointIndex(4, 100f, 300f, 0f));
        assertEquals(2, HealthChartView.findNearestPointIndex(4, 100f, 300f, 295f));
        assertEquals(3, HealthChartView.findNearestPointIndex(4, 100f, 300f, 500f));
    }
}
