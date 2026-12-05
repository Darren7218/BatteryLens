package com.darren.batterylens;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

final class LiveChartView extends View {
    private final int gridColor;
    private final int textColor;
    private final int socColor;
    private final int currentColor;
    private final int tempColor;
    private final int powerColor;
    private final int pillFillColor;
    private final int pillStrokeColor;
    private final int pillTextColor;
    private final int centerDotColor;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint areaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chargeBandPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();
    private final RectF readoutBox = new RectF();
    private final Date tempDate = new Date();
    private final float density;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat dayClock = new SimpleDateFormat("MMM d", Locale.getDefault());
    private final SimpleDateFormat scrubClock = new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault());
    private List<TrendPoint> points = Collections.emptyList();
    private long[] pointTimes = new long[0];
    private boolean[] pointValid = new boolean[0];
    private int metric;
    private int shaderColor;
    private float shaderBottom = -1f;
    private int selectedIndex = -1;
    private float plotLeft, plotRight, plotTop, plotBottom;
    private long plotFirstTime, plotLastTime;
    private double plotMin, plotMax;

    LiveChartView(Context c) {
        super(c);
        boolean light = UiKit.isLightTheme(c);
        gridColor = light ? Color.rgb(207, 221, 227) : Color.rgb(38, 60, 68);
        textColor = light ? Color.rgb(74, 98, 108) : Color.rgb(167, 189, 197);
        socColor = light ? Color.rgb(11, 138, 114) : Color.rgb(109, 235, 209);
        currentColor = light ? Color.rgb(13, 110, 194) : Color.rgb(103, 192, 255);
        tempColor = light ? Color.rgb(184, 107, 0) : Color.rgb(255, 196, 92);
        powerColor = light ? Color.rgb(124, 58, 237) : Color.rgb(186, 156, 255);
        pillFillColor = light ? Color.rgb(255, 255, 255) : Color.rgb(13, 27, 34);
        pillStrokeColor = light ? Color.rgb(158, 197, 206) : Color.rgb(52, 92, 102);
        pillTextColor = light ? Color.rgb(15, 32, 39) : Color.rgb(244, 247, 252);
        centerDotColor = light ? Color.WHITE : Color.rgb(18, 35, 43);

        density = c.getResources().getDisplayMetrics().density;
        gridPaint.setColor(gridColor);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(dp(1));
        gridPaint.setPathEffect(new DashPathEffect(new float[]{dp(4), dp(4)}, 0));

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(dp(2.2f));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        areaPaint.setStyle(Paint.Style.FILL);
        chargeBandPaint.setStyle(Paint.Style.FILL);
        chargeBandPaint.setColor(Color.argb(light ? 26 : 30, Color.red(socColor), Color.green(socColor), Color.blue(socColor)));
        paint.setFontFeatureSettings("tnum");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    /** Returns the valid reading index closest in horizontal pixel space to touchX, or -1 if none. */
    static int findNearestValidIndex(
            long[] times, boolean[] valid, long firstTime, long lastTime,
            float left, float right, float touchX) {
        if (times == null || valid == null || times.length == 0 || times.length != valid.length || right <= left) {
            return -1;
        }
        int bestIdx = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        double spanX = right - left;
        double spanT = (double) lastTime - (double) firstTime;
        for (int i = 0; i < times.length; i++) {
            if (!valid[i]) continue;
            double x = firstTime == lastTime || spanT <= 0.0
                    ? (left + right) * 0.5
                    : left + spanX * (times[i] - firstTime) / spanT;
            double d = Math.abs(x - touchX);
            if (d < bestDist) {
                bestDist = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    void setData(List<TrendPoint> data, int metric) {
        this.points = data == null ? Collections.emptyList() : data;
        this.metric = metric;
        this.selectedIndex = -1;
        int n = this.points.size();
        this.pointTimes = new long[n];
        this.pointValid = new boolean[n];
        String name = metric == 0 ? "Battery level" : metric == 1 ? "Current" : metric == 2 ? "Temperature" : "Power";
        double latest = this.points.isEmpty() ? Double.NaN : value(this.points.get(n - 1));
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            TrendPoint p = this.points.get(i);
            pointTimes[i] = p.time;
            double v = value(p);
            if (Double.isFinite(v)) {
                pointValid[i] = true;
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
        }
        String rangePart = Double.isFinite(minV) && Double.isFinite(maxV)
                ? ", range " + label(minV) + " to " + label(maxV) : "";
        setContentDescription(name + " chart, " + n + " readings" + rangePart + ". Latest: "
                + (Double.isFinite(latest) ? label(latest) : "unavailable") + ". Gaps indicate missing observations.");
        invalidate();
    }

    void releaseMemory() {
        points = Collections.emptyList();
        pointTimes = new long[0];
        pointValid = new boolean[0];
        selectedIndex = -1;
        linePath.reset();
        fillPath.reset();
        areaPaint.setShader(null);
        shaderBottom = -1f;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (points.isEmpty() || plotRight <= plotLeft) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            int nearest = findNearestValidIndex(pointTimes, pointValid, plotFirstTime, plotLastTime,
                    plotLeft, plotRight, event.getX());
            if (nearest >= 0) {
                ViewParent parent = getParent();
                if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                if (nearest != selectedIndex) {
                    selectedIndex = nearest;
                    invalidate();
                }
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            ViewParent parent = getParent();
            if (parent != null) parent.requestDisallowInterceptTouchEvent(false);
            if (selectedIndex >= 0) {
                selectedIndex = -1;
                invalidate();
            }
            if (action == MotionEvent.ACTION_UP) performClick();
            return true;
        }
        return super.onTouchEvent(event);
    }

    private double value(TrendPoint p) {
        return metric == 0 ? (MeasurementRules.validSoc(p.soc) ? p.soc : Double.NaN)
                : metric == 1 ? p.currentMa
                : metric == 2 ? p.temperatureC : p.powerW;
    }

    private String label(double n) {
        if (metric == 3) return String.format(Locale.getDefault(), "%.1f W", n);
        return String.format(Locale.getDefault(), metric == 2 ? "%.1f°" : "%.0f", n)
                + (metric == 0 ? "%" : metric == 1 ? " mA" : "C");
    }

    private String axisLabel(double n) {
        if (metric == 3) return String.format(Locale.getDefault(), "%.1f", n);
        return String.format(Locale.getDefault(), metric == 2 ? "%.1f°" : "%.0f", n) + (metric == 0 ? "%" : "");
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float left = dp(58), right = getWidth() - dp(12), top = dp(18), bottom = getHeight() - dp(32);
        plotLeft = left;
        plotRight = right;
        plotTop = top;
        plotBottom = bottom;
        paint.setTextSize(dp(11));
        paint.setStrokeWidth(dp(1));
        paint.setStyle(Paint.Style.FILL);
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        int valid = 0;
        for (int i = 0; i < points.size(); i++) {
            double v = value(points.get(i));
            if (Double.isFinite(v)) {
                if (v < min) min = v;
                if (v > max) max = v;
                valid++;
            }
        }
        if (valid == 0) {
            paint.setColor(textColor);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(getContext().getString(R.string.chart_no_readings), getWidth() / 2f, getHeight() / 2f, paint);
            return;
        }
        if (metric == 0) {
            min = 0;
            max = 100;
        } else {
            double pad = Math.max(metric == 1 ? 50 : 1, (max - min) * .15);
            min -= pad;
            max += pad;
        }
        long first = points.get(0).time, last = points.get(points.size() - 1).time;
        plotFirstTime = first;
        plotLastTime = last;
        plotMin = min;
        plotMax = max;

        for (int i = 0; i <= 2; i++) {
            float y = top + (bottom - top) * i / 2;
            c.drawLine(left, y, right, y, gridPaint);
            paint.setColor(textColor);
            paint.setTextAlign(Paint.Align.RIGHT);
            c.drawText(axisLabel(max - (max - min) * i / 2), left - dp(7), y + dp(4), paint);
        }

        boolean showZeroLine = (metric == 1 || metric == 3) && min < 0 && max > 0;
        float baselineY = showZeroLine
                ? bottom - (float) ((0.0 - min) / (max - min)) * (bottom - top)
                : bottom;
        if (showZeroLine) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.argb(95, Color.red(textColor), Color.green(textColor), Color.blue(textColor)));
            c.drawLine(left, baselineY, right, baselineY, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        int n = points.size();
        boolean inBand = false;
        float bandStartX = left;
        for (int i = 0; i < n; i++) {
            TrendPoint p = points.get(i);
            float x = first == last ? (left + right) / 2f : left + (right - left) * (p.time - first) / (last - first);
            if (p.plugged) {
                if (!inBand) {
                    bandStartX = x;
                    inBand = true;
                } else if (i > 0 && !p.connectsTo(points.get(i - 1))) {
                    float prevX = first == last ? (left + right) / 2f
                            : left + (right - left) * (points.get(i - 1).time - first) / (last - first);
                    if (prevX > bandStartX) c.drawRect(bandStartX, top, prevX, bottom, chargeBandPaint);
                    bandStartX = x;
                }
            } else if (inBand) {
                float endX = x;
                if (i > 0 && !p.connectsTo(points.get(i - 1))) {
                    endX = first == last ? (left + right) / 2f
                            : left + (right - left) * (points.get(i - 1).time - first) / (last - first);
                }
                if (endX > bandStartX) c.drawRect(bandStartX, top, endX, bottom, chargeBandPaint);
                inBand = false;
            }
        }
        if (inBand) {
            float endX = first == last ? (left + right) / 2f
                    : left + (right - left) * (points.get(n - 1).time - first) / (last - first);
            if (endX > bandStartX) c.drawRect(bandStartX, top, endX, bottom, chargeBandPaint);
        }

        int seriesColor = metric == 3 ? powerColor
                : metric == 2 ? tempColor : metric == 1 ? currentColor : socColor;
        if (shaderColor != seriesColor || shaderBottom != bottom) {
            shaderColor = seriesColor;
            shaderBottom = bottom;
            int topAlpha = Color.argb(66, Color.red(seriesColor), Color.green(seriesColor), Color.blue(seriesColor));
            areaPaint.setShader(new LinearGradient(0, top, 0, bottom, topAlpha, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        }
        linePaint.setColor(seriesColor);
        paint.setColor(seriesColor);
        float dotRadius = dp(2.1f);
        int step = n < 300 ? 1 : Math.max(1, n / 200);
        linePath.reset();
        fillPath.reset();
        boolean previousValid = false;
        boolean segOpen = false;
        float segStartX = 0, lastValidX = 0, lastValidY = 0;
        for (int i = 0; i < n; i++) {
            TrendPoint p = points.get(i);
            double v = value(p);
            if (!Double.isFinite(v)) {
                if (segOpen) {
                    fillPath.lineTo(lastValidX, baselineY);
                    fillPath.lineTo(segStartX, baselineY);
                    fillPath.close();
                    segOpen = false;
                }
                previousValid = false;
                continue;
            }
            float x = first == last ? (left + right) / 2 : left + (right - left) * (p.time - first) / (last - first);
            float y = bottom - (float) ((v - min) / (max - min)) * (bottom - top);
            boolean connected = previousValid && p.connectsTo(points.get(i - 1));
            if (connected) {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            } else {
                if (segOpen) {
                    fillPath.lineTo(lastValidX, baselineY);
                    fillPath.lineTo(segStartX, baselineY);
                    fillPath.close();
                }
                linePath.moveTo(x, y);
                fillPath.moveTo(x, y);
                segStartX = x;
                segOpen = true;
            }
            if (step == 1 || i % step == 0 || !connected) c.drawCircle(x, y, dotRadius, paint);
            previousValid = true;
            lastValidX = x;
            lastValidY = y;
        }
        if (segOpen) {
            fillPath.lineTo(lastValidX, baselineY);
            fillPath.lineTo(segStartX, baselineY);
            fillPath.close();
        }
        c.drawPath(fillPath, areaPaint);
        c.drawPath(linePath, linePaint);
        if (valid > 0 && selectedIndex < 0) {
            paint.setColor(Color.argb(72, Color.red(seriesColor), Color.green(seriesColor), Color.blue(seriesColor)));
            c.drawCircle(lastValidX, lastValidY, dp(5.5f), paint);
            paint.setColor(seriesColor);
            c.drawCircle(lastValidX, lastValidY, dp(3f), paint);
        }

        if (selectedIndex >= 0 && selectedIndex < n) {
            TrendPoint sel = points.get(selectedIndex);
            double selVal = value(sel);
            if (Double.isFinite(selVal)) {
                float sx = first == last ? (left + right) / 2
                        : left + (right - left) * (sel.time - first) / (last - first);
                float sy = bottom - (float) ((selVal - plotMin) / (plotMax - plotMin)) * (bottom - top);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1.2f));
                paint.setColor(Color.argb(140, Color.red(seriesColor), Color.green(seriesColor), Color.blue(seriesColor)));
                c.drawLine(sx, top, sx, bottom, paint);

                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(72, Color.red(seriesColor), Color.green(seriesColor), Color.blue(seriesColor)));
                c.drawCircle(sx, sy, dp(7.5f), paint);
                paint.setColor(seriesColor);
                c.drawCircle(sx, sy, dp(4f), paint);
                paint.setColor(centerDotColor);
                c.drawCircle(sx, sy, dp(1.8f), paint);

                tempDate.setTime(sel.time);
                SimpleDateFormat readoutClock = (last - first >= 24 * 3_600_000L) ? scrubClock : clock;
                String readout = readoutClock.format(tempDate) + " · " + label(selVal)
                        + (sel.plugged ? " · ⚡" : "");
                paint.setTextSize(dp(11));
                float textW = paint.measureText(readout);
                float pillW = textW + dp(16);
                float pillH = dp(22);
                float pillX = Math.max(left, Math.min(right - pillW, sx - pillW / 2f));
                float pillY = dp(2);
                readoutBox.set(pillX, pillY, pillX + pillW, pillY + pillH);
                paint.setColor(pillFillColor);
                c.drawRoundRect(readoutBox, pillH / 2f, pillH / 2f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1));
                paint.setColor(pillStrokeColor);
                c.drawRoundRect(readoutBox, pillH / 2f, pillH / 2f, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(pillTextColor);
                paint.setTextAlign(Paint.Align.CENTER);
                float textY = readoutBox.centerY() - (paint.descent() + paint.ascent()) / 2f;
                c.drawText(readout, readoutBox.centerX(), textY, paint);
            }
        }

        paint.setColor(textColor);
        paint.setTextAlign(Paint.Align.LEFT);
        SimpleDateFormat formatter = last - first >= 24 * 3_600_000L ? dayClock : clock;
        tempDate.setTime(first);
        c.drawText(formatter.format(tempDate), left, getHeight() - dp(8), paint);
        paint.setTextAlign(Paint.Align.RIGHT);
        tempDate.setTime(last);
        c.drawText(formatter.format(tempDate), right, getHeight() - dp(8), paint);
    }

    private float dp(float n) { return n * density; }
}
