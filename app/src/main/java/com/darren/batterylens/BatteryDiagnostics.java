package com.darren.batterylens;

import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;

/** Formats comprehensive device, sensor, self-usage, and crash diagnostics text. */
final class BatteryDiagnostics {
    private BatteryDiagnostics() { }

    static String build(
            MainActivity host, UiKit ui, BatteryReadings r, CalibrationStore.Estimate estimate, double medianOhm) {
        if (r == null) return ui.str(R.string.diagnostics_unavail);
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
        raw.append("Bypass charging    ").append(CalibrationStore.isBypassActive(host, r) ? "Active" : "No").append('\n');
        raw.append("Internal resistance ").append(Double.isFinite(medianOhm)
                ? ui.zero.format(medianOhm * 1000.0) + " mΩ (median ΔV/ΔI)" : "Collecting").append('\n');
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
        raw.append("History retention  ").append(AppSettings.retentionDays(host)).append(" days\n");
        raw.append("Measurement limit  ").append(CalibrationStore.chosenChargeLimit(host) == 0 ? "Auto" : CalibrationStore.chosenChargeLimit(host) + "%").append('\n');
        raw.append("Auto calibration   ").append(CalibrationStore.isAutoEnabled(host) ? "On" : "Off").append('\n');
        raw.append("Cycle source       ").append(r.cycleSource).append('\n');
        raw.append("Observed cycles    ").append(CalibrationStore.observedCycles(host)).append('\n');
        raw.append("Monitor running    ").append(BatteryMonitorService.running).append('\n');
        NotificationManager nm = (NotificationManager) host.getSystemService(Context.NOTIFICATION_SERVICE);
        PowerManager pm = (PowerManager) host.getSystemService(Context.POWER_SERVICE);
        raw.append("Notifications      ").append(nm != null && nm.areNotificationsEnabled()).append('\n');
        raw.append("Power saving       ").append(pm != null && pm.isPowerSaveMode()).append('\n');
        raw.append("Battery exemption  ").append(pm != null && pm.isIgnoringBatteryOptimizations(host.getPackageName())).append('\n');
        raw.append("Self usage today   ").append(SelfMetrics.snapshot(host).summaryLine());
        long lastBackup = AppSettings.autoBackupLastMs(host);
        if (lastBackup > 0L) raw.append("\nLast auto backup   ").append(ui.formatShortDate(lastBackup));
        String exitNote = CalibrationStore.lastProcessExitNote(host);
        if (!exitNote.isEmpty()) raw.append("\nLast process exit  ").append(exitNote);
        raw.append("\nCrash logs         ").append(CrashLogger.hasLogs(host) ? "Recorded (tap View)" : "None");
        raw.append("\nOn-device model    ").append(BatteryForecaster.statusLabel());
        raw.append("\nForecast accuracy  ").append(ForecastCalibrator.diagnosticsSummary(host));
        raw.append("\n\nReadable cycle probes\n").append(CycleReader.cached().details);
        return raw.toString();
    }
}
