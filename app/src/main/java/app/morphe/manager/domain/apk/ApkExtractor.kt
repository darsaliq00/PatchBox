/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.apk

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ExtractableApp(
    val packageName: String,
    val label: String,
    val versionName: String?,
    val isSplit: Boolean,
    val totalSizeBytes: Long
)

/**
 * Extracts installed apps directly from the device as a single `.apk` or a split `.apks` archive.
 */
class ApkExtractor(private val app: Application) {

    suspend fun listApps(): List<ExtractableApp> = withContext(Dispatchers.IO) {
        val pm = app.packageManager
        val installed = runCatching { pm.getInstalledApplications(PackageManager.GET_META_DATA) }
            .getOrDefault(emptyList())

        installed.mapNotNull { info ->
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdated = (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            val launchable = pm.getLaunchIntentForPackage(info.packageName) != null
            if (isSystem && !isUpdated && !launchable) return@mapNotNull null

            val base = File(info.sourceDir)
            if (!base.exists()) return@mapNotNull null
            val splits = info.splitSourceDirs?.map(::File)?.filter { it.exists() }.orEmpty()
            val total = base.length() + splits.sumOf { it.length() }
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
            val version = runCatching { pm.getPackageInfo(info.packageName, 0).versionName }.getOrNull()

            ExtractableApp(
                packageName = info.packageName,
                label = label,
                versionName = version,
                isSplit = splits.isNotEmpty(),
                totalSizeBytes = total
            )
        }.sortedBy { it.label.lowercase() }
    }

    /**
     * Writes the base APK (or a zip of base + split APKs) to [destUri].
     * Returns `true` when written as a split archive, `false` when written as a single APK.
     */
    suspend fun extractToUri(packageName: String, destUri: Uri): Result<Boolean> =
        withContext(Dispatchers.IO) {
            runCatching {
                val info = app.packageManager.getApplicationInfo(packageName, 0)
                val base = File(info.sourceDir)
                require(base.exists()) { "Base APK not readable for $packageName" }
                val splits = info.splitSourceDirs?.map(::File)?.filter { it.exists() }.orEmpty()

                val out = app.contentResolver.openOutputStream(destUri, "wt")
                    ?: error("Could not open export destination")

                out.use { stream ->
                    if (splits.isEmpty()) {
                        base.inputStream().use { input -> input.copyTo(stream, 65536) }
                        false
                    } else {
                        ZipOutputStream(stream).use { zos ->
                            val allFiles = listOf("base.apk" to base) +
                                splits.mapIndexed { idx, file ->
                                    val name = file.name.takeIf { it.endsWith(".apk", true) } ?: "split_$idx.apk"
                                    name to file
                                }
                            val usedNames = mutableSetOf<String>()
                            for ((rawName, file) in allFiles) {
                                var entryName = rawName
                                var n = 1
                                while (!usedNames.add(entryName)) {
                                    entryName = "${n++}_$rawName"
                                }
                                zos.putNextEntry(ZipEntry(entryName))
                                file.inputStream().use { input -> input.copyTo(zos, 65536) }
                                zos.closeEntry()
                            }
                        }
                        true
                    }
                }
            }
        }
}
