/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.apk

import android.app.Application
import android.net.Uri
import android.util.Log
import app.morphe.manager.domain.manager.KeystoreManager
import app.morphe.manager.util.LOG_TAG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class SplitMergeReport(
    val baseApkName: String,
    val splitsMerged: Int,
    val entriesAdded: Int,
    val outputBytes: Long,
    val signed: Boolean,
    val note: String
)

/**
 * Merges a split APK bundle (`.apks`, `.xapk`, `.apkm`) into a single zip-aligned `.apk` by
 * combining `base.apk` with native libraries, assets, and non-conflicting split resources,
 * stripping stale `META-INF` signatures, and signing with PatchBox's internal keystore.
 */
class SplitApkMerger(
    private val app: Application,
    private val keystoreManager: KeystoreManager
) {
    suspend fun mergeToUri(
        sourceUri: Uri,
        destUri: Uri,
        onStatus: (String) -> Unit = {}
    ): Result<SplitMergeReport> = withContext(Dispatchers.IO) {
        val workDir = File(app.cacheDir, "split_merge_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            onStatus("Extracting split archive…")
            val apks = extractApks(sourceUri, workDir)
            if (apks.isEmpty()) error("No .apk files found inside the selected archive.")

            val baseApk = apks.firstOrNull { it.name.equals("base.apk", ignoreCase = true) }
                ?: apks.filterNot { it.name.startsWith("split_config.", ignoreCase = true) }
                    .maxByOrNull { it.length() }
                ?: apks.maxByOrNull { it.length() }
                ?: error("Could not locate base.apk inside archive.")

            val splits = apks.filterNot { it.absolutePath == baseApk.absolutePath }
            onStatus("Merging ${baseApk.name} + ${splits.size} split(s)…")

            val mergedApk = File(workDir, "merged.apk")
            val seenEntries = mutableSetOf<String>()
            var addedCount = 0

            ZipOutputStream(FileOutputStream(mergedApk)).use { zos ->
                // 1. Copy base.apk entries (skip old signature files)
                ZipFile(baseApk).use { baseZip ->
                    val entries = baseZip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory || isSignatureEntry(entry.name)) continue
                        if (!seenEntries.add(entry.name)) continue
                        copyEntry(baseZip, entry, zos)
                    }
                }

                // 2. Merge native libs, assets, and non-conflicting resources from splits
                for (splitFile in splits) {
                    runCatching {
                        ZipFile(splitFile).use { splitZip ->
                            val entries = splitZip.entries()
                            while (entries.hasMoreElements()) {
                                val entry = entries.nextElement()
                                if (entry.isDirectory || isSignatureEntry(entry.name)) continue
                                if (entry.name == "AndroidManifest.xml" || entry.name == "resources.arsc") continue
                                if (!seenEntries.add(entry.name)) continue
                                copyEntry(splitZip, entry, zos)
                                addedCount++
                            }
                        }
                    }.onFailure {
                        Log.w(LOG_TAG, "Skipping unreadable split ${splitFile.name}", it)
                    }
                }
            }

            onStatus("Signing merged APK…")
            val signed = runCatching {
                keystoreManager.sign(mergedApk)
                true
            }.onFailure {
                Log.w(LOG_TAG, "Failed to sign merged APK", it)
            }.getOrDefault(false)

            onStatus("Saving merged APK…")
            val out = app.contentResolver.openOutputStream(destUri, "wt")
                ?: error("Could not open save destination.")
            out.use { stream ->
                mergedApk.inputStream().use { input -> input.copyTo(stream, 65536) }
            }

            Result.success(
                SplitMergeReport(
                    baseApkName = baseApk.name,
                    splitsMerged = splits.size,
                    entriesAdded = addedCount,
                    outputBytes = mergedApk.length(),
                    signed = signed,
                    note = if (signed) {
                        "Signed with PatchBox keystore. Note: splits that require binary manifest resource tables may still need the standalone Split Installer."
                    } else {
                        "Unsigned output (signing failed). Patch or re-sign before installing."
                    }
                )
            )
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Split APK merge failed", e)
            Result.failure(e)
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private fun extractApks(uri: Uri, outDir: File): List<File> {
        val input = app.contentResolver.openInputStream(uri) ?: error("Could not open selected archive.")
        val apks = mutableListOf<File>()
        var idx = 0
        input.use { raw ->
            ZipInputStream(raw).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                        val safe = entry.name.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
                        val target = File(outDir, if (safe.isNotBlank()) "${idx}_$safe" else "split_$idx.apk")
                        idx++
                        target.outputStream().use { out -> zis.copyTo(out, 65536) }
                        apks += target
                    }
                    zis.closeEntry()
                }
            }
        }
        return apks
    }

    private fun isSignatureEntry(name: String): Boolean {
        val upper = name.uppercase()
        return upper.startsWith("META-INF/") && (
            upper.endsWith(".SF") ||
                upper.endsWith(".RSA") ||
                upper.endsWith(".DSA") ||
                upper.endsWith(".EC") ||
                upper.endsWith(".MF")
            )
    }

    private fun copyEntry(zip: ZipFile, entry: ZipEntry, zos: ZipOutputStream) {
        val data = zip.getInputStream(entry).use { it.readBytes() }
        val keepStored = entry.method == ZipEntry.STORED ||
            entry.name == "resources.arsc" ||
            (entry.name.startsWith("lib/") && entry.name.endsWith(".so"))
        val outEntry = ZipEntry(entry.name).apply {
            if (keepStored) {
                method = ZipEntry.STORED
                size = data.size.toLong()
                compressedSize = data.size.toLong()
                crc = CRC32().apply { update(data) }.value
            } else {
                method = ZipEntry.DEFLATED
            }
        }
        zos.putNextEntry(outEntry)
        zos.write(data)
        zos.closeEntry()
    }
}
