package com.darren.batterylens;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class GamingSessionTrackerTest {
    private static final long BASE = 1_700_000_000_000L;

    @Test
    public void extractsBypassAndNormalGamingSessionsAndComparesHeat() {
        List<TrendPoint> pts = new ArrayList<>();
        // 15-min bypass gaming session around 35.0°C
        for (int m = 0; m <= 15; m += 5) {
            pts.add(new TrendPoint(BASE + m * 60_000L, 10_000L + m * 60_000L, 1,
                    55.0, 10.0, 35.0, true, true, true, false, 0.04, 4000, true));
        }
        // Gap breaks session
        pts.add(new TrendPoint(BASE + 40 * 60_000L, 10_000L + 40 * 60_000L, 1,
                55.0, -300.0, 32.0, false, false, true, false, -1.2, 3900, false));
        // 15-min normal plugged-in gaming session peaking at 41.0°C
        for (int m = 50; m <= 65; m += 5) {
            double t = m == 65 ? 41.0 : 39.0;
            pts.add(new TrendPoint(BASE + m * 60_000L, 10_000L + m * 60_000L, 1,
                    55.0 + (m - 50) * 0.4, 2000.0, t, true, true, true, false, 8.2, 4150, false));
        }

        List<GamingSessionTracker.GamingSession> sessions = GamingSessionTracker.extractFromTrends(pts);
        assertEquals(2, sessions.size());
        assertEquals(100.0, sessions.get(0).bypassPct(), 0.1);
        assertEquals(0.0, sessions.get(1).bypassPct(), 0.1);

        GamingSessionTracker.HeatComparison cmp = GamingSessionTracker.compareBypassHeat(sessions);
        assertTrue(cmp.hasComparison());
        assertEquals(6.0, cmp.savedPeakTempC, 0.1);
    }

    @Test
    public void mergeDeduplicatesOverlappingStartsAndKeepsLongerSession() {
        GamingSessionTracker.GamingSession a = new GamingSessionTracker.GamingSession();
        a.startTime = BASE;
        a.endTime = BASE + 10 * 60_000L;
        a.durationMs = 10 * 60_000L;
        GamingSessionTracker.GamingSession b = new GamingSessionTracker.GamingSession();
        b.startTime = BASE + 60_000L;
        b.endTime = BASE + 20 * 60_000L;
        b.durationMs = 19 * 60_000L;

        List<GamingSessionTracker.GamingSession> merged = GamingSessionTracker.merge(
                Arrays.asList(a), Arrays.asList(b));
        assertEquals(1, merged.size());
        assertEquals(19 * 60_000L, merged.get(0).durationMs);
    }
}
