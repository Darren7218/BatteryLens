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
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

final class HealthChartView extends View {
    private static final int MAX_POINTS = 12;
    private static final double[] GUIDES = {80, 90, 100};
    private static final String[] GUIDE_LABELS = {"80%", "90%", "100%"};

    private final int accentColor;
    private final int pillFillColor;
    private final int pillStrokeColor;
    private final int pillTextColor;
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint area = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bandPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint point = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerDot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();
    private final Path bandPath = new Path();
    private final RectF readoutBox = new RectF();
    private final SimpleDateFormat dayFormat = new SimpleDateFormat("MMM d", Locale.getDefault());
    private final Date tempDate = new Date();
    private final float density;
    private final List<Double> health = new ArrayList<>(MAX_POINTS);
    private final List<Double> fccValues = new ArrayList<>(MAX_POINTS);
    private final List<Long> endTimes = new ArrayList<>(MAX_POINTS);
    private BatteryHealthAnalysis.HealthProjection projection;
    private List<CalibrationStore.Session> lastSessions;
    private float lastDesign = Float.NaN;
    private int lastDays = -1;
    private float cachedPlotBottom = -1f;
    private int selectedIndex = -1;
    private float plotLeft, plotWidth;

    HealthChartView(Context context) {
        super(context);
        boolean light = UiKit.isLightTheme(context);
        accentColor = light ? Color.rgb(11, 138, 114) : Color.rgb(109, 235, 209);
        pillFillColor = light ? Color.WHITE : Color.rgb(13, 27, 34);
        pillStrokeColor = light ? Color.rgb(158, 197, 206) : Color.rgb(52, 92, 102);
        pillTextColor = light ? Color.rgb(15, 32, 39) : Color.rgb(244, 247, 252);

        density = context.getResources().getDisplayMetrics().density;
        grid.setColor(light ? Color.rgb(207, 221, 227) : Color.rgb(46, 68, 78));
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(dp(1));
        grid.setPathEffect(new DashPathEffect(new float[]{dp(4), dp(4)}, 0));
        line.setColor(accentColor);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(dp(2.5f));
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        area.setStyle(Paint.Style.FILL);
        bandPaint.setStyle(Paint.Style.FILL);
        bandPaint.setColor(Color.argb(light ? 26 : 34, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));
        point.setColor(accentColor);
        centerDot.setColor(light ? Color.WHITE : Color.rgb(18, 35, 43));
        label.setColor(light ? Color.rgb(74, 98, 108) : Color.rgb(167, 189, 197));
        label.setTextSize(dp(11));
        label.setFontFeatureSettings("tnum");
        setMinimumHeight((int) dp(170));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    /** Returns the session dot index closest horizontally to touchX, or -1 if empty. */
    static int findNearestPointIndex(int count, float left, float plotW, float touchX) {
        if (count <= 0) return -1;
        if (count == 1 || plotW <= 0f) return 0;
        int idx = Math.round((touchX - left) * (count - 1) / plotW);
        return Math.max(0, Math.min(count - 1, idx));
    }

    void setData(List<CalibrationStore.Session> sessions, float designMah) {
        setData(sessions, designMah, 0);
    }

    void setData(List<CalibrationStore.Session> sessions, float designMah, int days) {
        if (lastSessions == sessions && lastDesign == designMah && lastDays == days) return;
        lastSessions = sessions;
        lastDesign = designMah;
        lastDays = days;
        selectedIndex = -1;
        health.clear();
        fccValues.clear();
        endTimes.clear();
        long cutoff = days <= 0 ? Long.MIN_VALUE : System.currentTimeMillis() - days * 86_400_000L;
        if (designMah > 0 && sessions != null) {
            for (int i = sessions.size() - 1; i >= 0 && health.size() < MAX_POINTS; i--) {
                CalibrationStore.Session s = sessions.get(i);
                if (s.used && s.fccMah > 0 && s.endTime >= cutoff) {
                    health.add(100.0 * s.fccMah / designMah);
                    fccValues.add(s.fccMah);
                    endTimes.add(s.endTime);
                }
            }
            // Reverse in-place so chart plots oldest -> newest left-to-right.
            reverseDoubles(health);
            reverseDoubles(fccValues);
            for (int l = 0, r = endTimes.size() - 1; l < r; l++, r--) {
                Long tmp = endTimes.get(l);
                endTimes.set(l, endTimes.get(r));
                endTimes.set(r, tmp);
            }
        }
        if (health.isEmpty()) {
            projection = null;
            setContentDescription("No eligible sessions to chart");
        } else {
            projection = BatteryHealthAnalysis.projectHealth(sessions, designMah);
            double firstPct = health.get(0);
            double latestPct = health.get(health.size() - 1);
            String projNote = projection != null && Double.isFinite(projection.monthsTo80)
                    ? String.format(Locale.getDefault(), " Projected 80 percent in about %.0f months.", projection.monthsTo80)
                    : "";
            setContentDescription(String.format(Locale.getDefault(),
                    "Capacity trend chart, %d eligible sessions from %.1f percent to %.1f percent.%s",
                    health.size(), firstPct, latestPct, projNote));
        }
        invalidate();
    }

    private static void reverseDoubles(List<Double> list) {
        for (int l = 0, r = list.size() - 1; l < r; l++, r--) {
            Double tmp = list.get(l);
            list.set(l, list.get(r));
            list.set(r, tmp);
        }
    }

    void releaseMemory() {
        lastSessions = null;
        projection = null;
        health.clear();
        fccValues.clear();
        endTimes.clear();
        selectedIndex = -1;
        linePath.reset();
        fillPath.reset();
        bandPath.reset();
        area.setShader(null);
        cachedPlotBottom = -1f;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (health.isEmpty() || plotWidth <= 0f) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            ViewParent parent = getParent();
            if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
            int idx = findNearestPointIndex(health.size(), plotLeft, plotWidth, event.getX());
            if (idx != selectedIndex) {
                selectedIndex = idx;
                invalidate();
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            ViewParent parent = getParent();
            if (parent != null) parent.requestDisallowInterceptTouchEvent(false);
            if (action == MotionEvent.ACTION_UP) performClick();
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth();
        float h = getHeight();
        float left = dp(34), right = dp(12), top = dp(14), bottom = dp(26);
        float plotW = Math.max(1, w - left - right);
        float plotH = Math.max(1, h - top - bottom);
        plotLeft = left;
        plotWidth = plotW;

        if (health.isEmpty()) {
            label.setTextAlign(Paint.Align.CENTER);
            c.drawText(getContext().getString(R.string.chart_complete_session), w / 2f, h / 2f, label);
            label.setTextAlign(Paint.Align.LEFT);
            return;
        }

        double min = 75, max = 105;
        for (int i = 0; i < health.size(); i++) {
            double v = health.get(i);
            min = Math.min(min, v - 4);
            max = Math.max(max, v + 4);
        }
        min = Math.floor(min / 5.0) * 5.0;
        max = Math.ceil(max / 5.0) * 5.0;
        if (max - min < 20) max = min + 20;

        float bottomEdge = h - bottom;
        if (cachedPlotBottom != bottomEdge) {
            cachedPlotBottom = bottomEdge;
            area.setShader(new LinearGradient(0, top, 0, bottomEdge,
                    Color.argb(58, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                    Color.TRANSPARENT, Shader.TileMode.CLAMP));
        }

        for (int i = 0; i < GUIDES.length; i++) {
            double g = GUIDES[i];
            if (g < min || g > max) continue;
            float y = yFor(g, min, max, top, plotH);
            c.drawLine(left, y, w - right, y, grid);
            label.setTextAlign(Paint.Align.RIGHT);
            c.drawText(GUIDE_LABELS[i], left - dp(5), y + dp(4), label);
        }

        if (health.size() >= 3 && projection != null) {
            bandPath.reset();
            for (int i = 0; i < health.size(); i++) {
                float x = left + plotW * i / (health.size() - 1f);
                double hi = projection.predictedAt(endTimes.get(i)) + projection.bandStdPct;
                float yHi = yFor(hi, min, max, top, plotH);
                if (i == 0) bandPath.moveTo(x, yHi);
                else bandPath.lineTo(x, yHi);
            }
            for (int i = health.size() - 1; i >= 0; i--) {
                float x = left + plotW * i / (health.size() - 1f);
                double lo = projection.predictedAt(endTimes.get(i)) - projection.bandStdPct;
                bandPath.lineTo(x, yFor(lo, min, max, top, plotH));
            }
            bandPath.close();
            c.drawPath(bandPath, bandPaint);
        }
        linePath.reset();
        fillPath.reset();
        float firstX = 0, lastX = 0;
        for (int i = 0; i < health.size(); i++) {
            float x = health.size() == 1 ? left + plotW / 2f : left + plotW * i / (health.size() - 1f);
            float y = yFor(health.get(i), min, max, top, plotH);
            if (i == 0) {
                firstX = x;
                linePath.moveTo(x, y);
                fillPath.moveTo(x, y);
            } else {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
            lastX = x;
        }
        if (health.size() >= 2) {
            fillPath.lineTo(lastX, bottomEdge);
            fillPath.lineTo(firstX, bottomEdge);
            fillPath.close();
            c.drawPath(fillPath, area);
            c.drawPath(linePath, line);
        }
        float radius = dp(4f);
        float innerRadius = dp(2f);
        int highlightIdx = selectedIndex >= 0 && selectedIndex < health.size() ? selectedIndex : health.size() - 1;
        for (int i = 0; i < health.size(); i++) {
            float x = health.size() == 1 ? left + plotW / 2f : left + plotW * i / (health.size() - 1f);
            float y = yFor(health.get(i), min, max, top, plotH);
            if (i == highlightIdx) {
                point.setColor(Color.argb(64, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));
                c.drawCircle(x, y, dp(7.5f), point);
                point.setColor(accentColor);
                c.drawCircle(x, y, radius, point);
                if (selectedIndex >= 0) {
                    point.setColor(centerDot.getColor());
                    c.drawCircle(x, y, innerRadius, point);
                }
            } else {
                point.setColor(accentColor);
                c.drawCircle(x, y, radius, point);
                c.drawCircle(x, y, innerRadius, centerDot);
            }
        }
        if (selectedIndex >= 0 && selectedIndex < health.size()) {
            float sx = health.size() == 1 ? left + plotW / 2f : left + plotW * selectedIndex / (health.size() - 1f);
            tempDate.setTime(endTimes.get(selectedIndex));
            String readout = String.format(Locale.getDefault(), "%s · %.1f%% · %.0f mAh",
                    dayFormat.format(tempDate), health.get(selectedIndex), fccValues.get(selectedIndex));
            float pillW = label.measureText(readout) + dp(16);
            float pillH = dp(22);
            float pillX = Math.max(left, Math.min(w - right - pillW, sx - pillW / 2f));
            float pillY = dp(2);
            readoutBox.set(pillX, pillY, pillX + pillW, pillY + pillH);
            point.setStyle(Paint.Style.FILL);
            point.setColor(pillFillColor);
            c.drawRoundRect(readoutBox, pillH / 2f, pillH / 2f, point);
            point.setStyle(Paint.Style.STROKE);
            point.setStrokeWidth(dp(1));
            point.setColor(pillStrokeColor);
            c.drawRoundRect(readoutBox, pillH / 2f, pillH / 2f, point);
            point.setStyle(Paint.Style.FILL);
            label.setColor(pillTextColor);
            label.setTextAlign(Paint.Align.CENTER);
            float ty = readoutBox.centerY() - (label.descent() + label.ascent()) / 2f;
            c.drawText(readout, readoutBox.centerX(), ty, label);
            label.setColor(grid.getColor()); // restored cleanly below via fresh color
        }
        label.setColor(UiKit.isLightTheme(getContext()) ? Color.rgb(74, 98, 108) : Color.rgb(167, 189, 197));
        label.setTextAlign(Paint.Align.LEFT);
        c.drawText(getContext().getString(R.string.chart_older), left, h - dp(5), label);
        label.setTextAlign(Paint.Align.RIGHT);
        c.drawText(getContext().getString(R.string.chart_newer), w - right, h - dp(5), label);
        label.setTextAlign(Paint.Align.LEFT);
    }

    private float yFor(double value, double min, double max, float top, float plotH) {
        double clamped = Math.max(min, Math.min(max, value));
        return top + (float) ((max - clamped) / (max - min)) * plotH;
    }

    private float dp(float v) {
        return v * density;
    }
}
