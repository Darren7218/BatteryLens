package com.darren.batterylens;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class BatteryForecasterTest {

    private static File resolveRepoFile(String relativeFromRepoRoot, String relativeFromAppDir) {
        File f1 = new File(relativeFromRepoRoot);
        if (f1.exists()) return f1;
        File f2 = new File(relativeFromAppDir);
        if (f2.exists()) return f2;
        throw new AssertionError("Missing file: " + relativeFromRepoRoot + " (cwd=" + new File(".").getAbsolutePath() + ")");
    }

    private static BatteryForecaster loadModel() throws Exception {
        File binFile = resolveRepoFile(
                "app/src/main/res/raw/batterylens_forecaster.bin",
                "src/main/res/raw/batterylens_forecaster.bin");
        byte[] bytes = Files.readAllBytes(binFile.toPath());
        BatteryForecaster model = BatteryForecaster.fromBytes(bytes);
        assertNotNull("Failed to parse LENS v1 binary model", model);
        return model;
    }

    @Test
    public void matchesPythonInt8GoldenVectorsWithinTolerance() throws Exception {
        BatteryForecaster model = loadModel();
        File goldenFile = resolveRepoFile(
                "foundry/artifacts/golden_vectors.json",
                "../foundry/artifacts/golden_vectors.json");
        String raw = new String(Files.readAllBytes(goldenFile.toPath()), StandardCharsets.UTF_8);
        JSONObject doc = new JSONObject(raw);
        JSONArray vectors = doc.getJSONArray("vectors");
        assertEquals(20, vectors.length());

        double maxDiffTte = 0.0;
        double maxDiffFade = 0.0;
        for (int i = 0; i < vectors.length(); i++) {
            JSONObject vec = vectors.getJSONObject(i);
            JSONArray inp = vec.getJSONArray("input");
            float[][] seq = new float[BatteryForecaster.SEQ_LEN][BatteryForecaster.IN_FEATURES];
            for (int t = 0; t < BatteryForecaster.SEQ_LEN; t++) {
                JSONArray row = inp.getJSONArray(t);
                for (int f = 0; f < BatteryForecaster.IN_FEATURES; f++) {
                    seq[t][f] = (float) row.getDouble(f);
                }
            }
            JSONArray expected = vec.getJSONArray("int8_pred");
            float[] actual = model.predict(seq);
            double diffTte = Math.abs(actual[0] - expected.getDouble(0));
            double diffFade = Math.abs(actual[1] - expected.getDouble(1));
            maxDiffTte = Math.max(maxDiffTte, diffTte);
            maxDiffFade = Math.max(maxDiffFade, diffFade);
            assertTrue("TTE parity mismatch at vector " + i + ": diff=" + diffTte, diffTte < 1e-3);
            assertTrue("Fade parity mismatch at vector " + i + ": diff=" + diffFade, diffFade < 1e-3);
        }
        assertTrue(maxDiffTte < 1e-3 && maxDiffFade < 1e-3);
    }

    private static List<TrendPoint> buildSyntheticSeries(
            int count, long startMs, long stepMs, int boot,
            double socStart, double dropPerHour, double tempC,
            boolean interactive, boolean screenKnown, boolean hotspot,
            double currentMa, boolean plugged) {
        List<TrendPoint> pts = new ArrayList<>(count);
        long baseElapsed = 10_000_000L;
        for (int i = 0; i < count; i++) {
            long tMs = startMs + i * stepMs;
            long eMs = baseElapsed + i * stepMs;
            double soc = Math.max(1.0, socStart - dropPerHour * (i * stepMs / 3_600_000.0));
            pts.add(new TrendPoint(tMs, eMs, boot, soc, currentMa, tempC, plugged, interactive, screenKnown, hotspot));
        }
        return pts;
    }

    @Test
    public void physicalSanityInvariantsHoldOnJavaRuntime() throws Exception {
        BatteryForecaster model = loadModel();
        long t0 = 1_700_000_000_000L;
        long fiveMin = 5 * 60_000L;

        // 1. SoC monotonicity (88% vs 28% identical idle drain)
        BatteryForecaster.SequenceInput hi = BatteryForecaster.buildSequence(
                buildSyntheticSeries(24, t0, fiveMin, 1, 88.0, 1.8, 28.0, false, true, false, -150.0, false),
                null, 150f, 85);
        BatteryForecaster.SequenceInput lo = BatteryForecaster.buildSequence(
                buildSyntheticSeries(24, t0, fiveMin, 1, 28.0, 1.8, 28.0, false, true, false, -150.0, false),
                null, 150f, 85);
        assertTrue(hi.tteValid && lo.tteValid);
        float[] pHi = model.predict(hi.features);
        float[] pLo = model.predict(lo.features);
        assertTrue("Expected higher SoC TTE > low SoC TTE + 1.0h, got " + pHi[0] + " vs " + pLo[0],
                pHi[0] > pLo[0] + 1.0f);

        // 2. Heavy screen+hotspot drain vs standby idle
        BatteryForecaster.SequenceInput heavy = BatteryForecaster.buildSequence(
                buildSyntheticSeries(24, t0, fiveMin, 1, 65.0, 14.5, 38.0, true, true, true, -1250.0, false),
                null, 150f, 85);
        BatteryForecaster.SequenceInput idle = BatteryForecaster.buildSequence(
                buildSyntheticSeries(24, t0, fiveMin, 1, 65.0, 1.0, 26.0, false, true, false, -90.0, false),
                null, 150f, 85);
        float[] pHeavy = model.predict(heavy.features);
        float[] pIdle = model.predict(idle.features);
        assertTrue("Expected heavy load TTE < 0.6 * idle TTE, got " + pHeavy[0] + " vs " + pIdle[0],
                pHeavy[0] < pIdle[0] * 0.6f);

        // 3. Hot 42C + 100% limit vs cool 25.5C + 80% limit increases fade
        BatteryForecaster.SequenceInput hot = BatteryForecaster.buildSequence(
                buildSyntheticSeries(24, t0, fiveMin, 1, 65.0, 12.0, 42.0, true, true, true, -1100.0, false),
                null, 350f, 100);
        BatteryForecaster.SequenceInput cool = BatteryForecaster.buildSequence(
                buildSyntheticSeries(24, t0, fiveMin, 1, 65.0, 1.5, 25.5, false, true, false, -130.0, false),
                null, 350f, 80);
        float[] pHot = model.predict(hot.features);
        float[] pCool = model.predict(cool.features);
        assertTrue("Expected hot 100% fade > cool 80% + 1.5%, got " + pHot[1] + " vs " + pCool[1],
                pHot[1] > pCool[1] + 1.5f);

        // 4. Missing current sensor & unknown screen state produce bounded finite predictions
        BatteryForecaster.SequenceInput noCur = BatteryForecaster.buildSequence(
                buildSyntheticSeries(12, t0, fiveMin, 1, 60.0, 6.0, 33.0, false, false, false, Double.NaN, false),
                null, 200f, 0);
        assertTrue(noCur.tteValid && noCur.fadeValid);
        float[] pNoCur = model.predict(noCur.features);
        assertTrue(Float.isFinite(pNoCur[0]) && pNoCur[0] >= 0.05f && pNoCur[0] <= 72.0f);
        assertTrue(Float.isFinite(pNoCur[1]) && pNoCur[1] >= 1.0f && pNoCur[1] <= 30.0f);
    }

    @Test
    public void buildSequenceRespectsContinuityDurationAndPluggedStates() {
        long t0 = 1_700_000_000_000L;
        long fiveMin = 5 * 60_000L;

        BatteryForecaster.SequenceInput empty = BatteryForecaster.buildSequence(Collections.emptyList(), null, 0f, 0);
        assertFalse(empty.tteValid);
        assertFalse(empty.fadeValid);

        BatteryForecaster.SequenceInput pluggedOnly = BatteryForecaster.buildSequence(
                buildSyntheticSeries(10, t0, fiveMin, 1, 50.0, 0.0, 31.0, false, true, false, 800.0, true),
                null, 10f, 80);
        assertFalse(pluggedOnly.tteValid);
        assertFalse(pluggedOnly.fadeValid);

        // 4 points spanning only 9 minutes (< 15 min) -> fadeValid true, tteValid false
        BatteryForecaster.SequenceInput tooShort = BatteryForecaster.buildSequence(
                buildSyntheticSeries(4, t0, 3 * 60_000L, 1, 70.0, 6.0, 29.0, true, true, false, -500.0, false),
                null, 50f, 100);
        assertFalse(tooShort.tteValid);
        assertTrue(tooShort.fadeValid);

        // Reboot break splits out older boot segments
        List<TrendPoint> mixedBoot = new ArrayList<>();
        mixedBoot.addAll(buildSyntheticSeries(6, t0, fiveMin, 1, 80.0, 5.0, 30.0, true, true, false, -400.0, false));
        mixedBoot.addAll(buildSyntheticSeries(2, t0 + 10 * fiveMin, fiveMin, 2, 74.0, 5.0, 30.0, true, true, false, -400.0, false));
        BatteryForecaster.SequenceInput rebootShort = BatteryForecaster.buildSequence(mixedBoot, null, 50f, 100);
        assertFalse(rebootShort.tteValid);
        assertFalse(rebootShort.fadeValid);
    }

    @Test
    public void buildSequenceKeepsFadeValidWhenCurrentlyChargingAfterDischargeRun() throws Exception {
        BatteryForecaster model = loadModel();
        long t0 = 1_700_000_000_000L;
        long fiveMin = 5 * 60_000L;

        // 8 continuous unplugged points (35 min) followed by 3 charging points -> fadeValid=true, tteValid=false
        List<TrendPoint> dischargeThenCharge = new ArrayList<>();
        dischargeThenCharge.addAll(buildSyntheticSeries(8, t0, fiveMin, 1, 78.0, 8.0, 36.0, true, true, false, -750.0, false));
        long chargeBaseElapsed = 10_000_000L + 8 * fiveMin;
        for (int i = 0; i < 3; i++) {
            dischargeThenCharge.add(new TrendPoint(
                    t0 + (8 + i) * fiveMin,
                    chargeBaseElapsed + i * fiveMin,
                    1,
                    Math.min(95.0, 73.0 + i * 4.0),
                    1200.0,
                    38.5,
                    true,
                    false,
                    true,
                    false));
        }

        BatteryForecaster.SequenceInput chargingSeq = BatteryForecaster.buildSequence(dischargeThenCharge, null, 120f, 85);
        assertFalse(chargingSeq.tteValid);
        assertTrue(chargingSeq.fadeValid);
        float[] pred = model.predict(chargingSeq.features);
        assertTrue(Float.isFinite(pred[1]) && pred[1] >= 1.0f && pred[1] <= 30.0f);

        // Also when recently unplugged after a charge (< 15 min), still keeps fadeValid=true from prior run
        List<TrendPoint> justUnplugged = new ArrayList<>(dischargeThenCharge);
        justUnplugged.add(new TrendPoint(
                t0 + 11 * fiveMin,
                chargeBaseElapsed + 3 * fiveMin,
                1,
                84.0,
                -300.0,
                34.0,
                false,
                true,
                true,
                false));
        BatteryForecaster.SequenceInput shortPostCharge = BatteryForecaster.buildSequence(justUnplugged, null, 120f, 85);
        assertFalse(shortPostCharge.tteValid);
        assertTrue(shortPostCharge.fadeValid);
    }

    @Test
    public void trimMemoryReleasesAndReloadsModelCleanly() throws Exception {
        BatteryForecaster m1 = loadModel();
        float[][] seq = BatteryForecaster.buildSequence(
                buildSyntheticSeries(24, 1_700_000_000_000L, 5 * 60_000L, 1, 80.0, 4.0, 31.0, true, true, false, -450.0, false),
                null, 100f, 85).features;
        float[] firstPred = m1.predict(seq);

        BatteryForecaster.trimMemory();
        assertEquals("Standby (loads with insights)", BatteryForecaster.statusLabel());

        BatteryForecaster m2 = loadModel();
        float[] secondPred = m2.predict(seq);
        assertEquals(firstPred[0], secondPred[0], 1e-6f);
        assertEquals(firstPred[1], secondPred[1], 1e-6f);
    }

    @Test
    public void malformedBinaryFailsGracefully() {
        assertNull(BatteryForecaster.fromBytes(null));
        assertNull(BatteryForecaster.fromBytes(new byte[]{1, 2, 3}));
        byte[] badMagic = new byte[128];
        badMagic[0] = 'B'; badMagic[1] = 'A'; badMagic[2] = 'D'; badMagic[3] = '!';
        assertNull(BatteryForecaster.fromBytes(badMagic));
    }
}
