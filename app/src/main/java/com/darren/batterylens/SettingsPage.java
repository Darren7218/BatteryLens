package com.darren.batterylens;

import android.Manifest;
import android.app.TimePickerDialog;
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

/** Settings tab: survival, backups, retention, widgets, Material You, smart alerts, diagnostics. */
final class SettingsPage {
    private static final int[] CHARGE_TARGETS = {70, 80, 85, 90, 100};
    private static final int[] HEAT_TARGETS = {38, 40, 42, 45};
    private static final int[] LOW_TARGETS = {0, 10, 15, 20, 25};
    private static final int[] GAMING_HEAT_TARGETS = {0, 38, 40, 42};
    private static final int[] RETENTION_OPTIONS = {7, 30, 90, 365};
    private static final int[] CAPACITY_PRESETS = {4000, 4500, 4565, 5000, 5500, 6000};

    private final UiKit ui;
    private final MainActivity host;

    private TextView restartStatusValue;
    private TextView autoBackupStatus;
    private TextView rawValue;
    private Button notificationsButton;
    private Button batteryOptButton;
    private Button limitButton;
    private Button quietHoursBtn;
    private Button chargeByBtn;
    private Switch hotspotSwitch;
    private Switch bypassSwitch;
    private Switch bypassNotifySwitch;
    private Switch alertSwitch;
    private Switch overnightSwitch;
    private Switch throttleSwitch;
    private Switch quietSwitch;
    private Switch chargeBySwitch;
    private LinearLayout chargeTargetBar;
    private LinearLayout heatTargetBar;
    private LinearLayout lowTargetBar;
    private LinearLayout gamingHeatBar;
    private LinearLayout retentionBar;
    private LinearLayout themeBar;
    private EditText designCapacityInput;
    private double cachedMedianOhm = Double.NaN;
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

        autoBackupStatus = ui.textRaw("", 12, ui.secondary, Typeface.NORMAL);
        backup.addView(autoBackupStatus, ui.marginTop(12));
        updateAutoBackupStatus();
        Button pickFolder = ui.ghostButton(R.string.btn_pick_backup_folder);
        backup.addView(pickFolder, ui.marginTop(8));
        pickFolder.setOnClickListener(v -> host.pickAutoBackupFolder());
        Button runAutoNow = ui.ghostButton(R.string.btn_run_auto_backup_now);
        backup.addView(runAutoNow, ui.marginTop(8));
        runAutoNow.setOnClickListener(v -> AutoBackupHelper.runNowAsync(host, (ok, note) -> {
            if (!host.isGone()) {
                host.toast(note);
                updateAutoBackupStatus();
            }
        }));

        backup.addView(ui.text(R.string.label_history_retention, 12, ui.secondary, Typeface.BOLD), ui.marginTop(14));
        retentionBar = ui.segmentedBar(
                new int[]{R.string.window_7d, R.string.window_30d, R.string.window_90d, R.string.window_365d},
                selectedIndex(AppSettings.retentionDays(host), RETENTION_OPTIONS, 1),
                idx -> {
                    if (syncingPrefs) return;
                    AppSettings.setRetentionDays(host, RETENTION_OPTIONS[idx]);
                    host.toastRes(R.string.toast_retention_saved);
                });
        backup.addView(retentionBar, ui.marginTop(6));
        Button purgeBtn = ui.ghostButton(R.string.btn_purge_old_data);
        backup.addView(purgeBtn, ui.marginTop(8));
        purgeBtn.setOnClickListener(v -> TrendStore.purgeOldData(host, ok -> {
            if (!host.isGone()) host.toastRes(ok ? R.string.toast_purged_old : R.string.toast_clear_failed);
        }));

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
        int[] themeLabels = Build.VERSION.SDK_INT >= 31
                ? new int[]{R.string.theme_dark, R.string.theme_light, R.string.theme_system, R.string.theme_you}
                : new int[]{R.string.theme_dark, R.string.theme_light, R.string.theme_system};
        themeBar = ui.segmentedBar(
                themeLabels,
                Math.min(UiKit.themeMode(host), themeLabels.length - 1), idx -> {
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
        hotspotSwitch = makeSwitch(R.string.switch_hotspot, CalibrationStore.prefs(host).getBoolean("hotspot_marker", false));
        activity.addView(hotspotSwitch, ui.marginTop(10));
        hotspotSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (syncingPrefs) return;
            CalibrationStore.prefs(host).edit().putBoolean("hotspot_marker", checked).apply();
            host.refreshBattery();
        });

        bypassSwitch = makeSwitch(R.string.switch_bypass_mode, CalibrationStore.isBypassModeEnabled(host));
        activity.addView(bypassSwitch, ui.marginTop(8));
        bypassSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (syncingPrefs) return;
            CalibrationStore.setBypassModeEnabled(host, checked);
            BatteryLensTileService.requestListening(host);
            host.refreshBattery();
            BatteryWidgetUpdater.updateAllIfPinnedAsync(host);
        });
        bypassNotifySwitch = makeSwitch(R.string.switch_bypass_notify, AppSettings.bypassNotifyEnabled(host));
        activity.addView(bypassNotifySwitch, ui.marginTop(6));
        bypassNotifySwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!syncingPrefs) AppSettings.p(host).edit().putBoolean(AppSettings.KEY_BYPASS_NOTIFY, checked).apply();
        });
        activity.addView(ui.text(R.string.bypass_mode_note, 12, ui.secondary, Typeface.NORMAL), ui.marginTop(6));
        Button batterySettingsBtn = ui.ghostButton(R.string.btn_open_battery_settings);
        activity.addView(batterySettingsBtn, ui.marginTop(10));
        batterySettingsBtn.setOnClickListener(v -> host.openBatteryUsageSettings());

        LinearLayout alerts = ui.section(root, R.string.section_charge_care, R.string.subtitle_charge_care);
        alertSwitch = makeSwitch(R.string.switch_alerts, CalibrationStore.prefs(host).getBoolean("alerts", false));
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
        gamingHeatBar = addThresholdSegmented(alerts, R.string.label_gaming_heat_alert, AppSettings.KEY_GAMING_HEAT, 40,
                new int[]{R.string.off_label, R.string.temp_38, R.string.temp_40, R.string.temp_42},
                GAMING_HEAT_TARGETS, 2);

        overnightSwitch = makeSwitch(R.string.switch_overnight_alert, AppSettings.overnightAlertEnabled(host));
        alerts.addView(overnightSwitch, ui.marginTop(10));
        overnightSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!syncingPrefs) AppSettings.p(host).edit().putBoolean(AppSettings.KEY_OVERNIGHT_ALERT, checked).apply();
        });
        throttleSwitch = makeSwitch(R.string.switch_throttle_alert, AppSettings.throttleAlertEnabled(host));
        alerts.addView(throttleSwitch, ui.marginTop(4));
        throttleSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!syncingPrefs) AppSettings.p(host).edit().putBoolean(AppSettings.KEY_THROTTLE_ALERT, checked).apply();
        });
        quietSwitch = makeSwitch(R.string.switch_quiet_hours, AppSettings.quietHoursEnabled(host));
        alerts.addView(quietSwitch, ui.marginTop(4));
        quietSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!syncingPrefs) AppSettings.p(host).edit().putBoolean(AppSettings.KEY_QUIET_ENABLED, checked).apply();
        });
        quietHoursBtn = ui.ghostButton(R.string.btn_quiet_hours_range);
        quietHoursBtn.setText(quietHoursLabel());
        alerts.addView(quietHoursBtn, ui.marginTop(6));
        quietHoursBtn.setOnClickListener(v -> pickQuietHours());

        chargeBySwitch = makeSwitch(R.string.switch_charge_by, AppSettings.chargeByEnabled(host));
        alerts.addView(chargeBySwitch, ui.marginTop(8));
        chargeBySwitch.setOnCheckedChangeListener((v, checked) -> {
            if (!syncingPrefs) AppSettings.p(host).edit().putBoolean(AppSettings.KEY_CHARGE_BY_ENABLED, checked).apply();
        });
        chargeByBtn = ui.ghostButton(R.string.btn_charge_by_time);
        chargeByBtn.setText(chargeByLabel());
        alerts.addView(chargeByBtn, ui.marginTop(6));
        chargeByBtn.setOnClickListener(v -> pickChargeByTime());

        Button alertHistoryBtn = ui.ghostButton(R.string.btn_view_alert_history);
        alerts.addView(alertHistoryBtn, ui.marginTop(10));
        alertHistoryBtn.setOnClickListener(v -> showAlertHistory());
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

        Button selfTestBtn = ui.ghostButton(R.string.btn_run_self_test);
        diagnostics.addView(selfTestBtn, ui.marginTop(10));
        selfTestBtn.setOnClickListener(v -> CalibrationStore.runSelfTestAsync(host, (ok, report) -> {
            if (host.isGone()) return;
            ui.dialogBuilder()
                    .setTitle(ok ? R.string.dialog_self_test_pass : R.string.dialog_self_test_fail)
                    .setMessage(report)
                    .setPositiveButton(R.string.done_label, null).show();
        }));

        Button crashBtn = ui.ghostButton(R.string.btn_view_crash_logs);
        diagnostics.addView(crashBtn, ui.marginTop(10));
        crashBtn.setOnClickListener(v -> showCrashLogs());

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

        Button whatsNew = ui.ghostButton(R.string.btn_whats_new);
        diagnostics.addView(whatsNew, ui.marginTop(10));
        whatsNew.setOnClickListener(v -> host.showWhatsNew());

        ui.section(root, R.string.section_useful_estimates, R.string.useful_estimates_body);
        TextView footer = ui.text(R.string.settings_footer, 12, ui.secondary, Typeface.NORMAL);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer, ui.marginTop(20));

        TrendStore.requestStressAndResistance(host, (stress, res) -> {
            cachedMedianOhm = BatteryHealthAnalysis.medianOhm(res);
            if (!host.isGone() && built && host.getSelectedPage() == 3) {
                renderDiagnostics(host.getLastReadings(), host.getCachedEstimate());
            }
        });
    }

    private Switch makeSwitch(int labelRes, boolean checked) {
        Switch s = new Switch(host);
        s.setText(labelRes);
        s.setTextSize(15);
        s.setTextColor(ui.primary);
        s.setTypeface(UiKit.SANS_REGULAR);
        s.setMinHeight(ui.dp(48));
        ui.styleSwitch(s);
        s.setChecked(checked);
        return s;
    }

    private String quietHoursLabel() {
        return ui.str(R.string.btn_quiet_hours_range_fmt,
                AppSettings.formatMinutesOfDay(AppSettings.quietStartMin(host)),
                AppSettings.formatMinutesOfDay(AppSettings.quietEndMin(host)));
    }

    private String chargeByLabel() {
        return ui.str(R.string.btn_charge_by_time_fmt,
                AppSettings.chargeByTarget(host),
                AppSettings.formatMinutesOfDay(AppSettings.chargeByMinOfDay(host)));
    }

    private void pickQuietHours() {
        int start = AppSettings.quietStartMin(host);
        new TimePickerDialog(host, (view, sh, sm) -> {
            int startMin = sh * 60 + sm;
            int end = AppSettings.quietEndMin(host);
            new TimePickerDialog(host, (v2, eh, em) -> {
                int endMin = eh * 60 + em;
                AppSettings.p(host).edit()
                        .putInt(AppSettings.KEY_QUIET_START_MIN, startMin)
                        .putInt(AppSettings.KEY_QUIET_END_MIN, endMin)
                        .apply();
                if (quietHoursBtn != null) quietHoursBtn.setText(quietHoursLabel());
            }, end / 60, end % 60, true).show();
        }, start / 60, start % 60, true).show();
    }

    private void pickChargeByTime() {
        int cur = AppSettings.chargeByMinOfDay(host);
        new TimePickerDialog(host, (view, h, m) -> {
            AppSettings.p(host).edit().putInt(AppSettings.KEY_CHARGE_BY_MIN, h * 60 + m).apply();
            if (chargeByBtn != null) chargeByBtn.setText(chargeByLabel());
        }, cur / 60, cur % 60, true).show();
    }

    private void showAlertHistory() {
        CalibrationStore.requestAlertHistoryAsync(host, entries -> {
            if (host.isGone()) return;
            String body;
            if (entries.isEmpty()) {
                body = ui.str(R.string.alert_history_empty);
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < entries.size(); i++) {
                    AlertRules.AlertEntry e = entries.get(i);
                    sb.append(ui.formatShortDate(e.timeMs)).append(" · ").append(e.title)
                            .append('\n').append(e.message);
                    if (i + 1 < entries.size()) sb.append("\n\n");
                }
                body = sb.toString();
            }
            ui.dialogBuilder()
                    .setTitle(R.string.dialog_alert_history_title)
                    .setMessage(body)
                    .setNegativeButton(R.string.btn_clear, (d, w) -> CalibrationStore.clearAlertHistoryAsync(host, null))
                    .setPositiveButton(R.string.done_label, null).show();
        });
    }

    private void showCrashLogs() {
        String text = CrashLogger.read(host);
        ui.dialogBuilder()
                .setTitle(R.string.dialog_crash_logs_title)
                .setMessage(text.isEmpty() ? ui.str(R.string.crash_logs_empty) : text)
                .setNegativeButton(R.string.btn_clear, (d, w) -> {
                    CrashLogger.clear(host);
                    renderDiagnostics(host.getLastReadings(), host.getCachedEstimate());
                })
                .setPositiveButton(R.string.done_label, null).show();
    }

    private void updateAutoBackupStatus() {
        if (autoBackupStatus == null) return;
        String uri = AppSettings.autoBackupTreeUri(host);
        if (uri == null || uri.isEmpty()) {
            autoBackupStatus.setText(R.string.auto_backup_not_configured);
        } else {
            long last = AppSettings.autoBackupLastMs(host);
            autoBackupStatus.setText(last > 0L
                    ? ui.str(R.string.auto_backup_last_fmt, ui.formatShortDate(last))
                    : ui.str(R.string.auto_backup_ready));
        }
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
            if (bypassSwitch != null) bypassSwitch.setChecked(CalibrationStore.isBypassModeEnabled(host));
            if (bypassNotifySwitch != null) bypassNotifySwitch.setChecked(AppSettings.bypassNotifyEnabled(host));
            if (alertSwitch != null) alertSwitch.setChecked(p.getBoolean("alerts", false));
            if (overnightSwitch != null) overnightSwitch.setChecked(AppSettings.overnightAlertEnabled(host));
            if (throttleSwitch != null) throttleSwitch.setChecked(AppSettings.throttleAlertEnabled(host));
            if (quietSwitch != null) quietSwitch.setChecked(AppSettings.quietHoursEnabled(host));
            if (quietHoursBtn != null) quietHoursBtn.setText(quietHoursLabel());
            if (chargeBySwitch != null) chargeBySwitch.setChecked(AppSettings.chargeByEnabled(host));
            if (chargeByBtn != null) chargeByBtn.setText(chargeByLabel());
            if (chargeTargetBar != null) {
                ui.updateSegmentedBar(chargeTargetBar, selectedIndex(p.getInt("charge_target", 80), CHARGE_TARGETS, 1));
            }
            if (heatTargetBar != null) {
                ui.updateSegmentedBar(heatTargetBar, selectedIndex(p.getInt("heat_target", 42), HEAT_TARGETS, 2));
            }
            if (lowTargetBar != null) {
                ui.updateSegmentedBar(lowTargetBar, selectedIndex(p.getInt("low_target", 0), LOW_TARGETS, 0));
            }
            if (gamingHeatBar != null) {
                ui.updateSegmentedBar(gamingHeatBar, selectedIndex(AppSettings.gamingHeatTarget(host), GAMING_HEAT_TARGETS, 2));
            }
            if (retentionBar != null) {
                ui.updateSegmentedBar(retentionBar, selectedIndex(AppSettings.retentionDays(host), RETENTION_OPTIONS, 1));
            }
            if (themeBar != null) {
                ui.updateSegmentedBar(themeBar, Math.min(UiKit.themeMode(host), themeBar.getChildCount() - 1));
            }
            updateAutoBackupStatus();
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
        updateAutoBackupStatus();
        rawValue.setText(BatteryDiagnostics.build(host, ui, r, estimate, cachedMedianOhm));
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
        String text = "BatteryLens 3.5 diagnostics\n" + rawValue.getText()
                + "\nLast calibration note  " + CalibrationStore.lastNote(host);
        clipboard.setPrimaryClip(ClipData.newPlainText("BatteryLens diagnostics", text));
        host.toastRes(R.string.toast_diagnostics_copied);
    }
}
