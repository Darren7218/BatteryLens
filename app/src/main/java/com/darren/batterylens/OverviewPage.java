package com.darren.batterylens;

import android.content.Context;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/** Overview tab: live telemetry, checked battery health, monitor status, cycles, ETA, and insights. */
final class OverviewPage {
    private final UiKit ui;
    private final MainActivity host;

    private BatteryGaugeView gauge;
    private ProgressBar progress;
    private Switch autoSwitch;
    private Button manualButton;
    private TextView healthValue, healthSource, confidenceValue, capacityValue, baselineSummary;
    private TextView autoStatus, powerValue, chargeInfo, runtimeValue;
    private TextView currentValue, voltageValue;
    private TextView screenDrainValue, idleDrainValue, dailyStress;
    private TextView measuredDegradation, forecastDegradation, habitTipView;
    private TextView tempValue, cyclesValue, timeValue;
    private TextView observedValue, chargeStatus, cycleExplanation, monitorHelp;

    private boolean built;
    private boolean updatingSwitch;
    private long lastInsightRevision = Long.MIN_VALUE;
    private long lastInsightRefresh;
    private InsightAnalysis cachedInsights;
    private BatteryForecaster.Forecast cachedForecast;
    private boolean insightsLoading;
    private double latestInsightSoc = -1;
    private boolean latestInsightPlugged;

    OverviewPage(UiKit ui, MainActivity host) {
        this.ui = ui;
        this.host = host;
    }

    void build(LinearLayout root) {
        build(root, false);
    }

    void build(LinearLayout root, boolean twoPane) {
        built = true;
        LinearLayout leftCol = root;
        LinearLayout rightCol = root;
        if (twoPane) {
            LinearLayout columns = new LinearLayout(host);
            columns.setOrientation(LinearLayout.HORIZONTAL);
            leftCol = new LinearLayout(host);
            leftCol.setOrientation(LinearLayout.VERTICAL);
            rightCol = new LinearLayout(host);
            rightCol.setOrientation(LinearLayout.VERTICAL);
            columns.addView(leftCol, ui.weightedParams(1f, 0));
            columns.addView(rightCol, ui.weightedParams(1f, 14));
            root.addView(columns);
        }
        LinearLayout live = ui.card(true);
        leftCol.addView(live);
        live.addView(ui.eyebrow(R.string.eyebrow_right_now));
        gauge = new BatteryGaugeView(host);
        live.addView(gauge, new LinearLayout.LayoutParams(-1, ui.dp(196)));
        chargeStatus = ui.text(R.string.status_reading_battery, 13, ui.secondary, Typeface.NORMAL);
        chargeStatus.setGravity(Gravity.CENTER);
        live.addView(chargeStatus);
        LinearLayout[] liveTiles = ui.addMetricPair(live, R.string.tile_battery_power, R.string.tile_temperature);
        powerValue = (TextView) liveTiles[0].getChildAt(1);
        tempValue = (TextView) liveTiles[1].getChildAt(1);
        LinearLayout[] electrical = ui.addMetricPair(live, R.string.tile_current_signed, R.string.tile_voltage);
        currentValue = (TextView) electrical[0].getChildAt(1);
        voltageValue = (TextView) electrical[1].getChildAt(1);
        live.addView(ui.text(R.string.live_footnote, 12, ui.secondary, Typeface.NORMAL), ui.marginTop(12));

        LinearLayout hero = ui.card(true);
        leftCol.addView(hero, ui.marginTop(14));
        hero.addView(ui.eyebrow(R.string.eyebrow_battery_health));
        hero.addView(ui.text(R.string.health_subtitle, 13, ui.secondary, Typeface.NORMAL), ui.marginTop(6));
        healthValue = ui.text(R.string.health_learning, 40, ui.accent, Typeface.BOLD);
        healthValue.setFontFeatureSettings("tnum");
        hero.addView(healthValue, ui.marginTop(10));
        healthSource = ui.text(R.string.health_collect_begin, 14, ui.secondary, Typeface.NORMAL);
        hero.addView(healthSource, ui.marginTop(4));
        LinearLayout[] healthTiles = ui.addMetricPair(hero, R.string.tile_full_capacity, R.string.tile_repeatability);
        capacityValue = (TextView) healthTiles[0].getChildAt(1);
        confidenceValue = (TextView) healthTiles[1].getChildAt(1);
        baselineSummary = ui.text(R.string.baseline_unset, 12, ui.secondary, Typeface.NORMAL);
        baselineSummary.setPadding(0, ui.dp(4), 0, ui.dp(4));
        baselineSummary.setOnClickListener(v -> {
            if (CalibrationStore.designCapacity(host) <= 0) host.showPage(3);
        });
        hero.addView(baselineSummary, ui.marginTop(10));

        LinearLayout monitor = ui.section(leftCol, R.string.section_session_monitor, R.string.subtitle_session_monitor);
        autoSwitch = new Switch(host);
        autoSwitch.setText(R.string.switch_auto_monitor);
        autoSwitch.setTextColor(ui.primary);
        autoSwitch.setTextSize(15);
        autoSwitch.setTypeface(UiKit.SANS_REGULAR);
        autoSwitch.setMinHeight(ui.dp(48));
        ui.styleSwitch(autoSwitch);
        autoSwitch.setChecked(CalibrationStore.isAutoEnabled(host));
        monitor.addView(autoSwitch, ui.marginTop(10));
        autoStatus = ui.textRaw("", 14, ui.primary, Typeface.NORMAL);
        monitor.addView(autoStatus, ui.marginTop(10));
        progress = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(30);
        ui.styleProgressBar(progress);
        monitor.addView(progress, ui.marginTop(10, ui.dp(10)));
        monitorHelp = ui.textRaw("", 12, ui.secondary, Typeface.NORMAL);
        monitor.addView(monitorHelp, ui.marginTop(8));
        manualButton = ui.ghostButton(R.string.btn_start_manual);
        monitor.addView(manualButton, ui.marginTop(12));
        manualButton.setOnClickListener(v -> host.toggleManualSession());
        autoSwitch.setOnCheckedChangeListener((v, enabled) -> {
            if (updatingSwitch) return;
            if (enabled) {
                CalibrationStore.setAutoEnabled(host, true);
                host.requestNotifications();
                if (!BatteryMonitorService.start(host)) host.toastRes(R.string.toast_monitor_blocked);
                MonitorWatchdogJobService.schedule(host);
            } else {
                CalibrationStore.disableAutoAsync(host, "Automatic monitoring disabled", () -> {
                    if (!host.isGone() && host.isActivityVisible()) host.refreshBattery();
                });
                MonitorWatchdogJobService.cancel(host);
            BatteryMonitorService.stopMonitoring(host);
            }
            BatteryLensTileService.requestListening(host);
            host.refreshBattery();
        });

        LinearLayout cycles = ui.section(rightCol, R.string.section_cycles, R.string.subtitle_cycles);
        if (twoPane) ((LinearLayout.LayoutParams) cycles.getLayoutParams()).topMargin = 0;
        LinearLayout[] cycleTiles = ui.addMetricPair(cycles, R.string.tile_lifetime_cycles, R.string.tile_observed_cycles);
        cyclesValue = (TextView) cycleTiles[0].getChildAt(1);
        observedValue = (TextView) cycleTiles[1].getChildAt(1);
        cycleExplanation = ui.textRaw("", 13, ui.secondary, Typeface.NORMAL);
        cycles.addView(cycleExplanation, ui.marginTop(12));

        LinearLayout eta = ui.section(rightCol, R.string.section_charging_time, R.string.subtitle_charging_time);
        timeValue = ui.text(R.string.dash_placeholder, 24, ui.primary, Typeface.BOLD);
        timeValue.setFontFeatureSettings("tnum");
        eta.addView(timeValue, ui.marginTop(10));
        chargeInfo = ui.text(R.string.charge_waiting, 13, ui.secondary, Typeface.NORMAL);
        eta.addView(chargeInfo, ui.marginTop(8));

        LinearLayout insights = ui.section(rightCol, R.string.section_insights, R.string.subtitle_insights);
        LinearLayout[] drainTiles = ui.addMetricPair(insights, R.string.tile_interactive_drain, R.string.tile_idle_drain);
        screenDrainValue = (TextView) drainTiles[0].getChildAt(1);
        idleDrainValue = (TextView) drainTiles[1].getChildAt(1);
        runtimeValue = ui.text(R.string.runtime_collecting, 14, ui.primary, Typeface.NORMAL);
        insights.addView(runtimeValue, ui.marginTop(12));
        dailyStress = ui.text(R.string.temp_collecting, 13, ui.secondary, Typeface.NORMAL);
        insights.addView(dailyStress, ui.marginTop(8));
        measuredDegradation = ui.textRaw("", 13, ui.accent, Typeface.BOLD);
        measuredDegradation.setVisibility(View.GONE);
        insights.addView(measuredDegradation, ui.marginTop(8));
        forecastDegradation = ui.textRaw("", 13, ui.secondary, Typeface.NORMAL);
        forecastDegradation.setVisibility(View.GONE);
        insights.addView(forecastDegradation, ui.marginTop(6));
        habitTipView = ui.textRaw("", 13, ui.warning, Typeface.NORMAL);
        habitTipView.setVisibility(View.GONE);
        insights.addView(habitTipView, ui.marginTop(8));
    }

    void render(BatteryReadings r, List<CalibrationStore.Session> sessions, CalibrationStore.Estimate estimate) {
        if (!built) return;
        currentValue.setText(r != null && Double.isFinite(r.currentNowMa())
                ? ui.str(R.string.fmt_ma, ui.zero.format(r.currentNowMa()))
                : ui.str(R.string.unavailable_label));
        voltageValue.setText(r != null && r.voltageMv > 0
                ? String.format(Locale.getDefault(), ui.str(R.string.fmt_volts), r.voltageMv / 1000.0)
                : ui.str(R.string.unavailable_label));

        float design = CalibrationStore.designCapacity(host);
        if (design > 0) {
            baselineSummary.setText(ui.str(R.string.baseline_set_fmt, ui.zero.format(design)));
            baselineSummary.setTextColor(ui.secondary);
        } else {
            baselineSummary.setText(R.string.baseline_unset);
            baselineSummary.setTextColor(ui.accentBlue);
        }

        updatingSwitch = true;
        autoSwitch.setChecked(CalibrationStore.isAutoEnabled(host));
        updatingSwitch = false;

        if (r == null) gauge.setLevel(-1, false, BatteryManager.BATTERY_STATUS_UNKNOWN, null, false);
        else {
            boolean bypassGauge = CalibrationStore.isBypassActive(host, r);
            double gaugePowerW = r.batterySidePowerW();
            double gaugeCurrMa = r.currentNowMa();
            String gaugeBadge = null;
            if (bypassGauge) {
                gaugeBadge = ui.str(R.string.gauge_badge_bypass);
            } else if (r.isPlugged() && r.status == BatteryManager.BATTERY_STATUS_CHARGING
                    && Double.isFinite(gaugePowerW) && gaugePowerW > 0
                    && (!Double.isFinite(gaugeCurrMa) || gaugeCurrMa > 0)) {
                ChargeSpeed.Tier gaugeTier = r.chargeSpeedTier();
                int badgeFmt = gaugeTier == ChargeSpeed.Tier.SUPER_FAST ? R.string.gauge_badge_super_fast_fmt
                        : gaugeTier == ChargeSpeed.Tier.FAST ? R.string.gauge_badge_fast_fmt
                        : gaugeTier == ChargeSpeed.Tier.SLOW ? R.string.gauge_badge_slow_fmt
                        : R.string.gauge_badge_charging_fmt;
                gaugeBadge = ui.str(badgeFmt, ui.one.format(gaugePowerW));
            }
            gauge.setLevel(r.soc, r.isPlugged(), r.status, gaugeBadge, bypassGauge);
        }
        observedValue.setText(String.format(Locale.getDefault(), ui.str(R.string.fmt_two_decimal),
                CalibrationStore.observedCycles(host)));
        chargeStatus.setText(r == null
                ? ui.str(R.string.status_battery_unavailable)
                : ui.str(R.string.status_pair_fmt, host.statusName(r.status), host.plugName(r.plugged)));

        if (r == null) {
            healthValue.setText(R.string.health_learning);
            healthValue.setTextColor(ui.accent);
            healthSource.setText(R.string.health_unavailable_note);
            confidenceValue.setText(R.string.dash_placeholder);
            capacityValue.setText(R.string.dash_placeholder);
            powerValue.setText(R.string.dash_placeholder);
            tempValue.setText(R.string.dash_placeholder);
            cyclesValue.setText(R.string.dash_placeholder);
            cycleExplanation.setText(R.string.cycle_device_unavail);
            timeValue.setText(R.string.dash_placeholder);
            chargeInfo.setText(R.string.charge_unavailable_state);
            screenDrainValue.setText(R.string.dash_placeholder);
            idleDrainValue.setText(R.string.dash_placeholder);
            runtimeValue.setText(R.string.runtime_unavail);
            dailyStress.setText(R.string.temp_unavail_history);
            measuredDegradation.setVisibility(View.GONE);
            forecastDegradation.setVisibility(View.GONE);
            habitTipView.setVisibility(View.GONE);
            updateAutoStatus(null);
            return;
        }

        Double selectedHealth = null;
        Double selectedFcc = null;
        String source = sessions == null ? ui.str(R.string.health_loading_sessions)
                : sessions.isEmpty() ? ui.str(R.string.health_empty_sessions)
                : ui.str(R.string.health_need_new_sessions);
        String confidence = ui.str(R.string.confidence_none);

        if (estimate != null && estimate.fccMah != null) {
            selectedFcc = estimate.fccMah;
            boolean ready = estimate.usedCount >= 3 && estimate.relativeMad <= 0.10;
            selectedHealth = ready && design > 0 ? 100.0 * selectedFcc / design : null;
            source = !ready ? (estimate.usedCount < 3
                    ? ui.str(R.string.health_preliminary_fmt, estimate.usedCount)
                    : ui.str(R.string.health_disagree_note))
                    : ui.plurals(R.plurals.health_checked_plurals, estimate.usedCount, estimate.usedCount);
            confidence = !ready ? (estimate.usedCount < 3
                    ? ui.str(R.string.confidence_collect)
                    : ui.str(R.string.confidence_inconsistent))
                    : estimate.confidence;
        }

        if (selectedHealth != null) {
            healthValue.setText(ui.str(R.string.fmt_percent, ui.one.format(selectedHealth)));
            healthValue.setTextColor(ui.colorForHealth(selectedHealth));
        } else {
            healthValue.setText(R.string.health_learning);
            healthValue.setTextColor(ui.accent);
        }
        healthSource.setText(source);
        confidenceValue.setText(confidence);
        capacityValue.setText(selectedFcc == null
                ? ui.str(R.string.dash_placeholder)
                : ui.str(R.string.fmt_mah, ui.zero.format(selectedFcc)));

        boolean bypassActive = CalibrationStore.isBypassActive(host, r);
        double powerW = r.batterySidePowerW();
        ChargeSpeed.Tier speedTier = r.chargeSpeedTier();
        if (bypassActive) {
            powerValue.setText(Double.isNaN(powerW)
                    ? ui.str(R.string.speed_bypass)
                    : ui.str(R.string.fmt_watts_tier, ui.one.format(powerW), ui.str(R.string.speed_bypass)));
            powerValue.setTextColor(ui.accentBlue);
        } else if (!Double.isNaN(powerW)) {
            boolean showTier = r.isPlugged() && r.status == BatteryManager.BATTERY_STATUS_CHARGING
                    && speedTier != ChargeSpeed.Tier.NONE && speedTier != ChargeSpeed.Tier.NOT_GAINING;
            powerValue.setText(showTier
                    ? ui.str(R.string.fmt_watts_tier, ui.one.format(powerW), speedLabelForTier(speedTier))
                    : ui.str(R.string.fmt_watts, ui.one.format(powerW)));
            if (r.isPlugged() && r.status == BatteryManager.BATTERY_STATUS_CHARGING && ChargeSpeed.isFast(speedTier)) {
                powerValue.setTextColor(ui.accent);
            } else if (r.isPlugged() && r.status == BatteryManager.BATTERY_STATUS_CHARGING
                    && (speedTier == ChargeSpeed.Tier.SLOW || speedTier == ChargeSpeed.Tier.NOT_GAINING)) {
                powerValue.setTextColor(ui.warning);
            } else {
                powerValue.setTextColor(ui.primary);
            }
        } else {
            powerValue.setText(ui.str(R.string.dash_placeholder));
            powerValue.setTextColor(ui.primary);
        }
        double tempC = r.temperatureC();
        tempValue.setText(Double.isNaN(tempC)
                ? ui.str(R.string.dash_placeholder)
                : ui.str(R.string.fmt_temp_label, ui.one.format(tempC), host.thermalLabel(tempC)));
        cyclesValue.setText(r.cycles >= 0 ? Integer.toString(r.cycles) : ui.str(R.string.unavailable_label));

        long since = CalibrationStore.observedSince(host);
        String cycleSrcPart = r.cycles >= 0
                ? ui.str(R.string.cycle_source_fmt, r.cycleSource,
                        r.cycles == 0 ? ui.str(R.string.cycle_zero_placeholder) : ".")
                : ui.str(R.string.cycle_not_exposed);
        String sincePart = since > 0 ? ui.str(R.string.cycle_since_fmt, ui.formatShortDate(since)) : "";
        cycleExplanation.setText(ui.str(R.string.cycle_observed_explanation_fmt, cycleSrcPart, sincePart));
        timeValue.setText(r.isPlugged() && !bypassActive ? ui.formatDuration(r.chargeTimeMs) : ui.str(R.string.dash_placeholder));

        refreshInsights(r, sessions, estimate);
        updateAutoStatus(r);
    }

    private void refreshInsights(
            BatteryReadings r, List<CalibrationStore.Session> sessions, CalibrationStore.Estimate estimate) {
        latestInsightSoc = r.soc;
        latestInsightPlugged = r.isPlugged();
        double current = r.currentNowMa();
        double power = r.batterySidePowerW();
        if (!r.isPlugged()) {
            chargeInfo.setText(R.string.charge_unplugged);
        } else if (CalibrationStore.isBypassActive(host, r)) {
            chargeInfo.setText(R.string.charge_bypass_active);
        } else if (r.status == BatteryManager.BATTERY_STATUS_NOT_CHARGING
                || r.status == BatteryManager.BATTERY_STATUS_FULL) {
            chargeInfo.setText(R.string.charge_stopped_limit);
        } else if (!Double.isFinite(current) || !Double.isFinite(power)) {
            chargeInfo.setText(R.string.charge_speed_unavail);
        } else if (current <= 0) {
            chargeInfo.setText(current < 0 ? R.string.charge_not_gaining_load : R.string.charge_not_gaining);
        } else {
            String speed = speedLabelForTier(r.chargeSpeedTier());
            double negotiatedMaxW = r.negotiatedChargerMaxW();
            String maxPart = Double.isFinite(negotiatedMaxW)
                    ? ui.str(R.string.charge_negotiated_max_fmt, ui.zero.format(negotiatedMaxW))
                    : "";
            String contextPart = ChargeSpeed.isThrottledBelowNegotiated(r.soc, r.temperatureC(), power, negotiatedMaxW)
                    ? ui.str(R.string.charge_reason_cable_check)
                    : r.temperatureC() >= 40 ? ui.str(R.string.charge_reason_warm)
                    : r.soc >= 80 ? ui.str(R.string.charge_reason_taper)
                    : CalibrationStore.prefs(host).getBoolean("hotspot_marker", false)
                    ? ui.str(R.string.charge_reason_hotspot) : "";
            chargeInfo.setText(ui.str(R.string.charge_gain_fmt, speed, ui.one.format(power), maxPart + contextPart));
        }

        long now = System.currentTimeMillis();
        long revision = TrendStore.revision();
        if (!insightsLoading && (cachedInsights == null || revision != lastInsightRevision
                || now < lastInsightRefresh || now - lastInsightRefresh >= 60_000L)) {
            insightsLoading = true;
            TrendStore.requestInsightsWithForecast(host, r, (analysis, forecast, loadedRevision) -> {
                insightsLoading = false;
                if (host.isGone()) return;
                cachedInsights = analysis;
                cachedForecast = forecast;
                lastInsightRevision = loadedRevision;
                lastInsightRefresh = System.currentTimeMillis();
                if (built && host.getSelectedPage() == 0) {
                    renderInsightValues(latestInsightSoc, latestInsightPlugged,
                            host.getCachedSessions(), host.getCachedEstimate());
                }
            });
        }
        renderInsightValues(r.soc, r.isPlugged(), sessions, estimate);
    }

    void renderInsightValues(
            double soc, boolean plugged,
            List<CalibrationStore.Session> sessions, CalibrationStore.Estimate estimate) {
        if (!built) return;
        InsightAnalysis insights = cachedInsights;
        BatteryForecaster.Forecast forecast = cachedForecast;
        if (insights == null) {
            screenDrainValue.setText(R.string.collecting_label);
            idleDrainValue.setText(R.string.collecting_label);
            runtimeValue.setText(R.string.runtime_collecting_unplugged);
            dailyStress.setText(R.string.temp_collecting);
            measuredDegradation.setVisibility(View.GONE);
            forecastDegradation.setVisibility(View.GONE);
            habitTipView.setVisibility(View.GONE);
            return;
        }
        screenDrainValue.setText(Double.isFinite(insights.screenRate)
                ? ui.str(R.string.fmt_pct_per_h, ui.one.format(insights.screenRate))
                : ui.str(R.string.collecting_label));
        idleDrainValue.setText(Double.isFinite(insights.idleRate)
                ? ui.str(R.string.fmt_pct_per_h, ui.one.format(insights.idleRate))
                : ui.str(R.string.collecting_label));

        double hours = insights.runtimeHours(soc);
        if (plugged) {
            runtimeValue.setText(R.string.runtime_plugged_only);
        } else if (forecast != null && forecast.tteValid && Double.isFinite(forecast.timeToEmptyHours)) {
            String obsNote = Double.isFinite(hours)
                    ? ui.str(R.string.runtime_linear_note_fmt, ui.formatDuration(Math.round(hours * 3_600_000.0)))
                    : "";
            runtimeValue.setText(ui.str(R.string.runtime_forecast_fmt,
                    ui.formatDuration(Math.round(forecast.timeToEmptyHours * 3_600_000.0)), obsNote));
        } else if (Double.isFinite(hours)) {
            String kind = insights.runtimeWellSampled ? ui.str(R.string.sample_broad) : ui.str(R.string.sample_early);
            runtimeValue.setText(ui.str(R.string.runtime_observed_fmt,
                    ui.formatDuration((long) (hours * 3_600_000.0)), kind));
        } else {
            runtimeValue.setText(R.string.runtime_collecting_unplugged);
        }

        String tempPart = Double.isFinite(insights.peakTemp)
                ? ui.str(R.string.temp_peak_fmt, ui.one.format(insights.peakTemp))
                : ui.str(R.string.temp_unavail);
        String idleWarn = insights.unusualIdle()
                ? ui.str(R.string.unusual_idle_fmt, ui.one.format(insights.recentIdleRate), ui.one.format(insights.baselineIdleRate))
                : "";
        String hotNote = insights.hotspotMs > 0
                ? ui.str(R.string.hotspot_marked_fmt, ui.formatDuration(insights.hotspotMs))
                : "";
        String bypassNote = insights.bypassMs >= 60_000L
                ? ui.str(R.string.bypass_observed_fmt, ui.formatDuration(insights.bypassMs))
                : "";
        int todayStress = BatteryHealthAnalysis.stressScoreFromDurations(
                0L, insights.hotMs35, insights.hotMs40, 0L, 0L);
        String stressNote = ui.str(R.string.daily_stress_score_fmt,
                todayStress, BatteryHealthAnalysis.stressLabel(todayStress));
        dailyStress.setText(ui.str(R.string.daily_stress_fmt, tempPart,
                ui.formatDuration(insights.hotMs35), ui.formatDuration(insights.hotMs40),
                idleWarn, hotNote + bypassNote + stressNote));

        Double checkedHealth = resolveCheckedHealthPercent(estimate);
        MeasurementRules.MeasuredFade measured = CalibrationStore.measuredAnnualFade(sessions);
        if (measured != null) {
            measuredDegradation.setVisibility(View.VISIBLE);
            if (checkedHealth != null) {
                double proj = Math.max(40.0, checkedHealth - measured.annualFadePct);
                measuredDegradation.setText(ui.plurals(R.plurals.insight_measured_fade_projected_plurals,
                        measured.sessionCount, measured.annualFadePct, proj, measured.sessionCount, measured.spanDays));
            } else {
                measuredDegradation.setText(ui.plurals(R.plurals.insight_measured_fade_plurals,
                        measured.sessionCount, measured.annualFadePct, measured.sessionCount, measured.spanDays));
            }
        } else {
            measuredDegradation.setVisibility(View.GONE);
        }

        if (forecast != null && forecast.fadeValid && Double.isFinite(forecast.annualFadePct)) {
            forecastDegradation.setVisibility(View.VISIBLE);
            if (measured != null) {
                forecastDegradation.setText(ui.str(R.string.insight_model_degradation_secondary, forecast.annualFadePct));
            } else if (checkedHealth != null) {
                double projectedHealth = Math.max(40.0, checkedHealth - forecast.annualFadePct);
                forecastDegradation.setText(ui.str(R.string.insight_forecast_degradation_projected,
                        forecast.annualFadePct, projectedHealth));
            } else {
                forecastDegradation.setText(ui.str(R.string.insight_forecast_degradation, forecast.annualFadePct));
            }
        } else {
            forecastDegradation.setVisibility(View.GONE);
        }

        int chosenLimit = CalibrationStore.chosenChargeLimit(host);
        int effectiveLimit = chosenLimit > 0 ? chosenLimit : CalibrationStore.learnedChargeLimit(host);
        String tip = ChargeHabitTips.tipFor(sessions, insights, forecast, effectiveLimit);
        if (tip != null && !tip.isEmpty()) {
            habitTipView.setVisibility(View.VISIBLE);
            habitTipView.setText(tip);
        } else {
            habitTipView.setVisibility(View.GONE);
        }
    }

    private Double resolveCheckedHealthPercent(CalibrationStore.Estimate estimate) {
        float design = CalibrationStore.designCapacity(host);
        if (estimate == null || estimate.fccMah == null || design <= 0f) return null;
        if (estimate.usedCount < 3 || estimate.relativeMad > 0.10) return null;
        double health = 100.0 * estimate.fccMah / design;
        return Double.isFinite(health) && health > 40.0 && health <= 110.0 ? health : null;
    }

    private void updateAutoStatus(BatteryReadings r) {
        double gain = r == null || !CalibrationStore.hasActive(host) ? 0
                : CalibrationStore.activePeakSoc(host) - CalibrationStore.activeStartSoc(host);
        progress.setProgress((int) Math.max(0, Math.min(30, gain)));
        boolean notifications = host.areNotificationsAllowed();

        String monitorState = BatteryMonitorService.running ? ui.str(R.string.monitor_running_prefix)
                : (CalibrationStore.isAutoEnabled(host) && BatteryMonitorService.starting
                        ? ui.str(R.string.monitor_starting_prefix)
                        : ui.str(R.string.monitor_paused_prefix));
        String helpSuffix = CalibrationStore.activePaused(host)
                ? ui.str(R.string.monitor_paused_limit)
                : gain > 0
                        ? (gain < 30
                                ? ui.str(R.string.monitor_more_gain_fmt, Math.round(30 - gain))
                                : ui.str(R.string.monitor_min_reached))
                        : (CalibrationStore.hasActive(host) && r != null
                                && r.soc >= CalibrationStore.activeStartSoc(host) + 5
                                ? ui.str(R.string.monitor_waiting_counter)
                                : ui.str(R.string.monitor_aim_30));
        monitorHelp.setText(ui.str(R.string.monitor_state_sentence_fmt, monitorState,
                notifications ? "" : ui.str(R.string.monitor_notifs_off), helpSuffix));

        if (CalibrationStore.hasActive(host)) {
            String src = CalibrationStore.activeSource(host);
            double start = CalibrationStore.activeStartSoc(host);
            long started = CalibrationStore.activeStartTime(host);
            double peakW = CalibrationStore.activePeakPowerW(host);
            String age = (started > 0 ? " • " + ui.formatDuration(System.currentTimeMillis() - started) : "")
                    + (Double.isFinite(peakW) && peakW > 0 ? ui.str(R.string.auto_active_peak_fmt, ui.one.format(peakW)) : "");
            String currentPart = r == null || r.soc < 0 ? "" : " → " + ui.one.format(r.soc) + "%";
            String srcLabel = "auto".equals(src)
                    ? ui.str(R.string.auto_recording_source_auto)
                    : ui.str(R.string.auto_recording_source_manual);
            autoStatus.setText(ui.str(R.string.auto_active_fmt, srcLabel, ui.one.format(start), currentPart, age));
            if ("manual".equals(src)) {
                manualButton.setEnabled(true);
                manualButton.setText(R.string.btn_finish_manual);
                manualButton.setAlpha(1f);
            } else {
                manualButton.setEnabled(false);
                manualButton.setText(R.string.btn_auto_in_progress);
                manualButton.setAlpha(0.7f);
            }
        } else {
            String prefix = CalibrationStore.isAutoEnabled(host)
                    ? ui.str(R.string.auto_waiting)
                    : ui.str(R.string.auto_off);
            autoStatus.setText(ui.str(R.string.auto_idle_fmt, prefix, CalibrationStore.lastNote(host)));
            manualButton.setEnabled(true);
            manualButton.setText(R.string.btn_start_manual);
            manualButton.setAlpha(1f);
        }
    }

    private String speedLabelForTier(ChargeSpeed.Tier tier) {
        switch (tier) {
            case SUPER_FAST: return ui.str(R.string.speed_super_fast);
            case FAST: return ui.str(R.string.speed_fast);
            case STANDARD: return ui.str(R.string.speed_standard);
            case SLOW:
            default: return ui.str(R.string.speed_slow);
        }
    }

    void resetInsightCache() {
        cachedInsights = null;
        cachedForecast = null;
        lastInsightRevision = Long.MIN_VALUE;
    }

    void releaseMemory() {
        resetInsightCache();
    }
}
