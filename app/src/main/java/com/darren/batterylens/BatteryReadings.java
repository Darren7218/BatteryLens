package com.darren.batterylens;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;

final class BatteryReadings {
    private static final IntentFilter BATTERY_FILTER = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);

    final double soc;
    final int tempTenthC;
    final int voltageMv;
    final int health;
    final int status;
    final int plugged;
    final int chargeUah;
    final int currentNowUa;
    final int currentAvgUa;
    final long energyNwh;
    final long chargeTimeMs;
    final int cycles;
    final String cycleSource;
    final int chargingStatusExtra;
    final int capacityLevelExtra;
    final int maxChargingCurrentUa;
    final int maxChargingVoltageUv;

    private BatteryReadings(double soc, int tempTenthC, int voltageMv, int health,
                            int status, int plugged, int chargeUah, int currentNowUa,
                            int currentAvgUa, long energyNwh, long chargeTimeMs,
                            int cycles, String cycleSource,
                            int chargingStatusExtra, int capacityLevelExtra,
                            int maxChargingCurrentUa, int maxChargingVoltageUv) {
        this.soc = soc;
        this.tempTenthC = tempTenthC;
        this.voltageMv = voltageMv;
        this.health = health;
        this.status = status;
        this.plugged = plugged;
        this.chargeUah = chargeUah;
        this.currentNowUa = currentNowUa;
        this.currentAvgUa = currentAvgUa;
        this.energyNwh = energyNwh;
        this.chargeTimeMs = chargeTimeMs;
        this.cycles = cycles;
        this.cycleSource = cycleSource;
        this.chargingStatusExtra = chargingStatusExtra;
        this.capacityLevelExtra = capacityLevelExtra;
        this.maxChargingCurrentUa = maxChargingCurrentUa;
        this.maxChargingVoltageUv = maxChargingVoltageUv;
    }

    static BatteryReadings read(Context context) {
        return read(context, null);
    }

    static BatteryReadings read(Context context, Intent batteryIntent) {
        BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
        Intent battery = batteryIntent != null && Intent.ACTION_BATTERY_CHANGED.equals(batteryIntent.getAction())
                ? batteryIntent
                : context.registerReceiver(null, BATTERY_FILTER);
        if (bm == null || battery == null) return null;

        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        double soc = level >= 0 && scale > 0 && level <= scale ? (100.0 * level / scale) : -1;
        int temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        int voltage = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Integer.MIN_VALUE);
        int health = battery.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN);
        int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        int plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);

        int chargeUah = safeInt(bm, BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        int currentNow = safeInt(bm, BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        int currentAvg = safeInt(bm, BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE);
        long energyNwh;
        try { energyNwh = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER); }
        catch (RuntimeException ignored) { energyNwh = Long.MIN_VALUE; }
        long chargeTimeMs = -1;
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                chargeTimeMs = bm.computeChargeTimeRemaining();
            } catch (Exception ignored) {
                chargeTimeMs = -1;
            }
        }

        int cycles = -1;
        int chargingStatusExtra = -1;
        if (Build.VERSION.SDK_INT >= 34) {
            cycles = battery.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1);
            chargingStatusExtra = battery.getIntExtra(BatteryManager.EXTRA_CHARGING_STATUS, -1);
        }
        int capacityLevelExtra = -1;
        if (Build.VERSION.SDK_INT >= 36) {
            capacityLevelExtra = battery.getIntExtra(BatteryManager.EXTRA_CAPACITY_LEVEL,
                    BatteryManager.BATTERY_CAPACITY_LEVEL_UNSUPPORTED);
        }

        int maxCurrUa = battery.getIntExtra("max_charging_current", -1);
        int maxVoltUv = battery.getIntExtra("max_charging_voltage", -1);

        // No stable public SDK contract for SoH: never infer it from a hidden numeric ID.
        if (cycles < 0 || cycles > 100000) cycles = -1;
        String cycleSource = cycles >= 0 ? "Android battery broadcast" : "Not exposed";
        CycleReader.Result fallback = CycleReader.cached();
        if ((cycles < 0 && fallback.count >= 0) || (cycles == 0 && fallback.count > 0)) {
            cycles = fallback.count;
            cycleSource = fallback.source;
        }
        return new BatteryReadings(soc, temp, voltage, health, status, plugged,
                chargeUah, currentNow, currentAvg, energyNwh, chargeTimeMs, cycles, cycleSource,
                chargingStatusExtra, capacityLevelExtra, maxCurrUa, maxVoltUv);
    }

    private static int safeInt(BatteryManager manager, int property) {
        try { return manager.getIntProperty(property); }
        catch (RuntimeException ignored) { return Integer.MIN_VALUE; }
    }

    boolean hasUsableCounter() {
        return chargeUah != Integer.MIN_VALUE && chargeUah > 0 && chargeUah <= 30_000_000;
    }

    boolean isPlugged() {
        return plugged != 0;
    }

    double temperatureC() {
        return tempTenthC == Integer.MIN_VALUE ? Double.NaN : tempTenthC / 10.0;
    }

    double currentNowMa() {
        return currentNowUa == Integer.MIN_VALUE ? Double.NaN : currentNowUa / 1000.0;
    }

    double batterySidePowerW() {
        double signed = signedBatteryPowerW();
        return Double.isNaN(signed) ? Double.NaN : Math.abs(signed);
    }

    double signedBatteryPowerW() {
        return ChargeSpeed.signedWatts(currentNowUa, voltageMv);
    }

    double negotiatedChargerMaxW() {
        return isPlugged() ? ChargeSpeed.negotiatedWatts(maxChargingCurrentUa, maxChargingVoltageUv) : Double.NaN;
    }

    ChargeSpeed.Tier chargeSpeedTier() {
        return ChargeSpeed.classify(isPlugged(), status, currentNowMa(), batterySidePowerW());
    }
}
