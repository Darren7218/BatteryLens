package com.darren.batterylens;

import android.graphics.Typeface;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** Trends tab: live telemetry charts, drain summary, CSV export, and history cleanup. */
final class TrendsPage {
    private final UiKit ui;
    private final MainActivity host;

    LiveChartView liveChart;
    private TextView trendSummary;
    private boolean built;

    int trendMetric;
    int trendHours = 6;
    private long lastTrendRevision = Long.MIN_VALUE;
    private long lastTrendRefresh;
    private int lastTrendHours = -1;
    private int lastTrendMetric = -1;
    private boolean trendsLoading;

    TrendsPage(UiKit ui, MainActivity host) {
        this.ui = ui;
        this.host = host;
    }

    void build(LinearLayout root) {
        built = true;
        root.addView(ui.text(R.string.trends_title, 24, ui.primary, Typeface.BOLD));
        root.addView(ui.text(R.string.trends_subtitle, 14, ui.secondary, Typeface.NORMAL), ui.marginTop(6));
        LinearLayout plot = ui.section(root, R.string.section_live_history, R.string.subtitle_live_history);

        LinearLayout metricBar = ui.segmentedBar(
                new int[]{R.string.metric_level, R.string.metric_current, R.string.metric_temp, R.string.metric_power},
                trendMetric, index -> {
                    trendMetric = index;
                    refresh();
                });
        plot.addView(metricBar, ui.marginTop(12));

        int windowIdx = trendHours == 1 ? 0 : trendHours == 6 ? 1 : trendHours == 24 ? 2 : 3;
        LinearLayout windowBar = ui.segmentedBar(
                new int[]{R.string.window_1h, R.string.window_6h, R.string.window_24h, R.string.window_7d},
                windowIdx, index -> {
                    trendHours = new int[]{1, 6, 24, 168}[index];
                    refresh();
                });
        plot.addView(windowBar, ui.marginTop(8));

        liveChart = new LiveChartView(host);
        plot.addView(liveChart, ui.marginTop(8, ui.dp(220)));
        trendSummary = ui.text(R.string.trends_waiting, 14, ui.primary, Typeface.NORMAL);
        trendSummary.setLineSpacing(ui.dp(4), 1f);
        plot.addView(trendSummary, ui.marginTop(10));

        LinearLayout meaning = ui.section(root, R.string.section_reading_chart, R.string.subtitle_reading_chart);
        meaning.addView(ui.text(R.string.trends_drain_caveat, 13, ui.secondary, Typeface.NORMAL), ui.marginTop(10));

        Button export = ui.filledButton(R.string.btn_export_trends);
        root.addView(export, ui.marginTop(14));
        export.setOnClickListener(v -> host.exportTrends());

        Button clear = ui.ghostButton(R.string.btn_clear_trends);
        root.addView(clear, ui.marginTop(10));
        clear.setOnClickListener(v -> ui.dialogBuilder()
                .setTitle(R.string.dialog_clear_trends_title)
                .setMessage(R.string.dialog_clear_trends_msg)
                .setNegativeButton(R.string.btn_keep, null)
                .setPositiveButton(R.string.btn_clear, (d, i) -> TrendStore.clear(host, success -> {
                    if (host.isGone()) return;
                    if (success) {
                        host.resetOverviewInsights();
                        lastTrendRevision = Long.MIN_VALUE;
                        refresh();
                        host.refreshBattery();
                    } else {
                        host.toastRes(R.string.toast_clear_failed);
                    }
                })).show());
    }

    void refresh() {
        if (!built || host.getSelectedPage() != 1 || trendsLoading) return;
        long revision = TrendStore.revision();
        long now = System.currentTimeMillis();
        if (revision == lastTrendRevision && trendHours == lastTrendHours && trendMetric == lastTrendMetric
                && now >= lastTrendRefresh && now - lastTrendRefresh < 60_000L) return;
        trendsLoading = true;
        final int requestedHours = trendHours;
        final int requestedMetric = trendMetric;
        TrendStore.requestPoints(host, requestedHours * 3_600_000L, (points, loadedRevision) -> {
            trendsLoading = false;
            if (host.isGone() || !built) return;
            if (trendHours != requestedHours || trendMetric != requestedMetric) {
                refresh();
                return;
            }
            lastTrendRevision = loadedRevision;
            lastTrendHours = requestedHours;
            lastTrendMetric = requestedMetric;
            lastTrendRefresh = System.currentTimeMillis();
            render(points);
        });
    }

    private void render(List<TrendPoint> points) {
        liveChart.setData(points, trendMetric);
        if (points.isEmpty()) {
            trendSummary.setText(R.string.trends_empty);
            return;
        }
        TrendAnalysis stats = new TrendAnalysis(points);
        String tempRange = Double.isFinite(stats.minTemp)
                ? (Double.isFinite(stats.avgTemp)
                        ? ui.str(R.string.trends_temp_range_avg_fmt,
                                ui.one.format(stats.minTemp), ui.one.format(stats.maxTemp), ui.one.format(stats.avgTemp))
                        : ui.str(R.string.trends_temp_range_fmt, ui.one.format(stats.minTemp), ui.one.format(stats.maxTemp)))
                : ui.str(R.string.unavailable_label);
        String drainText = Double.isFinite(stats.drainPerHour)
                ? ui.str(R.string.trends_drain_fmt, ui.one.format(stats.drainPerHour))
                : ui.str(R.string.runtime_collecting_unplugged);
        String chargingPart = stats.chargingMs >= 60_000L
                ? (Double.isFinite(stats.peakChargeW)
                        ? ui.str(R.string.trends_charging_peak_part_fmt,
                                ui.formatDuration(stats.chargingMs), ui.one.format(stats.peakChargeW))
                        : ui.str(R.string.trends_charging_part_fmt, ui.formatDuration(stats.chargingMs)))
                : (Double.isFinite(stats.peakChargeW)
                        ? ui.str(R.string.trends_peak_only_part_fmt, ui.one.format(stats.peakChargeW))
                        : "");
        trendSummary.setText(ui.plurals(R.plurals.trends_summary_plurals, stats.count,
                stats.count, ui.formatDuration(stats.observedMs), tempRange, drainText,
                ui.formatShortDate(points.get(points.size() - 1).time), chargingPart));
    }

    void releaseMemory() {
        if (liveChart != null) liveChart.releaseMemory();
        lastTrendRevision = Long.MIN_VALUE;
    }
}
