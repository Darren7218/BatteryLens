package com.darren.batterylens;

import org.junit.Test;
import java.util.Collections;
import static org.junit.Assert.*;

public class CsvExportsTest {
    @Test public void historicalMissingSensorsDoNotBecomeZeros() {
        String csv = CsvExports.trends(Collections.singletonList(
                new TrendPoint(1234, 123, 1, -1, Double.NaN, Double.NaN, false)));
        assertTrue(csv.startsWith("time_utc_ms,"));
        assertTrue(csv.contains(",power_w\n"));
        assertTrue(csv.contains("\n1234,123,1,,,,false,,false,\n"));
    }

    @Test public void finiteSignedPowerIsExportedToTrendsCsv() {
        String csv = CsvExports.trends(Collections.singletonList(
                new TrendPoint(1234, 123, 1, 50.0, 4000.0, 33.0, true, true, true, false, 18.2)));
        assertTrue(csv.contains(",18.2\n"));
    }

    @Test public void rejectedSessionReasonIsEscapedAndRetained() {
        CalibrationStore.Session session = new CalibrationStore.Session();
        session.source = "auto";
        session.reason = "Counter \"paused\", review";
        session.fccMah = Double.NaN;
        session.peakPowerW = 18.7;
        String csv = CsvExports.sessions(Collections.singletonList(session));
        assertTrue(csv.contains("\"Counter \"\"paused\"\", review\""));
        assertTrue(csv.contains("start_voltage_mv,end_voltage_mv,peak_power_w"));
        assertTrue(csv.contains(",18.7\n"));
    }
}
