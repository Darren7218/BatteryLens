package com.darren.batterylens;

import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** Sessions tab: health trend chart, filterable journal cards, details dialog, and CSV export. */
final class SessionsPage {
    private final UiKit ui;
    private final MainActivity host;

    HealthChartView chart;
    private LinearLayout chargerCard, chargerList;
    private LinearLayout sessionList;
    private TextView historyValue, sessionSummary;
    private boolean built;

    int sessionFilter;
    int healthWindowDays;
    private List<CalibrationStore.Session> historySnapshot;
    private int historyFilter = -1;
    private float historyDesign = Float.NaN;

    SessionsPage(UiKit ui, MainActivity host) {
        this.ui = ui;
        this.host = host;
    }

    void build(LinearLayout root) {
        built = true;
        root.addView(ui.text(R.string.sessions_title, 24, ui.primary, Typeface.BOLD));
        root.addView(ui.text(R.string.sessions_subtitle, 14, ui.secondary, Typeface.NORMAL), ui.marginTop(6));

        LinearLayout trend = ui.section(root, R.string.section_capacity_trend, R.string.subtitle_capacity_trend);
        int hwIdx = healthWindowDays == 7 ? 0 : healthWindowDays == 30 ? 1 : healthWindowDays == 90 ? 2 : 3;
        LinearLayout hwBar = ui.segmentedBar(
                new int[]{R.string.window_7d, R.string.window_30d, R.string.window_90d, R.string.window_all},
                hwIdx, index -> {
                    healthWindowDays = new int[]{7, 30, 90, 0}[index];
                    List<CalibrationStore.Session> sessions = host.getCachedSessions();
                    if (sessions != null) chart.setData(sessions, CalibrationStore.designCapacity(host), healthWindowDays);
                });
        trend.addView(hwBar, ui.marginTop(12));
        chart = new HealthChartView(host);
        trend.addView(chart, ui.marginTop(8, ui.dp(180)));

        chargerCard = ui.section(root, R.string.section_charger_compare, R.string.subtitle_charger_compare);
        chargerList = new LinearLayout(host);
        chargerList.setOrientation(LinearLayout.VERTICAL);
        chargerCard.addView(chargerList, ui.marginTop(4));
        chargerCard.setVisibility(View.GONE);

        LinearLayout history = ui.section(root, R.string.section_charging_journal, R.string.subtitle_charging_journal);
        sessionSummary = ui.text(R.string.sessions_none_yet, 13, ui.accent, Typeface.BOLD);
        history.addView(sessionSummary, ui.marginTop(12));
        LinearLayout filterBar = ui.segmentedBar(
                new int[]{R.string.filter_all, R.string.filter_eligible, R.string.filter_history},
                sessionFilter, index -> {
                    sessionFilter = index;
                    List<CalibrationStore.Session> sessions = host.getCachedSessions();
                    if (sessions != null) updateHistory(sessions, CalibrationStore.designCapacity(host));
                });
        history.addView(filterBar, ui.marginTop(10));
        historyValue = ui.text(R.string.sessions_none_yet, 14, ui.primary, Typeface.NORMAL);
        historyValue.setLineSpacing(ui.dp(3), 1.1f);
        history.addView(historyValue, ui.marginTop(12));
        sessionList = new LinearLayout(host);
        sessionList.setOrientation(LinearLayout.VERTICAL);
        history.addView(sessionList);

        Button export = ui.filledButton(R.string.btn_export_sessions);
        root.addView(export, ui.marginTop(14));
        export.setOnClickListener(v -> host.exportSessions());

        Button clear = ui.ghostButton(R.string.btn_clear_sessions);
        root.addView(clear, ui.marginTop(10));
        clear.setOnClickListener(v -> ui.dialogBuilder()
                .setTitle(R.string.dialog_clear_sessions_title)
                .setMessage(R.string.dialog_clear_sessions_msg)
                .setNegativeButton(R.string.btn_keep_history, null)
                .setPositiveButton(R.string.btn_clear, (dialog, which) -> CalibrationStore.clearHistoryAsync(host, (changed, note) -> {
                    if (host.isGone()) return;
                    host.onHistoryCleared();
                    historySnapshot = null;
                    host.refreshBattery();
                    BatteryWidgetUpdater.updateAllIfPinnedAsync(host);
                })).show());
    }

    void render(List<CalibrationStore.Session> sessions, float design) {
        if (!built || sessions == null) return;
        updateHistory(sessions, design);
        updateChargerComparison(sessions);
        chart.setData(sessions, design, healthWindowDays);
    }

    private void updateChargerComparison(List<CalibrationStore.Session> sessions) {
        if (chargerCard == null || chargerList == null) return;
        List<SessionStats.SourceSummary> rows = SessionStats.byPowerSource(sessions);
        chargerList.removeAllViews();
        if (rows.isEmpty()) {
            chargerCard.setVisibility(View.GONE);
            return;
        }
        chargerCard.setVisibility(View.VISIBLE);
        for (int i = 0; i < rows.size(); i++) {
            SessionStats.SourceSummary row = rows.get(i);
            StringBuilder extra = new StringBuilder();
            if (Double.isFinite(row.avgPeakPowerW)) {
                extra.append(ui.str(R.string.charger_peak_part_fmt, ui.one.format(row.avgPeakPowerW)));
            }
            if (Double.isFinite(row.maxTempC)) {
                extra.append(ui.str(R.string.charger_temp_part_fmt, ui.one.format(row.maxTempC)));
            }
            if (Double.isFinite(row.avgRatePctPerHour)) {
                extra.append(ui.str(R.string.charger_rate_part_fmt, ui.one.format(row.avgRatePctPerHour)));
            }
            String line = ui.plurals(R.plurals.charger_row_plurals, row.count,
                    host.plugName(row.plugType), row.count, extra.toString());
            TextView tv = ui.textRaw(line, 13, ui.primary, Typeface.NORMAL);
            tv.setFontFeatureSettings("tnum");
            tv.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            tv.setBackground(ui.tileBackground());
            chargerList.addView(tv, ui.marginTop(8));
        }
    }

    private void updateHistory(List<CalibrationStore.Session> sessions, float design) {
        if (historySnapshot == sessions && historyFilter == sessionFilter && historyDesign == design
                && sessionList.getChildCount() > 0) return;
        historySnapshot = sessions;
        historyFilter = sessionFilter;
        historyDesign = design;
        int eligible = 0;
        long duration = 0;
        for (CalibrationStore.Session session : sessions) {
            if (session.used) eligible++;
            duration += session.durationMs();
        }
        sessionSummary.setText(ui.plurals(R.plurals.sessions_summary_plurals, sessions.size(),
                sessions.size(), eligible, ui.formatDuration(duration)));
        sessionList.removeAllViews();
        int shown = 0;
        int tileRipple = ui.tileRipple;
        for (int i = sessions.size() - 1; i >= 0; i--) {
            CalibrationStore.Session s = sessions.get(i);
            if (sessionFilter == 1 && !s.used || sessionFilter == 2 && s.used) continue;
            shown++;
            LinearLayout item = new LinearLayout(host);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
            item.setBackground(ui.rippleDrawable(ui.surface, ui.stroke, 16, tileRipple));

            LinearLayout topRow = new LinearLayout(host);
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            String formattedDate = ui.formatShortDate(s.endTime);
            TextView dateLabel = ui.textRaw(formattedDate, 12, ui.secondary, Typeface.NORMAL);
            topRow.addView(dateLabel, ui.weightedParams(1, 0));
            int badgeColor = s.used ? ui.accent : ui.warning;
            int deltaGain = Math.round((float) s.deltaSoc());
            String badgeLabel = (deltaGain >= 0 ? "+" : "") + deltaGain + "%";
            TextView deltaBadge = ui.textRaw(badgeLabel, 11, badgeColor, Typeface.BOLD);
            deltaBadge.setFontFeatureSettings("tnum");
            deltaBadge.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
            deltaBadge.setBackground(ui.chipDrawable(
                    Color.argb(34, Color.red(badgeColor), Color.green(badgeColor), Color.blue(badgeColor)),
                    Color.argb(90, Color.red(badgeColor), Color.green(badgeColor), Color.blue(badgeColor)), 10));
            topRow.addView(deltaBadge);
            item.addView(topRow);

            TextView headline = ui.textRaw(ui.str(R.string.sessions_headline_fmt,
                    ui.zero.format(s.startSoc), ui.zero.format(s.endSoc), ui.formatDuration(s.durationMs())),
                    17, ui.primary, Typeface.BOLD);
            headline.setFontFeatureSettings("tnum");
            item.addView(headline, ui.marginTop(6));
            String subText;
            if (s.used) {
                if (design > 0f && Double.isFinite(s.fccMah)) {
                    double healthPct = 100.0 * s.fccMah / design;
                    subText = ui.str(R.string.sessions_eligible_health_fmt,
                            ui.one.format(healthPct), ui.zero.format(s.fccMah));
                } else {
                    subText = ui.str(R.string.sessions_eligible_fmt, ui.zero.format(s.fccMah));
                }
            } else {
                subText = ui.str(R.string.sessions_history_fmt, s.reason.split(" • ")[0]);
            }
            item.addView(ui.textRaw(subText, 13, badgeColor, s.used ? Typeface.BOLD : Typeface.NORMAL), ui.marginTop(5));
            item.setFocusable(true);
            item.setClickable(true);
            item.setContentDescription(ui.plurals(R.plurals.sessions_a11y_plurals, Math.abs(deltaGain),
                    formattedDate, deltaGain,
                    s.used ? ui.str(R.string.sessions_a11y_eligible) : ui.str(R.string.sessions_a11y_history)));
            item.setOnClickListener(v -> showSession(s));
            sessionList.addView(item, ui.marginTop(10));
        }
        historyValue.setVisibility(shown == 0 ? View.VISIBLE : View.GONE);
        historyValue.setText(sessions.isEmpty() ? R.string.sessions_empty_msg : R.string.sessions_filter_empty);
    }

    private void showSession(CalibrationStore.Session s) {
        double charged = s.endUah > s.startUah && s.startUah > 0 ? (s.endUah - s.startUah) / 1000.0 : Double.NaN;
        double energyWh = Double.isFinite(charged) && s.startVoltageMv > 0 && s.endVoltageMv > 0
                ? charged * (s.startVoltageMv + s.endVoltageMv) / 2_000_000.0 : Double.NaN;
        String unavail = ui.str(R.string.unavailable_label);
        String detail = ui.str(R.string.session_detail_body_fmt,
                ui.formatShortDate(s.startTime), ui.formatShortDate(s.endTime),
                ui.one.format(s.startSoc), ui.one.format(s.endSoc),
                ui.formatDuration(s.durationMs()),
                Double.isFinite(charged) ? ui.str(R.string.fmt_mah, ui.zero.format(charged)) : unavail,
                Double.isFinite(charged) && s.durationMs() >= 60_000
                        ? ui.str(R.string.fmt_ma, ui.zero.format(charged * 3_600_000 / s.durationMs())) : unavail,
                Double.isFinite(energyWh) ? ui.str(R.string.fmt_wh, ui.one.format(energyWh)) : unavail,
                Double.isFinite(s.peakPowerW) ? ui.str(R.string.fmt_watts, ui.one.format(s.peakPowerW)) : unavail,
                host.plugName(s.plugType),
                s.hotspotMarked ? ui.str(R.string.session_detail_yes) : ui.str(R.string.session_detail_no),
                Double.isFinite(s.fccMah) ? ui.str(R.string.fmt_mah, ui.zero.format(s.fccMah)) : unavail,
                Double.isFinite(s.endpointFccMah) ? ui.str(R.string.fmt_mah, ui.zero.format(s.endpointFccMah)) : unavail,
                Double.isFinite(s.fitSpread)
                        ? ui.plurals(R.plurals.session_detail_spread_plurals, s.fitPairs, ui.one.format(s.fitSpread * 100), s.fitPairs)
                        : unavail,
                s.reversals,
                ui.formatDuration(s.pausedMs),
                Double.isFinite(s.minTemp) && Double.isFinite(s.maxTemp)
                        ? ui.str(R.string.session_detail_temp_fmt, ui.one.format(s.minTemp), ui.one.format(s.maxTemp))
                        : unavail,
                s.samples, s.source,
                s.used ? ui.str(R.string.session_detail_eligible) : ui.str(R.string.session_detail_excluded),
                s.reason);
        ui.dialogBuilder().setTitle(R.string.dialog_session_title)
                .setMessage(detail)
                .setNegativeButton(R.string.btn_delete_session, (dialog, which) -> confirmDeleteSession(s))
                .setPositiveButton(R.string.done_label, null).show();
    }

    private void confirmDeleteSession(CalibrationStore.Session s) {
        ui.dialogBuilder()
                .setTitle(R.string.dialog_delete_session_title)
                .setMessage(R.string.dialog_delete_session_msg)
                .setNegativeButton(R.string.btn_keep, null)
                .setPositiveButton(R.string.btn_delete, (d, w) -> CalibrationStore.deleteSessionAsync(host, s, (deleted, note) -> {
                    if (host.isGone()) return;
                    host.toast(note);
                    if (deleted) {
                        host.onHistoryCleared();
                        historySnapshot = null;
                        host.resetOverviewInsights();
                        host.refreshBattery();
                        BatteryWidgetUpdater.updateAllIfPinnedAsync(host);
                    }
                })).show();
    }

    void releaseMemory() {
        if (chart != null) chart.releaseMemory();
        if (chargerList != null) chargerList.removeAllViews();
        if (sessionList != null) sessionList.removeAllViews();
        historySnapshot = null;
    }
}
