package com.securevox.app.speed

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs

/** Reads what [JobMachine.pauseReason] needs from the system. */
object DeviceConditions {
    /** Below this much free space a job pauses: one chunk of segments is tiny, but SQLite and the system need room to work. */
    const val MIN_FREE_BYTES = 100L * 1024 * 1024

    /** Android's own "battery low" line is 15%; below this and unplugged we pause. */
    const val LOW_BATTERY_PERCENT = 15

    fun read(context: Context, onlyWhileCharging: Boolean): JobMachine.Conditions {
        val app = context.applicationContext
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val saver = (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
        return JobMachine.Conditions(
            charging = charging,
            batteryLow = percent <= LOW_BATTERY_PERCENT,
            powerSaver = saver,
            storageLow = freeBytes(app) < MIN_FREE_BYTES,
            onlyWhileCharging = onlyWhileCharging
        )
    }

    fun freeBytes(context: Context): Long = try {
        StatFs(context.filesDir.path).availableBytes
    } catch (e: Exception) {
        try { StatFs(Environment.getDataDirectory().path).availableBytes } catch (e2: Exception) { Long.MAX_VALUE }
    }

    /** PowerManager.THERMAL_STATUS_* (API 29+); 0 (none) where the system does not say. */
    fun thermalStatus(context: Context): Int {
        if (android.os.Build.VERSION.SDK_INT < 29) return Thermal.NONE
        return (context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
    }
}
