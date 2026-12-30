/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.*
import app.morphe.manager.MainActivity
import app.morphe.manager.R
import app.morphe.manager.data.platform.Filesystem
import app.morphe.manager.domain.health.DeviceHealthGuard
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.play.PlayDownloadResult
import app.morphe.manager.domain.play.PlayStoreService
import app.morphe.manager.domain.repository.InstalledAppRepository
import app.morphe.manager.domain.repository.OriginalApkRepository
import app.morphe.manager.util.LOG_TAG
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Scheduled background queue that verifies battery & thermal safety, pre-downloads missing stock
 * APKs for patched apps when on Wi-Fi / charging, and posts a notification with a 1-tap
 * Patch Outdated shortcut when ready.
 */
class AutoPatchWorker(
    private val context: Context,
    params: WorkerParameters,
    private val prefs: PreferencesManager,
    private val installedAppRepository: InstalledAppRepository,
    private val originalApkRepository: OriginalApkRepository,
    private val playStoreService: PlayStoreService,
    private val healthGuard: DeviceHealthGuard,
    private val fs: Filesystem
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val forced = inputData.getBoolean(KEY_FORCE_RUN, false)
        if (!prefs.autoPatchQueueEnabled.get() && !forced) {
            return Result.success()
        }
        if (prefs.thermalGuardEnabled.get()) {
            val health = healthGuard.check(
                minBatteryPercent = prefs.minBatteryPercent.get(),
                maxTemperatureCelsius = prefs.maxTempCelsius.get()
            )
            if (!health.isHealthy) {
                Log.w(LOG_TAG, "AutoPatchWorker paused by health guard: ${health.warnings.joinToString()}")
                if (forced) {
                    notifyDeferred(health.warnings.joinToString(" · "))
                }
                return Result.retry()
            }
        }
        if (!prefs.playDownloadEnabled.get()) {
            return Result.success()
        }
        return try {
            val installed = installedAppRepository.getAll().first()
            var downloadedCount = 0
            for (app in installed) {
                val pkg = app.currentPackageName
                val version = app.version
                val cached = runCatching { originalApkRepository.get(pkg) }.getOrNull()
                if (cached == null) {
                    val result = playStoreService.downloadApk(
                        packageName = pkg,
                        versionName = version,
                        deviceVersionCode = null,
                        versionCodes = longArrayOf(),
                        formFactor = null,
                        allowSplitArchive = true,
                        outputDir = fs.uiTempDir,
                        onProgress = {}
                    )
                    if (result is PlayDownloadResult.Success) {
                        downloadedCount++
                    }
                }
            }
            if (downloadedCount > 0) {
                notifyReady(downloadedCount, prefs.autoPatchNotifyBatch.get())
            }
            Log.d(LOG_TAG, "AutoPatchWorker completed (downloaded=$downloadedCount)")
            Result.success()
        } catch (e: Exception) {
            Log.w(LOG_TAG, "AutoPatchWorker failed", e)
            Result.retry()
        }
    }

    private fun notifyReady(count: Int, includeBatchAction: Boolean) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "PatchBox Auto-Download Queue", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_done)
            .setContentTitle("PatchBox queue ready")
            .setContentText("Downloaded $count stock APK(s) — tap to open and patch.")
            .setContentIntent(pi)
            .setAutoCancel(true)
        if (includeBatchAction) {
            val batchIntent = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_BATCH_PATCH
                putExtra(MainActivity.EXTRA_BATCH_OUTDATED_ONLY, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val batchPi = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID + 1,
                batchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Patch outdated", batchPi)
        }
        nm.notify(NOTIFICATION_ID, builder.build())
    }

    private fun notifyDeferred(reason: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "PatchBox Auto-Download Queue", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_done)
            .setContentTitle("PatchBox queue paused")
            .setContentText(reason)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID + 2, notification)
    }

    companion object {
        const val WORK_NAME = "patchbox_auto_patch_queue"
        const val KEY_FORCE_RUN = "force_run"
        private const val CHANNEL_ID = "patchbox_auto_queue"
        private const val NOTIFICATION_ID = 4401

        fun schedule(context: Context, enabled: Boolean, wifiOnly: Boolean, chargingOnly: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresCharging(chargingOnly)
                .build()
            val req = PeriodicWorkRequestBuilder<AutoPatchWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun runNow(context: Context, wifiOnly: Boolean) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<AutoPatchWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_FORCE_RUN to true))
                .build()
            WorkManager.getInstance(context).enqueue(req)
        }
    }
}
