/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.play

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

data class MicroGStatus(
    val installedPackage: String?,
    val versionName: String?,
    val ignoringBatteryOptimizations: Boolean?
) {
    val isInstalled: Boolean get() = installedPackage != null
}

/**
 * Checks whether a MicroG / GmsCore implementation is installed and exempted from battery
 * optimization (critical for notifications and Google sign-in in patched YouTube/Music apps).
 */
class MicroGHelper(private val app: Application) {

    fun checkStatus(): MicroGStatus {
        val pm = app.packageManager
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        for (pkg in KNOWN_PACKAGES) {
            val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
            if (info != null) {
                val ignoring = runCatching {
                    powerManager?.isIgnoringBatteryOptimizations(pkg)
                }.getOrNull()
                return MicroGStatus(
                    installedPackage = pkg,
                    versionName = info.versionName,
                    ignoringBatteryOptimizations = ignoring
                )
            }
        }
        return MicroGStatus(null, null, null)
    }

    fun openBatteryOptimizationSettings(packageName: String) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { app.startActivity(intent) }.onFailure {
            runCatching { app.startActivity(fallback) }
        }
    }

    companion object {
        val KNOWN_PACKAGES = listOf(
            "app.revanced.android.gms",
            "app.morphe.android.gms",
            "org.microg.gms"
        )
        const val REVANCED_GMSCORE_RELEASES = "https://github.com/ReVanced/GmsCore/releases/latest"
        const val MICROG_RELEASES = "https://github.com/microg/GmsCore/releases/latest"
    }
}
