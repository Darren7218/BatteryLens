package com.darren.batterylens;

import android.Manifest;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.PowerManager;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** Settings tab: restart readiness, backup/restore, widget launcher, thresholds, capacity, diagnostics. */
final class SettingsPage {
    private static final int[] CHARGE_TARGETS = {70, 80, 85, 90, 100};
    private static final int[] HEAT_TARGETS = {38, 40, 42, 45};
    private static final int[] LOW_TARGETS = {0, 10, 15, 20, 25};
    private static final int[] CAPACITY_PRESETS = {4000, 4500, 4565, 5000, 5500, 6000};

    private final UiKit ui;
    private final MainActivity host;

    private TextView restartStatusValue;
    private TextView rawValue;
    private Button notificationsButton;
    private Button batteryOptButton;
    private Button limitButton;
    private Switch hotspotSwitch;
    private Switch alertSwitch;
    private LinearLayout chargeTargetBar;
    private LinearLayout heatTargetBar;
    private LinearLayout lowTargetBar;
    private LinearLayout themeBar;
    private EditText designCapacityInput;
    private boolean built;
    private boolean syncingPrefs;

    SettingsPage(UiKit ui, MainActivity host) {
        this.ui = ui;
        this.host = host;
    }

    void build(LinearLayout root) {
        built = true;
        root.addView(ui.text(R.string.settings_title, 25, ui.primary, Typeface.BOLD));

        LinearLayout setup = ui.section(root, R.string.section_bg_survival, R.string.subtitle_bg_survival);
        restartStatusValue = ui.text(R.string.restart_restricted, 13, ui.secondary, Typeface.BOLD);
        setup.addView(restartStatusValue, ui.marginTop(10));
        batteryOptButton = ui.ghostButton(R.string.btn_battery_opt);
        setup.addView(batteryOptButton, ui.marginTop(10));
        batteryOptButton.setOnClickListener(v -> host.openBatteryOptimizationSettings());
        updateRestartStatus();

        Button settings = ui.ghostButton(R.string.btn_open_app_settings);
        setup.addView(settings, ui.marginTop(10));
        settings.setOnClickListener(v -> host.openAppSettings());

        notificationsButton = ui.ghostButton(host.areNotificationsAllowed()
                ? R.string.btn_notif_enabled : R.string.btn_notif_enable);
        setup.addView(notificationsButton, ui.marginTop(10));
        notificationsButton.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33
                    && host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                if (CalibrationStore.prefs(host).getBoolean(MainActivity.KEY_NOTIF_PROMPTED, false)
                        && !host.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                    host.openNotificationSettings();
                } else {
                    host.requestNotifications();
                }
            } else {
                host.openNotificationSettings();
            }
        });

        LinearLayout backup = ui.section(root, R.string.section_backup, R.string.subtitle_backup);
        Button exportBackup = ui.ghostButton(R.string.btn_export_backup);
        backup.addView(exportBackup, ui.marginTop(12));
        exportBackup.setOnClickListener(v -> host.exportBackup());
        Button restoreBackup = ui.ghostButton(R.string.btn_restore_backup);
        backup.addView(restoreBackup, ui.marginTop(10));
        restoreBackup.setOnClickListener(v -> host.requestRestoreBackup());

        LinearLayout widgets = ui.section(root, R.string.section_widgets, R.string.subtitle_widgets);
        final WidgetSnapshot.WidgetSize[] widgetSizes = {
                WidgetSnapshot.WidgetSize.COMPACT_2X1,
                WidgetSnapshot.WidgetSize.SQUARE_2X2,
                WidgetSnapshot.WidgetSize.WIDE_4X1,
                WidgetSnapshot.WidgetSize.DASHBOARD_4X2
        };
        final int[] widgetNotes = {
                R.string.widget_note_compact,
                R.string.widget_note_square,
                R.string.widget_note_wide,
                R.string.widget_note_dashboard
        };
        final int[] chosenWidgetIndex = {1};
        TextView widgetSummary = ui.text(widgetNotes[1], 13, ui.secondary, Typeface.NORMAL);
        widgets.addView(ui.segmentedBar(
                new int[]{R.string.widget_2x1, R.string.widget_2x2, R.string.widget_4x1, R.string.widget_4x2},
                1, idx -> {
                    chosenWidgetIndex[0] = idx;
                    widgetSummary.setText(widgetNotes[idx]);
                }), ui.marginTop(12));
        widgets.addView(widgetSummary, ui.marginTop(8));
        Button addWidgetBtn = ui.ghostButton(BatteryWidgetUpdater.canRequestPin(host)
                ? R.string.btn_add_widget : R.string.btn_how_widget);
        widgets.addView(addWidgetBtn, ui.marginTop(12));
        addWidgetBtn.setOnClickListener(v -> {
            WidgetSnapshot.WidgetSize selected = widgetSizes[chosenWidgetIndex[0]];
            if (!BatteryWidgetUpdater.requestPin(host, selected)) {
                host.toastRes(R.string.toast_widget_hint);
            }
        });

        LinearLayout appearance = ui.section(root, R.string.section_appearance, R.string.subtitle_appearance);
        themeBar = ui.segmentedBar(
                new int[]{R.string.theme_dark, R.string.theme_light, R.string.theme_system},
                UiKit.themeMode(host), idx -> {
                    if (syncingPrefs) return;
                    if (idx != UiKit.themeMode(host)) {
                        UiKit.setThemeMode(host, idx);
                        host.recreate();
                    }
                });
        appearance.addView(themeBar, ui.marginTop(12));

        LinearLayout limit = ui.section(root, R.string.section_limit, R.string.subtitle_limit);
        limitButton = ui.ghostButton(R.string.limit_auto);
        limitButton.setText(chargeLimitButtonText(CalibrationStore.chosenChargeLimit(host)));
        limit.addView(limitButton, ui.marginTop(12));
        limitButton.setOnClickListener(v -> {
            String[] options = {
                    ui.str(R.string.limit_auto), ui.str(R.string.pct_80), ui.str(R.string.pct_85),
                    ui.str(R.string.pct_90), ui.str(R.string.pct_95), ui.str(R.string.pct_100), "Other…"
            };
            int[] values = {0, 80, 85, 90, 95, 100};
            ui.dialogBuilder().setTitle(R.string.dialog_limit_title).setItems(options, (d, index) -> {
                if (index == values.length) {
                    EditText input = new EditText(host);
                    input.setInputType(InputType.TYPE_CLASS_NUMBER);
                    input.setHint(R.string.hint_custom_limit);
                    input.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(10));
                    ui.dialogBuilder().setTitle(R.string.dialog_custom_limit_title)
                            .setView(input).setNegativeButton(R.string.cancel_label, null)
                            .setPositiveButton(R.string.save_label, (dialog, which) -> {
                                try {
                                    int custom = Integer.parseInt(input.getText().toString().trim());
                                    if (custom < 50 || custom > 100) throw new NumberFormatException();
                                    saveChargeLimit(custom, limitButton);
                                } catch (NumberFormatException e) {
                                    host.toastRes(R.string.toast_custom_limit_invalid);
                                }
                            }).show();
                    return;
                }
                saveChargeLimit(values[index], limitButton);
            }).show();
        });

        LinearLayout activity = ui.section(root, R.string.section_activity_context, R.string.subtitle_activity_context);
        hotspotSwitch = new Switch(host);
        hotspotSwitch.setText(R.string.switch_hotspot);
        hotspotSwitch.setTextSize(15);
        hotspotSwitch.setTextColor(ui.primary);
        hotspotSwitch.setTypeface(UiKit.SANS_REGULAR);
        hotspotSwitch.setMinHeight(ui.dp(48));
        ui.styleSwitch(hotspotSwitch);
        hotspotSwitch.setChecked(CalibrationStore.prefs(host).getBoolean("hotspot_marker", false));
        activity.addView(hotspotSwitch, ui.marginTop(10));
        hotspotSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (syncingPrefs) return;
            CalibrationStore.prefs(host).edit().putBoolean("hotspot_marker", checked).apply();
            host.refreshBattery();
        });

        LinearLayout alerts = ui.section(root, R.string.section_charge_care, R.string.subtitle_charge_care);
        alertSwitch = new Switch(host);
        alertSwitch.setText(R.string.switch_alerts);
        alertSwitch.setTextSize(15);
        alertSwitch.setTextColor(ui.primary);
        alertSwitch.setTypeface(UiKit.SANS_REGULAR);
        alertSwitch.setMinHeight(ui.dp(48));
        ui.styleSwitch(alertSwitch);
        alertSwitch.setChecked(CalibrationStore.prefs(host).getBoolean("alerts", false));
        alerts.addView(alertSwitch, ui.marginTop(10));
        alertSwitch.setOnCheckedChangeListener((v, enabled) -> {
            if (syncingPrefs) return;
            CalibrationStore.prefs(host).edit().putBoolean("alerts", enabled).apply();
            if (enabled) {
                host.requestNotifications();
                host.toastRes(R.string.toast_alerts_enabled);
            }
        });
        chargeTargetBar = addThresholdSegmented(alerts, R.string.label_charge_target, "charge_target", 80,
                new int[]{R.string.pct_70, R.string.pct_80, R.string.pct_85, R.string.pct_90, R.string.pct_100},
                CHARGE_TARGETS, 1);
        heatTargetBar = addThresholdSegmented(alerts, R.string.label_temp_alert, "heat_target", 42,
                new int[]{R.string.temp_38, R.string.temp_40, R.string.temp_42, R.string.temp_45},
                HEAT_TARGETS, 2);
        lowTargetBar = addThresholdSegmented(alerts, R.string.label_low_reminder, "low_target", 0,
                new int[]{R.string.off_label, R.string.pct_10, R.string.pct_15, R.string.pct_20, R.string.pct_25},
                LOW_TARGETS, 0);
        alerts.addView(ui.text(R.string.thresholds_note, 12, ui.secondary, Typeface.NORMAL), ui.marginTop(10));

        LinearLayout design = ui.section(root, R.string.section_design_capacity, R.string.subtitle_design_capacity);
        designCapacityInput = new EditText(host);
        designCapacityInput.setTextColor(ui.primary);
        designCapacityInput.setHintTextColor(ui.secondary);
        designCapacityInput.setTextSize(18);
        designCapacityInput.setFontFeatureSettings("tnum");
        designCapacityInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        syncDesignCapacityInput();
        designCapacityInput.setHint(R.string.hint_rated_capacity);
        designCapacityInput.setContentDescription(ui.str(R.string.a11y_rated_capacity));
        designCapacityInput.setSingleLine(true);
        designCapacityInput.setBackground(ui.inputBackground());
        designCapacityInput.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        design.addView(designCapacityInput, ui.marginTop(12));
        design.addView(ui.text(R.string.capacity_presets_label, 12, ui.secondary, Typeface.BOLD), ui.marginTop(10));
        for (int rowStart = 0; rowStart < CAPACITY_PRESETS.length; rowStart += 3) {
            LinearLayout presetRow = ui.metricRow();
            for (int j = 0; j < 3; j++) {
                final int mah = CAPACITY_PRESETS[rowStart + j];
                Button preset = ui.ghostButton(R.string.btn_save_capacity);
                preset.setText(ui.str(R.string.preset_mah_fmt, mah));
                preset.setTextSize(12);
                preset.setMinimumHeight(ui.dp(40));
                preset.setMinHeight(ui.dp(40));
                preset.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
                preset.setOnClickListener(v -> {
                    designCapacityInput.setText(String.valueOf(mah));
                    saveDesignCapacity();
                });
                presetRow.addView(preset, ui.weightedParams(1, j == 0 ? 0 : 6));
            }
            design.addView(presetRow, ui.marginTop(8));
        }
        Button save = ui.filledButton(R.string.btn_save_capacity);
        design.addView(save, ui.marginTop(10));
        save.setOnClickListener(v -> saveDesignCapacity());

        LinearLayout diagnostics = ui.section(root, R.string.section_diagnostics, R.string.subtitle_diagnostics);
        Button check = ui.ghostButton(R.string.btn_check_compat);
        diagnostics.addView(check, ui.marginTop(12));
        check.setOnClickListener(v -> {
            check.setEnabled(false);
            check.setText(R.string.btn_checking);
            AppWorker.execute(() -> {
                CycleReader.scan();
                AppWorker.postMain(() -> {
                    if (!host.isGone()) {
                        check.setEnabled(true);
                        check.setText(R.string.btn_check_compat);
                        host.refreshBattery();
                    }
                });
            });
        });
        rawValue = ui.textRaw("", 13, ui.secondary, Typeface.NORMAL);
        rawValue.setTextIsSelectable(true);
        rawValue.setLineSpacing(ui.dp(3), 1.1f);
        diagnostics.addView(rawValue, ui.marginTop(12));
        Button copy = ui.ghostButton(R.string.btn_copy_diagnostics);
        diagnostics.addView(copy, ui.marginTop(12));
        copy.setOnClickListener(v -> copyDiagnostics());

        Button resetCal = ui.ghostButton(R.string.btn_reset_forecast_cal);
        diagnostics.addView(resetCal, ui.marginTop(10));
        resetCal.setOnClickListener(v -> ui.dialogBuilder()
                .setTitle(R.string.dialog_reset_cal_title)
                .setMessage(R.string.dialog_reset_cal_msg)
                .setNegativeButton(R.string.cancel_label, null)
                .setPositiveButton(R.string.btn_reset, (d, i) -> {
                    ForecastCalibrator.resetCalibration(host);
                    host.resetOverviewInsights();
                    host.refreshBattery();
                    BatteryWidgetUpdater.updateAllIfPinnedAsync(host);
                    host.toastRes(R.string.toast_forecast_cal_reset);
                }).show());

        ui.section(root, R.string.section_useful_estimates, R.string.useful_estimates_body);
        TextView footer = ui.text(R.string.settings_footer, 12, ui.secondary, Typeface.NORMAL);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer, ui.marginTop(20));
    }

    void syncDesignCapacityInput() {
        if (designCapacityInput == null) return;
        float stored = CalibrationStore.designCapacity(host);
        designCapacityInput.setText(stored > 0 ? String.valueOf(Math.round(stored)) : "");
    }

    void syncFromPrefs() {
        syncDesignCapacityInput();
        if (!built) return;
        SharedPreferences p = CalibrationStore.prefs(host);
        syncingPrefs = true;
        try {
            if (limitButton != null) {
                limitButton.setText(chargeLimitButtonText(CalibrationStore.chosenChargeLimit(host)));
            }
            if (hotspotSwitch != null) hotspotSwitch.setChecked(p.getBoolean("hotspot_marker", false));
            if (alertSwitch != null) alertSwitch.setChecked(p.getBoolean("alerts", false));
            if (chargeTargetBar != null) {
                ui.updateSegmentedBar(chargeTargetBar, selectedIndex(p.getInt("charge_target", 80), CHARGE_TARGETS, 1));
            }
            if (heatTargetBar != null) {
                ui.updateSegmentedBar(heatTargetBar, selectedIndex(p.getInt("heat_target", 42), HEAT_TARGETS, 2));
            }
            if (lowTargetBar != null) {
                ui.updateSegmentedBar(lowTargetBar, selectedIndex(p.getInt("low_target", 0), LOW_TARGETS, 0));
            }
            if (themeBar != null) {
                ui.updateSegmentedBar(themeBar, UiKit.themeMode(host));
            }
        } finally {
            syncingPrefs = false;
        }
        updateRestartStatus();
    }

    void updateRestartStatus() {
        if (!built) return;
        PowerManager pm = (PowerManager) host.getSystemService(Context.POWER_SERVICE);
        boolean unrestricted = pm != null && pm.isIgnoringBatteryOptimizations(host.getPackageName());
        if (restartStatusValue != null) {
            restartStatusValue.setText(unrestricted ? R.string.restart_ready : R.string.restart_restricted);
            restartStatusValue.setTextColor(unrestricted ? ui.accent : ui.warning);
        }
        if (batteryOptButton != null) {
            batteryOptButton.setText(unrestricted ? R.string.btn_battery_opt_done : R.string.btn_battery_opt);
        }
        if (notificationsButton != null) {
            notificationsButton.setText(host.areNotificationsAllowed()
                    ? R.string.btn_notif_enabled : R.string.btn_notif_enable);
        }
    }

    void renderDiagnostics(BatteryReadings r, CalibrationStore.Estimate estimate) {
        if (!built) return;
        updateRestartStatus();
        if (r == null) {
            rawValue.setText(R.string.diagnostics_unavail);
            return;
        }
        float design = CalibrationStore.designCapacity(host);
        Double snapshotFcc = r.hasUsableCounter() && r.soc >= 10 && r.soc <= 100
                ? (r.chargeUah / 1000.0) / (r.soc / 100.0) : null;
        double tempC = r.temperatureC();
        double powerW = r.batterySidePowerW();
        String model = Build.MODEL == null ? "Unknown" : Build.MODEL;

        StringBuilder raw = new StringBuilder();
        raw.append("Model              ").append(model).append('\n');
        raw.append("Android            ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        raw.append("Battery level      ").append(r.soc < 0 ? ui.str(R.string.dash_placeholder) : ui.one.format(r.soc) + "%").append('\n');
        raw.append("Status             ").append(host.statusName(r.status)).append('\n');
        raw.append("Power source       ").append(host.plugName(r.plugged)).append('\n');
        raw.append("Android health     ").append(host.healthName(r.health)).append('\n');
        raw.append("Temperature        ").append(Double.isNaN(tempC) ? ui.str(R.string.dash_placeholder) : ui.one.format(tempC) + " °C").append('\n');
        raw.append("Voltage            ").append(r.voltageMv == Integer.MIN_VALUE ? ui.str(R.string.dash_placeholder) : ui.one.format(r.voltageMv / 1000.0) + " V").append('\n');
        raw.append("Charge counter     ").append(r.hasUsableCounter() ? ui.zero.format(r.chargeUah / 1000.0) + " mAh" : "Unsupported").append('\n');
        raw.append("Current now        ").append(r.currentNowUa == Integer.MIN_VALUE ? "Unsupported" : ui.one.format(r.currentNowUa / 1000.0) + " mA").append('\n');
        raw.append("Average current    ").append(r.currentAvgUa == Integer.MIN_VALUE ? "Unsupported" : ui.one.format(r.currentAvgUa / 1000.0) + " mA").append('\n');
        raw.append("Battery-side power ").append(Double.isNaN(powerW) ? "Unsupported" : ui.one.format(powerW) + " W").append('\n');
        ChargeSpeed.Tier speedTier = r.chargeSpeedTier();
        raw.append("Charging speed     ").append(r.isPlugged() && speedTier != ChargeSpeed.Tier.NONE
                ? ChargeSpeed.shortLabel(speedTier) : ui.str(R.string.dash_placeholder)).append('\n');
        double negotiatedMaxW = r.negotiatedChargerMaxW();
        raw.append("Negotiated max     ").append(Double.isFinite(negotiatedMaxW)
                ? ui.one.format(negotiatedMaxW) + " W" : "Not exposed").append('\n');
        raw.append("Energy counter     ").append(r.energyNwh == Long.MIN_VALUE ? "Unsupported" : ui.one.format(r.energyNwh / 1_000_000.0) + " mWh").append('\n');
        raw.append("Cycle count        ").append(r.cycles >= 0 ? r.cycles : "Unsupported").append('\n');
        if (Build.VERSION.SDK_INT >= 34) {
            raw.append("Charging policy    ").append(r.chargingStatusExtra >= 0 ? r.chargingStatusExtra : "Unavailable").append('\n');
        }
        if (Build.VERSION.SDK_INT >= 36) {
            raw.append("Capacity level     ").append(host.capacityLevelName(r.capacityLevelExtra)).append('\n');
        }
        raw.append("Charge time left   ").append(ui.formatDuration(r.chargeTimeMs)).append('\n');
        raw.append("Device SoH         No stable public API used\n");
        raw.append("Rated baseline     ").append(design > 0 ? ui.zero.format(design) + " mAh" : "Not set").append('\n');
        raw.append("Checked FCC        ").append(estimate != null && estimate.fccMah != null
                ? ui.zero.format(estimate.fccMah) + " mAh / " + estimate.usedCount + " sessions" : "Not ready").append('\n');
        raw.append("Fit variability    ").append(estimate != null && Double.isFinite(estimate.relativeMad)
                ? ui.one.format(estimate.relativeMad * 100) + "%" : "Unavailable").append('\n');
        raw.append("Snapshot FCC       ").append(snapshotFcc != null ? ui.zero.format(snapshotFcc) + " mAh" : "Unavailable").append('\n');
        raw.append("Measurement limit  ").append(chargeLimitLabel(CalibrationStore.chosenChargeLimit(host))).append('\n');
        raw.append("Auto calibration   ").append(CalibrationStore.isAutoEnabled(host) ? "On" : "Off").append('\n');
        raw.append("Cycle source       ").append(r.cycleSource).append('\n');
        raw.append("Observed cycles    ").append(CalibrationStore.observedCycles(host)).append('\n');
        raw.append("Monitor running    ").append(BatteryMonitorService.running).append('\n');
        NotificationManager nm = (NotificationManager) host.getSystemService(Context.NOTIFICATION_SERVICE);
        PowerManager pm = (PowerManager) host.getSystemService(Context.POWER_SERVICE);
        raw.append("Notifications      ").append(nm != null && nm.areNotificationsEnabled()).append('\n');
        raw.append("Power saving       ").append(pm != null && pm.isPowerSaveMode()).append('\n');
        raw.append("Battery exemption  ").append(pm != null && pm.isIgnoringBatteryOptimizations(host.getPackageName()));
        String exitNote = CalibrationStore.lastProcessExitNote(host);
        if (!exitNote.isEmpty()) raw.append("\nLast process exit  ").append(exitNote);
        raw.append("\nOn-device model    ").append(BatteryForecaster.statusLabel());
        raw.append("\nForecast accuracy  ").append(ForecastCalibrator.diagnosticsSummary(host));
        raw.append("\n\nReadable cycle probes\n").append(CycleReader.cached().details);
        rawValue.setText(raw.toString());
    }

    private String chargeLimitLabel(int value) {
        int learned = CalibrationStore.learnedChargeLimit(host);
        return value == 0
                ? (learned > 0 ? ui.str(R.string.limit_auto_learned_fmt, learned) : ui.str(R.string.limit_auto))
                : value + "%";
    }

    private String chargeLimitButtonText(int value) {
        return ui.str(R.string.limit_button_fmt, chargeLimitLabel(value));
    }

    private void saveChargeLimit(int value, Button button) {
        CalibrationStore.prefs(host).edit().putInt("measurement_charge_limit", value).apply();
        button.setText(chargeLimitButtonText(value));
        host.toastRes(R.string.toast_limit_saved);
    }

    private LinearLayout addThresholdSegmented(
            LinearLayout parent, int titleRes, String key, int fallback,
            int[] labelResIds, int[] values, int fallbackIndex) {
        parent.addView(ui.text(titleRes, 12, ui.secondary, Typeface.BOLD), ui.marginTop(12));
        int current = CalibrationStore.prefs(host).getInt(key, fallback);
        int selectedIdx = selectedIndex(current, values, fallbackIndex);
        LinearLayout bar = ui.segmentedBar(labelResIds, selectedIdx, index -> {
            if (!syncingPrefs) CalibrationStore.prefs(host).edit().putInt(key, values[index]).apply();
        });
        parent.addView(bar, ui.marginTop(6));
        return bar;
    }

    private static int selectedIndex(int value, int[] values, int fallbackIndex) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == value) return i;
        }
        return fallbackIndex;
    }

    private void saveDesignCapacity() {
        try {
            float v = Float.parseFloat(designCapacityInput.getText().toString().trim().replace(',', '.'));
            if (!Float.isFinite(v) || v < 500 || v > 20000) throw new NumberFormatException();
            CalibrationStore.setDesignCapacity(host, v);
            host.invalidateHistoryCache();
            host.toastRes(R.string.toast_capacity_saved);
            host.refreshBattery();
        } catch (Exception e) {
            host.toastRes(R.string.toast_capacity_invalid);
        }
    }

    private void copyDiagnostics() {
        ClipboardManager clipboard = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            host.toastRes(R.string.toast_clipboard_unavail);
            return;
        }
        renderDiagnostics(host.getLastReadings(), host.getCachedEstimate());
        String text = "BatteryLens 3.4 diagnostics\n" + rawValue.getText()
                + "\nLast calibration note  " + CalibrationStore.lastNote(host);
        clipboard.setPrimaryClip(ClipData.newPlainText("BatteryLens diagnostics", text));
        host.toastRes(R.string.toast_diagnostics_copied);
    }
}
