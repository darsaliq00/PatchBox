/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.play

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import app.morphe.manager.domain.apk.PM
import app.morphe.manager.patcher.split.SplitApkInspector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Result of inspecting and verifying a downloaded APK or split archive before patching. */
data class ApkVerificationResult(
    val file: File,
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long?,
    val fileSizeBytes: Long,
    val sha256: String,
    val certSha256: String?,
    val abis: List<String>,
    val warnings: List<String>
) {
    val hasWarnings: Boolean get() = warnings.isNotEmpty()
}

/**
 * Verifies downloaded APKs and split bundles (`.apks` / `.xapk` / `.apkm`) before patching:
 * checks package name, version name, ABI compatibility, file SHA-256, and signing certificate hash.
 */
class ApkVerifier(
    private val app: Application,
    private val pm: PM
) {
    suspend fun verify(
        file: File,
        expectedPackageName: String? = null,
        expectedVersionName: String? = null,
        tempDir: File = app.cacheDir
    ): ApkVerificationResult = withContext(Dispatchers.IO) {
        val warnings = mutableListOf<String>()
        val sha256 = sha256Of(file)
        val size = file.length()

        if (size <= 0L) {
            warnings += "Downloaded file is empty."
        }

        var actualPkg: String? = null
        var actualVer: String? = null
        var actualCode: Long? = null
        var certSha256: String? = null
        val abis = linkedSetOf<String>()

        try {
            SplitApkInspector.withRepresentativeApk(file, tempDir) { apkFile ->
                val identity = pm.getApkIdentity(apkFile)
                actualPkg = identity?.packageName
                actualVer = identity?.versionName
                actualCode = identity?.versionCode

                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    PackageManager.GET_SIGNING_CERTIFICATES
                } else {
                    @Suppress("DEPRECATION")
                    PackageManager.GET_SIGNATURES
                }
                val info = runCatching {
                    app.packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
                }.getOrNull()
                if (info != null) {
                    if (actualPkg == null) actualPkg = info.packageName
                    if (actualVer == null) actualVer = info.versionName
                    certSha256 = extractCertSha256(info)
                }

                // Collect ABIs from lib/<abi>/ inside APK
                runCatching {
                    ZipFile(apkFile).use { zip ->
                        val entries = zip.entries()
                        while (entries.hasMoreElements()) {
                            val name = entries.nextElement().name
                            if (name.startsWith("lib/")) {
                                val abi = name.removePrefix("lib/").substringBefore('/')
                                if (abi.isNotBlank() && abi != name) abis += abi
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            warnings += "Could not inspect APK archive: ${e.message ?: "invalid archive"}"
        }

        // Also detect ABI split filenames inside split bundles (.apks/.xapk/.apkm)
        if (abis.isEmpty() && !file.name.endsWith(".apk", ignoreCase = true)) {
            runCatching {
                ZipFile(file).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val name = entries.nextElement().name.lowercase()
                        for (abi in KNOWN_ABIS) {
                            val normalized = abi.replace('-', '_')
                            if (name.contains(abi) || name.contains(normalized)) abis += abi
                        }
                    }
                }
            }
        }

        if (!expectedPackageName.isNullOrBlank() && actualPkg != null && actualPkg != expectedPackageName) {
            warnings += "Package mismatch: expected $expectedPackageName, got $actualPkg."
        }
        if (!expectedVersionName.isNullOrBlank() && actualVer != null && actualVer != expectedVersionName) {
            warnings += "Version mismatch: expected $expectedVersionName, got $actualVer."
        }
        if (abis.isNotEmpty()) {
            val supported = Build.SUPPORTED_ABIS.toSet()
            if (abis.none { it in supported }) {
                warnings += "ABI mismatch: APK has ${abis.joinToString()}, device supports ${supported.joinToString()}."
            }
        }

        ApkVerificationResult(
            file = file,
            packageName = actualPkg,
            versionName = actualVer,
            versionCode = actualCode,
            fileSizeBytes = size,
            sha256 = sha256,
            certSha256 = certSha256,
            abis = abis.toList(),
            warnings = warnings
        )
    }

    private fun extractCertSha256(info: android.content.pm.PackageInfo): String? {
        val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return null
            val sigs = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
            sigs?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()?.toByteArray()
        } ?: return null

        val digest = MessageDigest.getInstance("SHA-256").digest(sigBytes)
        return digest.joinToString(":") { "%02X".format(it) }
    }

    private fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Returns an existing cached APK/bundle file in [directory] matching [expectedSha256], if any. */
    suspend fun findDuplicateBySha256(directory: File, expectedSha256: String): File? =
        withContext(Dispatchers.IO) {
            if (!directory.exists() || expectedSha256.isBlank()) return@withContext null
            directory.listFiles()
                ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") }
                ?.firstOrNull { sha256Of(it).equals(expectedSha256, ignoreCase = true) }
        }

    private companion object {
        val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    }
}
