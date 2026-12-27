package com.darren.batterylens;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Sessions tab: health chart with confidence band, wear/stress, chargers, gaming, report cards. */
final class SessionsPage {
    private final UiKit ui;
    private final MainActivity host;

    HealthChartView chart;
    private TextView projectionNote;
    private TextView wearSummary;
    private LinearLayout chargerCard, chargerList;
    private LinearLayout gamingCard, gamingSummaryWrap;
    private TextView gamingHeatText;
    private LinearLayout gamingList;
    private LinearLayout sessionList;
    private TextView historyValue, sessionSummary;
    private boolean built;

    int sessionFilter;
    int healthWindowDays;
    private List<CalibrationStore.Session> historySnapshot;
    private Map<String, ChargerProfiles.Profile> chargerMap = Collections.emptyMap();
    private int historyFilter = -1;
    private float historyDesign = Float.NaN;
    private long lastExtraLoadMs;
    private boolean extraLoading;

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
                    if (sessions != null) {
                        chart.setData(sessions, CalibrationStore.designCapacity(host), healthWindowDays);
                        updateProjectionNote(sessions, CalibrationStore.designCapacity(host));
                    }
                });
        trend.addView(hwBar, ui.marginTop(12));
        chart = new HealthChartView(host);
        trend.addView(chart, ui.marginTop(8, ui.dp(180)));
        projectionNote = ui.textRaw("", 12, ui.secondary, Typeface.NORMAL);
        projectionNote.setVisibility(View.GONE);
        trend.addView(projectionNote, ui.marginTop(6));

        LinearLayout wearCard = ui.section(root, R.string.section_wear_stress, R.string.subtitle_wear_stress);
        wearSummary = ui.text(R.string.collecting_label, 13, ui.primary, Typeface.NORMAL);
        wearSummary.setLineSpacing(ui.dp(3), 1.1f);
        wearCard.addView(wearSummary, ui.marginTop(10));

        chargerCard = ui.section(root, R.string.section_charger_compare, R.string.subtitle_charger_compare);
        chargerList = new LinearLayout(host);
        chargerList.setOrientation(LinearLayout.VERTICAL);
        chargerCard.addView(chargerList, ui.marginTop(4));
        chargerCard.setVisibility(View.GONE);

        gamingCard = ui.section(root, R.string.section_gaming_bypass, R.string.subtitle_gaming_bypass);
        gamingSummaryWrap = new LinearLayout(host);
        gamingSummaryWrap.setOrientation(LinearLayout.VERTICAL);
        gamingHeatText = ui.textRaw("", 13, ui.accentBlue, Typeface.BOLD);
        gamingSummaryWrap.addView(gamingHeatText, ui.marginTop(8));
        gamingCard.addView(gamingSummaryWrap);
        gamingList = new LinearLayout(host);
        gamingList.setOrientation(LinearLayout.VERTICAL);
        gamingCard.addView(gamingList, ui.marginTop(4));
        gamingCard.setVisibility(View.GONE);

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

        Button exportFull = ui.ghostButton(R.string.btn_export_full_csv);
        root.addView(exportFull, ui.marginTop(10));
        exportFull.setOnClickListener(v -> host.exportFullCsv());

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
        chart.setData(sessions, design, healthWindowDays);
        updateProjectionNote(sessions, design);
        refreshExtrasIfNeeded();
    }

    private void updateProjectionNote(List<CalibrationStore.Session> sessions, float design) {
        if (projectionNote == null) return;
        BatteryHealthAnalysis.HealthProjection proj = BatteryHealthAnalysis.projectHealth(sessions, design);
        if (proj == null) {
            projectionNote.setVisibility(View.GONE);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(ui.str(R.string.health_span_fmt, proj.sessionCount, proj.spanDays, ui.one.format(proj.bandStdPct)));
        if (Double.isFinite(proj.monthsTo80)) {
            sb.append(ui.str(R.string.health_proj_80_fmt, ui.zero.format(proj.monthsTo80)));
        }
        projectionNote.setText(sb.toString());
        projectionNote.setVisibility(View.VISIBLE);
    }

    private void refreshExtrasIfNeeded() {
        long now = System.currentTimeMillis();
        if (extraLoading || (now - lastExtraLoadMs < 15_000L && lastExtraLoadMs > 0L)) return;
        extraLoading = true;
        lastExtraLoadMs = now;

        CalibrationStore.requestChargerProfilesAsync(host, (ranked, map) -> {
            if (host.isGone() || !built) return;
            chargerMap = map;
            renderChargers(ranked);
        });
        TrendStore.requestGamingSessions(host, gaming -> {
            if (host.isGone() || !built) return;
            renderGamingSessions(gaming);
        });
        TrendStore.requestStressAndResistance(host, (stress, resistance) -> {
            extraLoading = false;
            if (host.isGone() || !built) return;
            renderWearAndStress(stress, resistance);
        });
    }

    private void renderWearAndStress(
            List<BatteryHealthAnalysis.DailyStress> stress,
            List<BatteryHealthAnalysis.ResistanceSample> resistance) {
        if (wearSummary == null) return;
        double medianOhm = BatteryHealthAnalysis.medianOhm(resistance);
        String resLine = Double.isFinite(medianOhm)
                ? ui.str(R.string.wear_resistance_fmt, ui.zero.format(medianOhm * 1000.0), resistance.size())
                : ui.str(R.string.wear_resistance_collecting);
        String stressLine;
        if (stress != null && !stress.isEmpty()) {
            BatteryHealthAnalysis.DailyStress latest = stress.get(stress.size() - 1);
            int sum = 0;
            for (BatteryHealthAnalysis.DailyStress d : stress) sum += d.score;
            int avg = Math.round((float) sum / stress.size());
            stressLine = ui.str(R.string.wear_stress_summary_fmt,
                    latest.score, BatteryHealthAnalysis.stressLabel(latest.score), avg, stress.size());
        } else {
            stressLine = ui.str(R.string.wear_stress_collecting);
        }
        wearSummary.setText(resLine + "\n" + stressLine);
    }

    private void renderChargers(List<ChargerProfiles.Profile> ranked) {
        if (chargerCard == null || chargerList == null) return;
        chargerList.removeAllViews();
        if (ranked == null || ranked.isEmpty()) {
            chargerCard.setVisibility(View.GONE);
            return;
        }
        chargerCard.setVisibility(View.VISIBLE);
        for (int i = 0; i < ranked.size(); i++) {
            final ChargerProfiles.Profile p = ranked.get(i);
            String title = ChargerProfiles.displayName(p, host.plugName(p.plugType));
            StringBuilder extra = new StringBuilder();
            if (Double.isFinite(p.avgPeakPowerW)) {
                extra.append(ui.str(R.string.charger_peak_part_fmt, ui.one.format(p.avgPeakPowerW)));
            }
            if (Double.isFinite(p.negotiatedMaxW) && p.negotiatedMaxW > 0) {
                extra.append(ui.str(R.string.charger_max_part_fmt, ui.zero.format(p.negotiatedMaxW)));
            }
            if (Double.isFinite(p.maxTempC)) {
                extra.append(ui.str(R.string.charger_temp_part_fmt, ui.one.format(p.maxTempC)));
            }
            if (p.isUnderperforming()) {
                extra.append(ui.str(R.string.charger_underperforming_suffix));
            }
            String line = ui.plurals(R.plurals.charger_row_plurals, Math.max(1, p.sessionCount),
                    title, p.sessionCount, extra.toString());
            TextView tv = ui.textRaw(line, 13, p.isUnderperforming() ? ui.warning : ui.primary, Typeface.NORMAL);
            tv.setFontFeatureSettings("tnum");
            tv.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            tv.setBackground(ui.rippleDrawable(ui.surface, ui.stroke, 14, ui.tileRipple));
            tv.setClickable(true);
            tv.setFocusable(true);
            tv.setOnClickListener(v -> promptRenameCharger(p));
            chargerList.addView(tv, ui.marginTop(8));
        }
    }

    private void promptRenameCharger(ChargerProfiles.Profile p) {
        EditText input = new EditText(host);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setText(p.customName);
        input.setHint(R.string.hint_charger_name);
        input.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12));
        ui.dialogBuilder()
                .setTitle(R.string.dialog_rename_charger_title)
                .setView(input)
                .setNegativeButton(R.string.cancel_label, null)
                .setPositiveButton(R.string.save_label, (d, w) -> {
                    String name = input.getText().toString().trim();
                    CalibrationStore.renameChargerProfileAsync(host, p, name, () -> {
                        if (!host.isGone()) {
                            lastExtraLoadMs = 0L;
                            refreshExtrasIfNeeded();
                        }
                    });
                }).show();
    }

    private void renderGamingSessions(List<GamingSessionTracker.GamingSession> list) {
        if (gamingCard == null || gamingList == null) return;
        gamingList.removeAllViews();
        if (list == null || list.isEmpty()) {
            gamingCard.setVisibility(View.GONE);
            return;
        }
        gamingCard.setVisibility(View.VISIBLE);
        GamingSessionTracker.HeatComparison cmp = GamingSessionTracker.compareBypassHeat(list);
        if (cmp.hasComparison()) {
            gamingHeatText.setVisibility(View.VISIBLE);
            gamingHeatText.setText(ui.str(R.string.gaming_heat_compare_fmt,
                    ui.one.format(cmp.savedPeakTempC),
                    ui.one.format(cmp.bypassPeakTempC),
                    ui.one.format(cmp.normalPeakTempC)));
        } else {
            gamingHeatText.setVisibility(View.VISIBLE);
            gamingHeatText.setText(R.string.gaming_heat_need_both);
        }
        int limit = Math.min(8, list.size());
        for (int i = 0; i < limit; i++) {
            GamingSessionTracker.GamingSession g = list.get(i);
            String tempStr = Double.isFinite(g.peakTempC)
                    ? ui.str(R.string.fmt_watts_temp_plain_fmt, ui.one.format(g.peakTempC)) : "—";
            String line = ui.str(R.string.gaming_row_fmt,
                    ui.formatShortDate(g.endTime),
                    ui.formatDuration(g.durationMs),
                    Math.round(g.bypassPct()),
                    tempStr);
            TextView tv = ui.textRaw(line, 13, g.isBypassDominant() ? ui.accentBlue : ui.primary, Typeface.NORMAL);
            tv.setFontFeatureSettings("tnum");
            tv.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            tv.setBackground(ui.tileBackground());
            gamingList.addView(tv, ui.marginTop(8));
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
        ChargerProfiles.Profile cp = s.chargerKey != null ? chargerMap.get(s.chargerKey) : null;
        String chargerLabel = cp != null
                ? ChargerProfiles.displayName(cp, host.plugName(s.plugType))
                : host.plugName(s.plugType);
        String splits = ChargeReportCard.formatSplitLabel(s, ui);
        String detail = ui.str(R.string.session_report_card_body_fmt,
                ui.formatShortDate(s.startTime), ui.formatShortDate(s.endTime),
                ui.one.format(s.startSoc), ui.one.format(s.endSoc),
                ui.formatDuration(s.durationMs()),
                splits,
                Double.isFinite(s.avgPowerW) ? ui.str(R.string.fmt_watts, ui.one.format(s.avgPowerW)) : unavail,
                Double.isFinite(s.peakPowerW) ? ui.str(R.string.fmt_watts, ui.one.format(s.peakPowerW)) : unavail,
                s.fastChargeMs >= 60_000L ? ui.formatDuration(s.fastChargeMs) : "0m",
                s.bypassChargeMs >= 60_000L ? ui.formatDuration(s.bypassChargeMs) : "0m",
                chargerLabel,
                Double.isFinite(charged) ? ui.str(R.string.fmt_mah, ui.zero.format(charged)) : unavail,
                Double.isFinite(energyWh) ? ui.str(R.string.fmt_wh, ui.one.format(energyWh)) : unavail,
                Double.isFinite(s.fccMah) ? ui.str(R.string.fmt_mah, ui.zero.format(s.fccMah)) : unavail,
                Double.isFinite(s.minTemp) && Double.isFinite(s.maxTemp)
                        ? ui.str(R.string.session_detail_temp_fmt, ui.one.format(s.minTemp), ui.one.format(s.maxTemp))
                        : unavail,
                s.samples, s.source,
                s.used ? ui.str(R.string.session_detail_eligible) : ui.str(R.string.session_detail_excluded),
                s.reason);
        ui.dialogBuilder().setTitle(R.string.dialog_report_card_title)
                .setMessage(detail)
                .setNeutralButton(R.string.btn_share_report, (dialog, which) -> host.shareReportCard(s, chargerLabel))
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
                        lastExtraLoadMs = 0L;
                        host.resetOverviewInsights();
                        host.refreshBattery();
                        BatteryWidgetUpdater.updateAllIfPinnedAsync(host);
                    }
                })).show();
    }

    void releaseMemory() {
        if (chart != null) chart.releaseMemory();
        if (chargerList != null) chargerList.removeAllViews();
        if (gamingList != null) gamingList.removeAllViews();
        if (sessionList != null) sessionList.removeAllViews();
        historySnapshot = null;
        lastExtraLoadMs = 0L;
    }
}
