package com.darren.batterylens;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import java.util.Locale;

/** Quick Settings tile showing live battery status and letting the user toggle background monitoring. */
public class BatteryLensTileService extends TileService {

    static void requestListening(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        try {
            TileService.requestListeningState(app, new ComponentName(app, BatteryLensTileService.class));
        } catch (RuntimeException ignored) { }
    }

    @Override public void onStartListening() {
        super.onStartListening();
        updateTileState();
    }

    @Override public void onClick() {
        super.onClick();
        boolean currentlyEnabled = CalibrationStore.isAutoEnabled(this);
        if (currentlyEnabled) {
            CalibrationStore.disableAutoAsync(this, getString(R.string.notif_stop_auto_reason), () -> {
                BatteryWidgetUpdater.updateAllIfPinnedAsync(this);
            });
            MonitorWatchdogJobService.cancel(this);
            BatteryMonitorService.stopMonitoring(this);
        } else {
            CalibrationStore.setAutoEnabled(this, true);
            BatteryMonitorService.start(this);
            MonitorWatchdogJobService.schedule(this);
            BatteryWidgetUpdater.updateAllIfPinnedAsync(this);
        }
        updateTileState();
    }

    private void updateTileState() {
        Tile tile = getQsTile();
        if (tile == null) return;
        BatteryReadings r = BatteryReadings.read(this);
        boolean autoEnabled = CalibrationStore.isAutoEnabled(this);
        boolean live = BatteryMonitorService.running;
        tile.setState(autoEnabled || live ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);

        if (r != null && MeasurementRules.validSoc(r.soc)) {
            tile.setLabel(getString(R.string.qs_tile_level_fmt, Math.round(r.soc)));
        } else {
            tile.setLabel(getString(R.string.qs_tile_label));
        }

        if (Build.VERSION.SDK_INT >= 29) {
            setSubtitleApi29(tile, buildSubtitle(r, autoEnabled, live));
        }
        tile.updateTile();
    }

    private String buildSubtitle(BatteryReadings r, boolean autoEnabled, boolean live) {
        String state = live
                ? getString(R.string.qs_state_live)
                : (autoEnabled ? getString(R.string.qs_state_standby) : getString(R.string.qs_state_paused));
        if (r == null) return state;
        StringBuilder sb = new StringBuilder(state);
        if (CalibrationStore.isBypassActive(this, r)) {
            sb = new StringBuilder(getString(R.string.speed_bypass));
        } else if (r.isPlugged() && r.status == BatteryManager.BATTERY_STATUS_CHARGING) {
            double powerW = r.batterySidePowerW();
            ChargeSpeed.Tier tier = r.chargeSpeedTier();
            if (Double.isFinite(powerW) && powerW > 0
                    && tier != ChargeSpeed.Tier.NONE && tier != ChargeSpeed.Tier.NOT_GAINING) {
                sb = new StringBuilder(ChargeSpeed.shortLabel(tier))
                        .append(" · ").append(String.format(Locale.getDefault(), "%.1f W", powerW));
                if (CalibrationStore.hasActiveFast(this)) {
                    double gain = Math.max(0.0, r.soc - CalibrationStore.activeStartSoc(this));
                    sb.append(" · +").append(Math.round(gain)).append('%');
                    return sb.toString();
                }
            } else if (CalibrationStore.hasActiveFast(this)) {
                double gain = Math.max(0.0, r.soc - CalibrationStore.activeStartSoc(this));
                sb.append(" · +").append(Math.round(gain)).append('%');
            } else {
                sb.append(" · ").append(getString(R.string.status_charging));
            }
        } else if (r.isPlugged()) {
            sb.append(" · ").append(getString(R.string.status_charging));
        } else {
            long byp24h = TrendStore.cachedBypass24hMs();
            if (byp24h >= 60_000L) {
                sb.append(" · Bypass ").append(byp24h / 60_000L).append("m");
            }
        }
        double tempC = r.temperatureC();
        if (Double.isFinite(tempC)) {
            sb.append(" · ").append(String.format(Locale.getDefault(), "%.1f°C", tempC));
        }
        return sb.toString();
    }

    @SuppressLint("NewApi")
    private static void setSubtitleApi29(Tile tile, String subtitle) {
        tile.setSubtitle(subtitle);
    }
}
