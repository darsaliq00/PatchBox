/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.health

import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

data class DeviceHealthStatus(
    val batteryPercent: Int,
    val isCharging: Boolean,
    val temperatureCelsius: Float,
    val isHealthy: Boolean,
    val warnings: List<String>
)

/**
 * Checks device battery level, charging state, and battery temperature so heavy background
 * jobs (like auto-download queues or batch patching) can pause safely when low or hot.
 */
class DeviceHealthGuard(private val app: Application) {

    fun check(
        minBatteryPercent: Int = 20,
        maxTemperatureCelsius: Int = 43
    ): DeviceHealthStatus {
        val intent = runCatching {
            app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else 100

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val rawTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempC = rawTemp / 10f

        val warnings = mutableListOf<String>()
        if (!isCharging && percent < minBatteryPercent) {
            warnings += "Battery is low ($percent% < $minBatteryPercent% minimum)"
        }
        if (tempC > maxTemperatureCelsius) {
            warnings += "Device is warm (${"%.1f".format(tempC)}°C > ${maxTemperatureCelsius}°C limit)"
        }

        return DeviceHealthStatus(
            batteryPercent = percent,
            isCharging = isCharging,
            temperatureCelsius = tempC,
            isHealthy = warnings.isEmpty(),
            warnings = warnings
        )
    }
}
