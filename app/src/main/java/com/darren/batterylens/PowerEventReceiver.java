package com.darren.batterylens;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;

/** Closes interrupted pre-reboot segments and silently resumes recording after restart. */
public class PowerEventReceiver extends BroadcastReceiver {
    private static final String QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON";
    private static final String HTC_QUICKBOOT = "com.htc.intent.action.QUICKBOOT_POWERON";

    static boolean isBootAction(String action) {
        return Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_USER_UNLOCKED.equals(action)
                || QUICKBOOT.equals(action)
                || HTC_QUICKBOOT.equals(action);
    }

    static boolean isResumeAction(String action) {
        return isBootAction(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (!isResumeAction(action)) return;

        final Context app = context.getApplicationContext();
        final boolean bootAction = isBootAction(action);
        final boolean autoEnabled = CalibrationStore.isAutoEnabled(app);
        boolean started = false;
        if (autoEnabled) {
            // Call synchronously inside onReceive to retain BOOT_COMPLETED / MY_PACKAGE_REPLACED exemptions.
            started = BatteryMonitorService.running
                    || BatteryMonitorService.starting
                    || BatteryMonitorService.startFromBackground(app);
            MonitorWatchdogJobService.schedule(app);
        }
        final boolean monitorStarted = started;
        final PendingResult pending = goAsync();
        AppWorker.execute(() -> {
            try {
                if (bootAction) {
                    CalibrationStore.onBootOnWorker(app, monitorStarted);
                }
                BatteryReadings readings = BatteryReadings.read(app);
                if (autoEnabled && readings != null) {
                    CalibrationStore.observeOnWorker(app, readings);
                    PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                    boolean interactive = pm != null && pm.isInteractive();
                    boolean hotspot = CalibrationStore.prefs(app).getBoolean("hotspot_marker", false);
                    TrendStore.observeOnWorker(app, new TrendPoint(
                            System.currentTimeMillis(),
                            SystemClock.elapsedRealtime(),
                            TrendStore.bootCount(app),
                            readings.soc,
                            readings.currentNowMa(),
                            readings.temperatureC(),
                            readings.isPlugged(),
                            interactive,
                            pm != null,
                            hotspot,
                            readings.signedBatteryPowerW(),
                            readings.voltageMv,
                            CalibrationStore.isBypassActive(app, readings)));
                }
                BatteryWidgetUpdater.updateAllIfPinned(app, readings);
            } finally {
                if (pending != null) {
                    try { pending.finish(); } catch (RuntimeException ignored) { }
                }
            }
        });
    }
}
