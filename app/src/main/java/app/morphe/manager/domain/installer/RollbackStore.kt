/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.installer

import android.app.Application
import android.os.Build
import android.util.Log
import app.morphe.manager.util.LOG_TAG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class RollbackEntry(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val savedAtMs: Long,
    val sizeBytes: Long,
    val apkPath: String
)

@Serializable
private data class RollbackIndex(
    val entries: List<RollbackEntry> = emptyList()
)

/**
 * Snapshots the previously installed single-APK build of an app right before PatchBox replaces it,
 * enabling 1-tap rollback from PatchBox Tools. Split APKs are skipped to avoid saving partial installs.
 */
class RollbackStore(
    private val app: Application,
    private val json: Json
) {
    private val mutex = Mutex()
    private val dir: File
        get() = File(app.filesDir, "patchbox_rollback")
    private val indexFile: File
        get() = File(dir, "index.json")

    suspend fun snapshotInstalledIfEligible(packageName: String): Boolean = withContext(Dispatchers.IO) {
        if (packageName == app.packageName) return@withContext false
        val pm = app.packageManager
        val info = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull() ?: return@withContext false
        if (!info.splitSourceDirs.isNullOrEmpty()) return@withContext false

        val src = File(info.sourceDir)
        if (!src.exists() || !src.canRead() || src.length() == 0L) return@withContext false

        val pkgInfo = runCatching { pm.getPackageInfo(packageName, 0) }.getOrNull() ?: return@withContext false
        val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(packageName)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }
        val versionName = pkgInfo.versionName ?: versionCode.toString()

        runCatching {
            mutex.withLock {
                dir.mkdirs()
                val safe = packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val dest = File(dir, "$safe.apk")
                val tmp = File(dir, "$safe.apk.tmp")
                src.inputStream().use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out, 65536) }
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                val entry = RollbackEntry(
                    packageName = packageName,
                    label = label,
                    versionName = versionName,
                    versionCode = versionCode,
                    savedAtMs = System.currentTimeMillis(),
                    sizeBytes = dest.length(),
                    apkPath = dest.absolutePath
                )
                val existing = readIndex().filterNot { it.packageName == packageName }
                val updated = (listOf(entry) + existing)
                val kept = updated.take(MAX_BACKUPS)
                updated.drop(MAX_BACKUPS).forEach { File(it.apkPath).delete() }
                writeIndex(kept)
            }
            true
        }.onFailure {
            Log.w(LOG_TAG, "Failed to snapshot rollback APK for $packageName", it)
        }.getOrDefault(false)
    }

    suspend fun list(): List<RollbackEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            readIndex().filter { File(it.apkPath).exists() }
        }
    }

    suspend fun delete(packageName: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val all = readIndex()
            all.filter { it.packageName == packageName }.forEach { File(it.apkPath).delete() }
            writeIndex(all.filterNot { it.packageName == packageName })
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (dir.exists()) dir.deleteRecursively()
        }
    }

    private fun readIndex(): List<RollbackEntry> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<RollbackIndex>(indexFile.readText()).entries
        }.getOrDefault(emptyList())
    }

    private fun writeIndex(entries: List<RollbackEntry>) {
        dir.mkdirs()
        indexFile.writeText(json.encodeToString(RollbackIndex(entries)))
    }

    companion object {
        private const val MAX_BACKUPS = 8
    }
}
