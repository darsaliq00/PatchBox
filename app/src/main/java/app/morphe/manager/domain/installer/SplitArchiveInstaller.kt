/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.installer

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import app.morphe.manager.util.LOG_TAG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume

/**
 * Standalone installer for `.apk`, `.apks`, `.xapk`, and `.apkm` split APK bundles using
 * Android's [PackageInstaller.Session] API directly without needing to patch them first.
 */
class SplitArchiveInstaller(private val app: Application) {

    @SuppressLint("RequestInstallPackagesPolicy")
    suspend fun installFromUri(
        uri: Uri,
        onStatus: (String) -> Unit = {}
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val tempDir = File(app.cacheDir, "split_install_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            onStatus("Reading archive…")
            val apkFiles = extractApks(uri, tempDir)
            if (apkFiles.isEmpty()) error("No .apk files found inside the selected archive.")

            onStatus("Staging ${apkFiles.size} APK file(s)…")
            val installer = app.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val totalSize = apkFiles.sumOf { it.length() }
            if (totalSize > 0L) params.setSize(totalSize)
            val sessionId = installer.createSession(params)

            try {
                installer.openSession(sessionId).use { session ->
                    apkFiles.forEachIndexed { idx, file ->
                        val entryName = file.name.ifBlank { "split_$idx.apk" }
                        session.openWrite(entryName, 0, file.length()).use { out ->
                            file.inputStream().use { input -> input.copyTo(out, 65536) }
                            session.fsync(out)
                        }
                    }

                    onStatus("Waiting for installer confirmation…")
                    val action = "app.morphe.manager.SPLIT_INSTALL_${REQUEST_COUNTER.incrementAndGet()}"
                    val statusResult = awaitCommit(installer, session, sessionId, action)
                    statusResult.getOrThrow()
                }
            } catch (t: Throwable) {
                runCatching { installer.abandonSession(sessionId) }
                throw t
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Standalone split install failed", e)
            Result.failure(e)
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun extractApks(uri: Uri, outDir: File): List<File> {
        val input = app.contentResolver.openInputStream(uri) ?: error("Could not open selected file.")
        val header = ByteArray(4)
        val firstFile = File(outDir, "input.tmp")
        input.use { src ->
            firstFile.outputStream().use { dst -> src.copyTo(dst, 65536) }
        }
        firstFile.inputStream().use { it.read(header) }

        val apks = mutableListOf<File>()
        // Try reading as split archive containing .apk entries first
        var foundNestedApk = false
        runCatching {
            firstFile.inputStream().use { raw ->
                ZipInputStream(raw).use { zis ->
                    var entry = zis.nextEntry
                    var idx = 0
                    while (entry != null) {
                        val name = entry.name.substringAfterLast('/')
                        if (!entry.isDirectory && name.endsWith(".apk", ignoreCase = true)) {
                            foundNestedApk = true
                            val outFile = File(outDir, "${idx++}_${name.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
                            outFile.outputStream().use { out -> zis.copyTo(out, 65536) }
                            apks += outFile
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
        }
        if (foundNestedApk) {
            firstFile.delete()
            return apks
        }
        // Otherwise treat the file itself as a single monolithic APK
        val singleApk = File(outDir, "base.apk")
        firstFile.renameTo(singleApk)
        return listOf(singleApk)
    }

    private suspend fun awaitCommit(
        installer: PackageInstaller,
        session: PackageInstaller.Session,
        sessionId: Int,
        action: String
    ): Result<Unit> = suspendCancellableCoroutine { cont ->
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    if (confirmIntent != null) {
                        confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { app.startActivity(confirmIntent) }
                    }
                    return
                }
                runCatching { app.unregisterReceiver(this) }
                if (!cont.isActive) return
                when (status) {
                    PackageInstaller.STATUS_SUCCESS -> cont.resume(Result.success(Unit))
                    PackageInstaller.STATUS_FAILURE_ABORTED -> cont.resume(Result.failure(Exception("Install cancelled")))
                    else -> {
                        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                            ?: "PackageInstaller error ($status)"
                        cont.resume(Result.failure(Exception(msg)))
                    }
                }
            }
        }

        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(action),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        cont.invokeOnCancellation {
            runCatching { app.unregisterReceiver(receiver) }
            runCatching { installer.abandonSession(sessionId) }
        }

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val callbackIntent = Intent(action).setPackage(app.packageName)
        val pendingIntent = PendingIntent.getBroadcast(app, sessionId, callbackIntent, flags)
        session.commit(pendingIntent.intentSender)
    }

    private companion object {
        val REQUEST_COUNTER = AtomicInteger(1000)
    }
}
