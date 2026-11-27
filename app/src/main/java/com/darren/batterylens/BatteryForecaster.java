package com.darren.batterylens;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java INT8 runtime for BatteryLens time-series 1D-CNN + Tiny GRU forecaster.
 * Matches Foundry LENS v1 format with zero third-party or JNI dependencies.
 */
final class BatteryForecaster {
    static final int SEQ_LEN = 24;
    static final int IN_FEATURES = 10;
    private static final int MIN_UNPLUGGED_POINTS = 4;
    private static final long MIN_TTE_DURATION_MS = 15 * 60_000L;
    private static final int EXPECTED_MAGIC = 0x4C454E53; // "LENS"
    private static final int EXPECTED_VERSION = 1;
    private static final int EXPECTED_ARCH_ID = 1; // cnn1d_gru

    private static volatile BatteryForecaster cached;
    private static volatile boolean loadAttempted;

    static final class Forecast {
        final double timeToEmptyHours;
        final double annualFadePct;
        final boolean tteValid;
        final boolean fadeValid;

        Forecast(double timeToEmptyHours, double annualFadePct, boolean tteValid, boolean fadeValid) {
            this.timeToEmptyHours = timeToEmptyHours;
            this.annualFadePct = annualFadePct;
            this.tteValid = tteValid;
            this.fadeValid = fadeValid;
        }
    }

    static final class SequenceInput {
        final float[][] features;
        final boolean tteValid;
        final boolean fadeValid;

        SequenceInput(float[][] features, boolean tteValid, boolean fadeValid) {
            this.features = features;
            this.tteValid = tteValid;
            this.fadeValid = fadeValid;
        }
    }

    final int seqLen, inFeatures, convCh, gruHidden, fcHidden, outDim;
    private final float[] mean, std;
    private final float[] wConv1, bConv1;
    private final float[] wConv2, bConv2;
    private final float[] wGruIh, bGruIh;
    private final float[] wGruHh, bGruHh;
    private final float[] wFc1, bFc1;
    private final float[] wOut, bOut;

    private final Object scratchLock = new Object();
    private final float[][] bufXNorm;
    private final float[][] bufC1;
    private final float[][] bufC2;
    private final float[] bufPoolMean;
    private final float[] bufH;
    private final float[] bufGi;
    private final float[] bufGh;
    private final float[] bufFeat;
    private final float[] bufFc1;
    private final float[] bufRawOut;

    private BatteryForecaster(
            int seqLen, int inFeatures, int convCh, int gruHidden, int fcHidden, int outDim,
            float[] mean, float[] std,
            float[] wConv1, float[] bConv1,
            float[] wConv2, float[] bConv2,
            float[] wGruIh, float[] bGruIh,
            float[] wGruHh, float[] bGruHh,
            float[] wFc1, float[] bFc1,
            float[] wOut, float[] bOut) {
        this.seqLen = seqLen;
        this.inFeatures = inFeatures;
        this.convCh = convCh;
        this.gruHidden = gruHidden;
        this.fcHidden = fcHidden;
        this.outDim = outDim;
        this.mean = mean;
        this.std = std;
        this.wConv1 = wConv1;
        this.bConv1 = bConv1;
        this.wConv2 = wConv2;
        this.bConv2 = bConv2;
        this.wGruIh = wGruIh;
        this.bGruIh = bGruIh;
        this.wGruHh = wGruHh;
        this.bGruHh = bGruHh;
        this.wFc1 = wFc1;
        this.bFc1 = bFc1;
        this.wOut = wOut;
        this.bOut = bOut;
        this.bufXNorm = new float[seqLen][inFeatures];
        this.bufC1 = new float[seqLen][convCh];
        this.bufC2 = new float[seqLen][convCh];
        this.bufPoolMean = new float[convCh];
        this.bufH = new float[gruHidden];
        this.bufGi = new float[3 * gruHidden];
        this.bufGh = new float[3 * gruHidden];
        this.bufFeat = new float[gruHidden + convCh + inFeatures];
        this.bufFc1 = new float[fcHidden];
        this.bufRawOut = new float[outDim];
    }

    static BatteryForecaster fromResources(Context context) {
        BatteryForecaster instance = cached;
        if (instance != null) return instance;
        if (loadAttempted) return null;
        synchronized (BatteryForecaster.class) {
            if (cached != null) return cached;
            if (loadAttempted) return null;
            loadAttempted = true;
            if (context == null) return null;
            try (InputStream is = context.getApplicationContext().getResources()
                    .openRawResource(R.raw.batterylens_forecaster)) {
                cached = fromStream(is);
            } catch (IOException | RuntimeException ignored) {
                cached = null;
            }
            return cached;
        }
    }

    static String statusLabel() {
        if (cached != null) return "Ready (INT8 1D-CNN+GRU)";
        return loadAttempted ? "Unavailable" : "Standby (loads with insights)";
    }

    static synchronized void trimMemory() {
        cached = null;
        loadAttempted = false;
    }

    static BatteryForecaster fromBytes(byte[] raw) {
        if (raw == null || raw.length < 64) return null;
        return fromStream(new ByteArrayInputStream(raw));
    }

    static BatteryForecaster fromStream(InputStream in) {
        if (in == null) return null;
        try {
            DataInputStream dis = new DataInputStream(in);
            int magic = dis.readInt();
            int version = dis.readUnsignedShort();
            int archId = dis.readUnsignedShort();
            int seqLen = dis.readUnsignedShort();
            int inFeat = dis.readUnsignedShort();
            int convCh = dis.readUnsignedShort();
            int gruH = dis.readUnsignedShort();
            int fcH = dis.readUnsignedShort();
            int outDim = dis.readUnsignedShort();
            if (magic != EXPECTED_MAGIC || version != EXPECTED_VERSION || archId != EXPECTED_ARCH_ID
                    || seqLen != SEQ_LEN || inFeat != IN_FEATURES
                    || convCh <= 0 || convCh > 128 || gruH <= 0 || gruH > 128
                    || fcH <= 0 || fcH > 128 || outDim != 2) {
                return null;
            }

            float[] mean = readFloatArray(dis, inFeat);
            float[] std = readFloatArray(dis, inFeat);
            for (int i = 0; i < std.length; i++) {
                if (!Float.isFinite(std[i]) || std[i] < 1e-4f) std[i] = 1f;
                if (!Float.isFinite(mean[i])) mean[i] = 0f;
            }

            int numTensors = dis.readUnsignedShort();
            if (numTensors != 6) return null;

            float[][] weights = new float[6][];
            float[][] biases = new float[6][];
            int[] expectedW = {
                    convCh * inFeat * 3,
                    convCh * convCh * 3,
                    3 * gruH * convCh,
                    3 * gruH * gruH,
                    fcH * (gruH + convCh + inFeat),
                    outDim * fcH
            };
            int[] expectedB = {convCh, convCh, 3 * gruH, 3 * gruH, fcH, outDim};

            for (int i = 0; i < 6; i++) {
                int nw = dis.readInt();
                float scale = dis.readFloat();
                if (nw != expectedW[i] || !Float.isFinite(scale)) return null;
                byte[] q = new byte[nw];
                dis.readFully(q);
                float[] w = new float[nw];
                for (int j = 0; j < nw; j++) {
                    w[j] = q[j] * scale;
                }
                int nb = dis.readInt();
                if (nb != expectedB[i]) return null;
                float[] b = readFloatArray(dis, nb);
                weights[i] = w;
                biases[i] = b;
            }

            return new BatteryForecaster(
                    seqLen, inFeat, convCh, gruH, fcH, outDim,
                    mean, std,
                    weights[0], biases[0],
                    weights[1], biases[1],
                    weights[2], biases[2],
                    weights[3], biases[3],
                    weights[4], biases[4],
                    weights[5], biases[5]);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static float[] readFloatArray(DataInputStream dis, int count) throws IOException {
        float[] out = new float[count];
        for (int i = 0; i < count; i++) out[i] = dis.readFloat();
        return out;
    }

    /** Executes end-to-end feature construction & INT8 inference on AppWorker. */
    static Forecast forecast(Context c, List<TrendPoint> points, BatteryReadings live, float observedCycles, int chargeLimitPct) {
        SequenceInput seq = buildSequence(points, live, observedCycles, chargeLimitPct);
        if (!seq.tteValid && !seq.fadeValid) {
            ForecastCalibrator.onForecastOnWorker(c, points, live, Double.NaN, false);
            return new Forecast(Double.NaN, Double.NaN, false, false);
        }
        BatteryForecaster model = fromResources(c);
        if (model == null) {
            return new Forecast(Double.NaN, Double.NaN, false, false);
        }
        float[] pred = model.predict(seq.features);
        double calibratedTte = ForecastCalibrator.onForecastOnWorker(c, points, live, pred[0], seq.tteValid);
        return new Forecast(calibratedTte, pred[1], seq.tteValid, seq.fadeValid);
    }

    /** Collects up to SEQ_LEN continuous unplugged points ending at or before endIndexInclusive. */
    private static List<TrendPoint> collectUnpluggedRun(List<TrendPoint> points, int endIndexInclusive) {
        List<TrendPoint> tailReversed = new ArrayList<>(SEQ_LEN);
        for (int i = endIndexInclusive; i >= 0 && tailReversed.size() < SEQ_LEN; i--) {
            TrendPoint p = points.get(i);
            if (p == null || p.plugged || !MeasurementRules.validSoc(p.soc)) {
                break;
            }
            if (!tailReversed.isEmpty()) {
                TrendPoint newer = tailReversed.get(tailReversed.size() - 1);
                if (!newer.connectsTo(p)) break;
            }
            tailReversed.add(p);
        }
        Collections.reverse(tailReversed);
        return tailReversed;
    }

    /**
     * Converts trailing continuous TrendPoints into the exact (24 x 10) model input tensor.
     * When currently charging (or immediately after unplugging from a charge), falls back to the
     * most recent continuous discharge run for aging-pace inference (tteValid=false, fadeValid=true).
     */
    static SequenceInput buildSequence(List<TrendPoint> points, BatteryReadings live,
                                       float observedCycles, int chargeLimitPct) {
        if (points == null || points.isEmpty()) {
            return new SequenceInput(new float[SEQ_LEN][IN_FEATURES], false, false);
        }

        boolean livePlugged = live != null && live.isPlugged();
        List<TrendPoint> chosen = null;
        boolean allowTte = false;

        if (!livePlugged) {
            List<TrendPoint> trailing = collectUnpluggedRun(points, points.size() - 1);
            if (trailing.size() >= MIN_UNPLUGGED_POINTS) {
                long spanMs = trailing.get(trailing.size() - 1).elapsed - trailing.get(0).elapsed;
                if (spanMs >= MIN_TTE_DURATION_MS || points.size() == trailing.size()) {
                    chosen = trailing;
                    allowTte = spanMs >= MIN_TTE_DURATION_MS;
                } else {
                    // Check whether this short trailing unplugged slice came directly after charging;
                    // if so, keep searching behind the charge session for a full discharge run.
                    int prevIdx = points.size() - trailing.size() - 1;
                    TrendPoint prev = prevIdx >= 0 ? points.get(prevIdx) : null;
                    if (prev == null || !prev.plugged) {
                        chosen = trailing;
                        allowTte = false;
                    }
                }
            }
        }

        boolean canSearchAcrossCharge = livePlugged;
        if (!canSearchAcrossCharge) {
            for (int i = points.size() - 1; i >= 0; i--) {
                TrendPoint p = points.get(i);
                if (p != null && p.plugged) {
                    canSearchAcrossCharge = true;
                    break;
                }
            }
        }

        if (chosen == null && canSearchAcrossCharge) {
            int idx = points.size() - 1;
            while (idx >= 0) {
                TrendPoint p = points.get(idx);
                if (p == null || p.plugged || !MeasurementRules.validSoc(p.soc)) {
                    idx--;
                    continue;
                }
                List<TrendPoint> run = collectUnpluggedRun(points, idx);
                int runStartIdx = Math.max(0, idx - run.size() + 1);
                if (run.size() >= MIN_UNPLUGGED_POINTS) {
                    long spanMs = run.get(run.size() - 1).elapsed - run.get(0).elapsed;
                    if (spanMs >= MIN_TTE_DURATION_MS) {
                        chosen = run;
                        allowTte = false;
                        break;
                    }
                }
                idx = runStartIdx - 1;
            }
        }

        if (chosen == null || chosen.size() < MIN_UNPLUGGED_POINTS) {
            return new SequenceInput(new float[SEQ_LEN][IN_FEATURES], false, false);
        }

        int n = chosen.size();
        long durationMs = chosen.get(n - 1).elapsed - chosen.get(0).elapsed;
        boolean tteValid = allowTte && !livePlugged && durationMs >= MIN_TTE_DURATION_MS;
        boolean fadeValid = true;

        int pad = SEQ_LEN - n;
        double[] soc = new double[SEQ_LEN];
        double[] temp = new double[SEQ_LEN];
        double[] scr = new double[SEQ_LEN];
        double[] hot = new double[SEQ_LEN];
        double[] cur = new double[SEQ_LEN];
        double[] dtH = new double[SEQ_LEN];

        TrendPoint first = chosen.get(0);
        for (int t = 0; t < pad; t++) {
            soc[t] = first.soc;
            temp[t] = first.temperatureC;
            scr[t] = first.screenKnown ? (first.interactive ? 1.0 : 0.0) : 0.5;
            hot[t] = first.hotspotMarked ? 1.0 : 0.0;
            cur[t] = first.currentMa;
            dtH[t] = 0.0;
        }
        for (int i = 0; i < n; i++) {
            int t = pad + i;
            TrendPoint p = chosen.get(i);
            soc[t] = p.soc;
            temp[t] = p.temperatureC;
            scr[t] = p.screenKnown ? (p.interactive ? 1.0 : 0.0) : 0.5;
            hot[t] = p.hotspotMarked ? 1.0 : 0.0;
            cur[t] = p.currentMa;
            if (i == 0) {
                dtH[t] = 0.0;
            } else {
                long diffMs = p.elapsed - chosen.get(i - 1).elapsed;
                dtH[t] = diffMs > 0 ? diffMs / 3_600_000.0 : 0.0;
            }
        }

        float effectiveCycles = (live != null && live.cycles >= 0) ? live.cycles : Math.max(0f, observedCycles);
        float cycNorm = clamp(effectiveCycles / 500f, 0f, 3f);
        float limitVal = chargeLimitPct > 0 ? chargeLimitPct : 100f;
        float limNorm = clamp(limitVal / 100f, 0.5f, 1.0f);

        float[][] seq = new float[SEQ_LEN][IN_FEATURES];
        for (int t = 0; t < SEQ_LEN; t++) {
            double sVal = clamp((float) soc[t], 0f, 100f);
            float dT = t > 0 ? clamp((float) dtH[t], 0f, 0.5f) : 0f;
            float rate = 0f;
            if (t > 0 && dT > 1e-4f && soc[t - 1] > sVal) {
                rate = clamp((float) ((soc[t - 1] - sVal) / dT), 0f, 60f);
            }
            float tc = Double.isFinite(temp[t]) ? clamp((float) temp[t], -10f, 70f) : 30f;
            float cAvail = Double.isFinite(cur[t]) ? 1f : 0f;
            float cDisp = Double.isFinite(cur[t]) ? clamp((float) (Math.abs(cur[t]) / 1000.0), 0f, 5f) : 0f;

            seq[t][0] = (float) (sVal / 100.0);
            seq[t][1] = rate;
            seq[t][2] = tc;
            seq[t][3] = (float) scr[t];
            seq[t][4] = (float) hot[t];
            seq[t][5] = cDisp;
            seq[t][6] = cAvail;
            seq[t][7] = dT;
            seq[t][8] = cycNorm;
            seq[t][9] = limNorm;
        }
        return new SequenceInput(seq, tteValid, fadeValid);
    }

    /** Package-private inference entrypoint for parity tests against Python INT8 golden vectors. */
    float[] predict(float[][] rawSeq) {
        if (rawSeq == null || rawSeq.length != seqLen) {
            throw new IllegalArgumentException("Expected sequence length " + seqLen);
        }
        synchronized (scratchLock) {
            for (int t = 0; t < seqLen; t++) {
                for (int f = 0; f < inFeatures; f++) {
                    float v = (rawSeq[t][f] - mean[f]) / std[f];
                    bufXNorm[t][f] = clamp(v, -8.0f, 8.0f);
                }
            }

            conv1dCausalRelu(bufXNorm, wConv1, bConv1, inFeatures, convCh, bufC1);
            conv1dCausalRelu(bufC1, wConv2, bConv2, convCh, convCh, bufC2);

            for (int ch = 0; ch < convCh; ch++) {
                bufPoolMean[ch] = 0.0f;
            }
            for (int t = 0; t < seqLen; t++) {
                for (int ch = 0; ch < convCh; ch++) {
                    bufPoolMean[ch] += bufC2[t][ch];
                }
            }
            for (int ch = 0; ch < convCh; ch++) {
                bufPoolMean[ch] /= (float) seqLen;
            }

            for (int k = 0; k < gruHidden; k++) {
                bufH[k] = 0.0f;
            }
            for (int t = 0; t < seqLen; t++) {
                float[] xt = bufC2[t];
                for (int row = 0; row < 3 * gruHidden; row++) {
                    float accI = bGruIh[row];
                    int ihOff = row * convCh;
                    for (int c = 0; c < convCh; c++) {
                        accI += wGruIh[ihOff + c] * xt[c];
                    }
                    bufGi[row] = accI;

                    float accH = bGruHh[row];
                    int hhOff = row * gruHidden;
                    for (int k = 0; k < gruHidden; k++) {
                        accH += wGruHh[hhOff + k] * bufH[k];
                    }
                    bufGh[row] = accH;
                }
                for (int k = 0; k < gruHidden; k++) {
                    float r = sigmoid(bufGi[k] + bufGh[k]);
                    float z = sigmoid(bufGi[gruHidden + k] + bufGh[gruHidden + k]);
                    float nGate = (float) Math.tanh(bufGi[2 * gruHidden + k] + r * bufGh[2 * gruHidden + k]);
                    bufH[k] = (1.0f - z) * nGate + z * bufH[k];
                }
            }

            int featDim = gruHidden + convCh + inFeatures;
            System.arraycopy(bufH, 0, bufFeat, 0, gruHidden);
            System.arraycopy(bufPoolMean, 0, bufFeat, gruHidden, convCh);
            System.arraycopy(bufXNorm[seqLen - 1], 0, bufFeat, gruHidden + convCh, inFeatures);

            for (int o = 0; o < fcHidden; o++) {
                float acc = bFc1[o];
                int rowOff = o * featDim;
                for (int j = 0; j < featDim; j++) {
                    acc += wFc1[rowOff + j] * bufFeat[j];
                }
                bufFc1[o] = acc > 0.0f ? acc : 0.0f;
            }

            for (int o = 0; o < outDim; o++) {
                float acc = bOut[o];
                int rowOff = o * fcHidden;
                for (int j = 0; j < fcHidden; j++) {
                    acc += wOut[rowOff + j] * bufFc1[j];
                }
                bufRawOut[o] = acc;
            }

            float r0 = clamp(bufRawOut[0], -5.0f, 6.0f);
            float tte = clamp((float) Math.expm1(r0), 0.05f, 72.0f);
            float r1 = bufRawOut[1];
            float softplus = (float) (Math.log1p(Math.exp(-Math.abs(r1))) + Math.max(r1, 0.0f));
            float fade = clamp(softplus, 1.0f, 30.0f);
            return new float[]{tte, fade};
        }
    }

    private void conv1dCausalRelu(float[][] x, float[] w, float[] b, int cIn, int cOut, float[][] out) {
        int strideOut = cIn * 3;
        for (int t = 0; t < seqLen; t++) {
            for (int o = 0; o < cOut; o++) {
                float acc = b[o];
                int oBase = o * strideOut;
                for (int c = 0; c < cIn; c++) {
                    int cBase = oBase + c * 3;
                    for (int k = 0; k < 3; k++) {
                        int ti = t + k - 2;
                        if (ti >= 0) {
                            acc += w[cBase + k] * x[ti][c];
                        }
                    }
                }
                out[t][o] = acc > 0.0f ? acc : 0.0f;
            }
        }
    }

    private static float sigmoid(float v) {
        float clipped = clamp(v, -60.0f, 60.0f);
        return (float) (1.0 / (1.0 + Math.exp(-clipped)));
    }

    private static float clamp(float v, float lo, float hi) {
        if (!Float.isFinite(v)) return lo;
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
