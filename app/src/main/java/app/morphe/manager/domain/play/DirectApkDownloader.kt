/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.domain.play

import android.os.Build
import android.util.Log
import app.morphe.manager.domain.manager.ApkDownloadSource
import app.morphe.manager.util.APK_EXTENSIONS
import app.morphe.manager.util.LOG_TAG
import app.morphe.manager.util.MORPHE_USER_AGENT
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/** Result of attempting a direct HTTP APK download (direct file URL, GitHub release, or WebView capture). */
sealed interface DirectDownloadResult {
    data class Success(val file: File) : DirectDownloadResult
    data object NotDirect : DirectDownloadResult
    data object Cancelled : DirectDownloadResult
    data class Error(val reason: String) : DirectDownloadResult
}

/**
 * Downloads APKs directly over HTTP when the resolved link points to a downloadable file
 * (`DirectFile`) or a GitHub release, and also streams intercepted downloads from the in-app WebView
 * (preserving WebView cookies, User-Agent, and Referer).
 */
class DirectApkDownloader(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    suspend fun tryDownloadFromUrl(
        url: String,
        outputDir: File,
        fallbackName: String,
        onProgress: (ApkDownloadProgress) -> Unit
    ): DirectDownloadResult = withContext(Dispatchers.IO) {
        when (val source = ApkDownloadSource.from(url)) {
            is ApkDownloadSource.DirectFile -> {
                val fileName = guessFileName(url, null, null, fallbackName)
                downloadWithHeaders(
                    url = url,
                    outputDir = outputDir,
                    fileName = fileName,
                    cookies = null,
                    userAgent = MORPHE_USER_AGENT,
                    referer = null,
                    statusLabel = "Downloading from ${source.host}…",
                    onProgress = onProgress
                )
            }

            is ApkDownloadSource.GitHub -> {
                val assetUrl = resolveGitHubAssetUrl(url, source.release)
                    ?: return@withContext DirectDownloadResult.NotDirect
                val fileName = guessFileName(assetUrl, null, null, fallbackName)
                downloadWithHeaders(
                    url = assetUrl,
                    outputDir = outputDir,
                    fileName = fileName,
                    cookies = null,
                    userAgent = MORPHE_USER_AGENT,
                    referer = url,
                    statusLabel = "Downloading from GitHub…",
                    onProgress = onProgress
                )
            }

            else -> DirectDownloadResult.NotDirect
        }
    }

    suspend fun downloadWithHeaders(
        url: String,
        outputDir: File,
        fileName: String,
        cookies: String?,
        userAgent: String?,
        referer: String?,
        statusLabel: String = "Downloading APK…",
        onProgress: (ApkDownloadProgress) -> Unit
    ): DirectDownloadResult = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val tempFile = File(outputDir, "$safeName.part")
        val targetFile = File(outputDir, safeName)
        val existingBytes = if (tempFile.exists()) tempFile.length() else 0L
        var keepPartOnError = false
        try {
            fun buildRequest(rangeStart: Long): Request = Request.Builder()
                .url(url)
                .apply {
                    if (!userAgent.isNullOrBlank()) header("User-Agent", userAgent)
                    if (!cookies.isNullOrBlank()) header("Cookie", cookies)
                    if (!referer.isNullOrBlank()) header("Referer", referer)
                    if (rangeStart > 0L) header("Range", "bytes=$rangeStart-")
                }
                .get()
                .build()

            var call = okHttpClient.newCall(buildRequest(existingBytes))
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                try {
                    var response = call.execute()
                    if (response.code == 416 && existingBytes > 0L) {
                        response.close()
                        tempFile.delete()
                        call = okHttpClient.newCall(buildRequest(0L))
                        continuation.invokeOnCancellation { call.cancel() }
                        response = call.execute()
                    }
                    response.use { res ->
                        if (!res.isSuccessful) {
                            keepPartOnError = res.code >= 500
                            throw IOException("HTTP ${res.code}")
                        }
                        val contentType = res.header("Content-Type").orEmpty()
                        if (contentType.contains("text/html", ignoreCase = true)) {
                            throw IOException("Server returned a web page instead of an APK")
                        }
                        val resumed = res.code == 206 && existingBytes > 0L
                        val body = res.body
                        val contentLength = body.contentLength().coerceAtLeast(0L)
                        val totalFromRange = res.header("Content-Range")
                            ?.substringAfter('/', "")
                            ?.trim()
                            ?.toLongOrNull()
                        val total = when {
                            resumed && totalFromRange != null -> totalFromRange
                            resumed && contentLength > 0L -> existingBytes + contentLength
                            else -> contentLength
                        }
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                        var readTotal = if (resumed) existingBytes else 0L
                        var lastReport = 0L
                        val effectiveStatus = if (resumed) "Resuming download…" else statusLabel
                        // Keep partial data on transient I/O errors so retrying resumes automatically
                        keepPartOnError = true
                        body.byteStream().use { input ->
                            FileOutputStream(tempFile, resumed).use { output ->
                                while (true) {
                                    if (continuation.isCancelled) {
                                        throw CancellationException("Download cancelled")
                                    }
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    readTotal += read
                                    val now = System.currentTimeMillis()
                                    if (now - lastReport >= PROGRESS_THROTTLE_MS) {
                                        lastReport = now
                                        onProgress(
                                            ApkDownloadProgress(
                                                status = effectiveStatus,
                                                bytesRead = readTotal,
                                                totalBytes = total,
                                                currentFile = 1,
                                                totalFiles = 1
                                            )
                                        )
                                    }
                                }
                                output.flush()
                            }
                        }
                        onProgress(
                            ApkDownloadProgress(
                                status = effectiveStatus,
                                bytesRead = readTotal,
                                totalBytes = if (total > 0L) total else readTotal,
                                currentFile = 1,
                                totalFiles = 1
                            )
                        )
                        continuation.resumeWith(Result.success(Unit))
                    }
                } catch (t: Throwable) {
                    if (!keepPartOnError || t is CancellationException) tempFile.delete()
                    continuation.resumeWith(Result.failure(t))
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            DirectDownloadResult.Success(targetFile)
        } catch (e: CancellationException) {
            tempFile.delete()
            targetFile.delete()
            DirectDownloadResult.Cancelled
        } catch (e: Exception) {
            if (!keepPartOnError) tempFile.delete()
            Log.w(LOG_TAG, "Direct APK download failed for $url (keptPart=$keepPartOnError)", e)
            DirectDownloadResult.Error(e.message ?: "Download failed")
        }
    }

    private fun resolveGitHubAssetUrl(releasePageUrl: String, tag: String?): String? {
        val uri = runCatching { URI(releasePageUrl) }.getOrNull() ?: return null
        val segments = uri.path.orEmpty().trim('/').split('/')
        if (segments.size < 2) return null
        val owner = segments[0]
        val repo = segments[1]
        val apiUrl = if (!tag.isNullOrBlank()) {
            "https://api.github.com/repos/$owner/$repo/releases/tags/$tag"
        } else {
            "https://api.github.com/repos/$owner/$repo/releases/latest"
        }

        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", MORPHE_USER_AGENT)
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val release = json.decodeFromString<GhRelease>(response.body.string())
                val candidates = release.assets.filter { asset ->
                    val ext = asset.name.substringAfterLast('.', "").lowercase()
                    ext in APK_EXTENSIONS
                }
                if (candidates.isEmpty()) return@use null

                // Prefer device ABI match, then universal/nodpi, then first APK asset
                val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().lowercase()
                candidates.firstOrNull { primaryAbi.isNotEmpty() && it.name.lowercase().contains(primaryAbi) }
                    ?: candidates.firstOrNull {
                        val lower = it.name.lowercase()
                        lower.contains("universal") || lower.contains("nodpi") ||
                            (primaryAbi == "arm64-v8a" && lower.contains("arm64"))
                    }
                    ?: candidates.singleOrNull()
                    ?: candidates.first()
                }.let { it?.downloadUrl }
        }.getOrNull()
    }

    fun guessFileName(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        fallbackBase: String
    ): String {
        val fromDisposition = contentDisposition?.let { header ->
            Regex("""filename\*?=(?:UTF-8'')?["']?([^"';]+)""", RegexOption.IGNORE_CASE)
                .find(header)?.groupValues?.getOrNull(1)?.trim()
        }
        val fromUrl = runCatching {
            URI(url).path?.substringAfterLast('/')?.takeIf { it.contains('.') }
        }.getOrNull()

        val raw = fromDisposition?.takeIf { it.isNotBlank() } ?: fromUrl
        if (raw != null) {
            val ext = raw.substringAfterLast('.', "").lowercase()
            if (ext in APK_EXTENSIONS) return raw
        }

        val fallbackExt = when {
            mimeType?.contains("apkm", ignoreCase = true) == true -> "apkm"
            mimeType?.contains("xapk", ignoreCase = true) == true -> "xapk"
            mimeType?.contains("apks", ignoreCase = true) == true -> "apks"
            else -> "apk"
        }
        return "$fallbackBase.$fallbackExt"
    }

    @Serializable
    private data class GhRelease(
        val assets: List<GhAsset> = emptyList()
    )

    @Serializable
    private data class GhAsset(
        val name: String = "",
        @SerialName("browser_download_url")
        val downloadUrl: String = ""
    )

    private companion object {
        const val PROGRESS_THROTTLE_MS = 120L
    }
}
