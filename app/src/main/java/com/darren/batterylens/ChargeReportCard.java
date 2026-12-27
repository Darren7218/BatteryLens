package com.darren.batterylens;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Builds and renders shareable PNG charge report cards without external libraries. */
final class ChargeReportCard {
    static final String REPORTS_DIR = "reports";

    private ChargeReportCard() { }

    static String formatSplitLabel(CalibrationStore.Session s, UiKit ui) {
        StringBuilder sb = new StringBuilder();
        if (s.splitLowMs > 0 && s.splitLowStartSoc >= 0) {
            sb.append(ui.zero.format(s.splitLowStartSoc)).append("→50%: ").append(ui.formatDuration(s.splitLowMs));
        }
        if (s.split50To80Ms > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("50→80%: ").append(ui.formatDuration(s.split50To80Ms));
        }
        return sb.length() > 0 ? sb.toString() : ui.str(R.string.unavailable_label);
    }

    static Uri renderAndSavePng(Context context, CalibrationStore.Session s, String chargerLabel, boolean lightMode) {
        if (context == null || s == null) return null;
        int size = 1080;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int bg = lightMode ? Color.rgb(243, 247, 249) : Color.rgb(9, 20, 26);
        int card = lightMode ? Color.WHITE : Color.rgb(18, 35, 43);
        int tile = lightMode ? Color.rgb(231, 239, 243) : Color.rgb(13, 27, 34);
        int stroke = lightMode ? Color.rgb(196, 214, 222) : Color.rgb(42, 68, 78);
        int primary = lightMode ? Color.rgb(15, 32, 39) : Color.rgb(244, 247, 252);
        int secondary = lightMode ? Color.rgb(74, 98, 108) : Color.rgb(167, 189, 197);
        int accent = lightMode ? Color.rgb(11, 138, 114) : Color.rgb(109, 235, 209);
        int blue = lightMode ? Color.rgb(13, 110, 194) : Color.rgb(103, 192, 255);

        c.drawColor(bg);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(card);
        RectF cardRect = new RectF(56, 56, size - 56, size - 56);
        c.drawRoundRect(cardRect, 48, 48, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3);
        p.setColor(stroke);
        c.drawRoundRect(cardRect, 48, 48, p);

        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setColor(accent);
        p.setTextSize(30);
        c.drawText("BATTERYLENS · CHARGE REPORT CARD", 112, 136, p);

        DecimalFormat zero = new DecimalFormat("0");
        DecimalFormat one = new DecimalFormat("0.0");
        SimpleDateFormat df = new SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault());

        p.setColor(primary);
        p.setTextSize(82);
        c.drawText(zero.format(s.startSoc) + "% → " + zero.format(s.endSoc) + "%", 112, 244, p);

        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setColor(secondary);
        p.setTextSize(32);
        c.drawText(df.format(new Date(s.endTime)) + "  ·  " + formatShortDur(s.durationMs()), 112, 298, p);
        p.setColor(blue);
        c.drawText("Charger: " + (chargerLabel == null || chargerLabel.isEmpty() ? "Unknown" : chargerLabel), 112, 346, p);

        String avgW = Double.isFinite(s.avgPowerW) ? one.format(s.avgPowerW) + " W" : "—";
        String peakW = Double.isFinite(s.peakPowerW) ? one.format(s.peakPowerW) + " W" : "—";
        String peakT = Double.isFinite(s.maxTemp) ? one.format(s.maxTemp) + "°C" : "—";
        String avgT = Double.isFinite(s.avgTempC) ? one.format(s.avgTempC) + "°C" : "—";
        String fastDur = s.fastChargeMs >= 60_000L ? formatShortDur(s.fastChargeMs) : "0m";
        String bypassDur = s.bypassChargeMs >= 60_000L ? formatShortDur(s.bypassChargeMs) : "0m";
        String splitLow = (s.splitLowMs > 0 && s.splitLowStartSoc >= 0)
                ? zero.format(s.splitLowStartSoc) + "→50%: " + formatShortDur(s.splitLowMs) : "—";
        String splitHigh = s.split50To80Ms > 0 ? "50→80%: " + formatShortDur(s.split50To80Ms) : "—";

        drawTile(c, p, tile, stroke, secondary, primary, 112, 400, 408, 130, "AVG / PEAK POWER", avgW + " / " + peakW);
        drawTile(c, p, tile, stroke, secondary, primary, 560, 400, 408, 130, "PEAK / AVG TEMP", peakT + " / " + avgT);
        drawTile(c, p, tile, stroke, secondary, primary, 112, 558, 408, 130, "FAST / SUPER FAST", fastDur);
        drawTile(c, p, tile, stroke, secondary, primary, 560, 558, 408, 130, "BYPASS TIME", bypassDur);
        drawTile(c, p, tile, stroke, secondary, primary, 112, 716, 408, 130, "FIRST SPLIT", splitLow);
        drawTile(c, p, tile, stroke, secondary, primary, 560, 716, 408, 130, "MID SPLIT", splitHigh);

        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setColor(s.used ? accent : secondary);
        p.setTextSize(30);
        String verdict = s.used
                ? "Eligible estimate: " + zero.format(s.fccMah) + " mAh"
                : "History only · " + (s.reason != null ? s.reason.split(" • ")[0] : "");
        c.drawText(verdict.length() > 54 ? verdict.substring(0, 54) + "…" : verdict, 112, 912, p);

        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setColor(secondary);
        p.setTextSize(26);
        c.drawText("BatteryLens 3.5 · Local battery telemetry (no cloud)", 112, 972, p);

        File dir = new File(context.getCacheDir(), REPORTS_DIR);
        if (!dir.exists() && !dir.mkdirs()) return null;
        File out = new File(dir, "charge-report-" + Math.max(1L, s.endTime) + ".png");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 95, fos);
        } catch (Exception ignored) {
            return null;
        } finally {
            bmp.recycle();
        }
        return Uri.parse("content://" + context.getPackageName() + ".reports/" + out.getName());
    }

    private static void drawTile(
            Canvas c, Paint p, int fill, int stroke, int labelColor, int valueColor,
            float x, float y, float w, float h, String label, String val) {
        RectF r = new RectF(x, y, x + w, y + h);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawRoundRect(r, 24, 24, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2);
        p.setColor(stroke);
        c.drawRoundRect(r, 24, 24, p);
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setColor(labelColor);
        p.setTextSize(22);
        c.drawText(label, x + 28, y + 46, p);
        p.setColor(valueColor);
        p.setTextSize(34);
        c.drawText(val, x + 28, y + 98, p);
    }

    private static String formatShortDur(long ms) {
        if (ms < 0) return "—";
        long min = ms / 60_000L;
        if (min < 1) return "<1m";
        if (min < 60) return min + "m";
        return (min / 60) + "h " + (min % 60) + "m";
    }
}
