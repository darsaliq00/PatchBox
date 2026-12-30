/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.domain.play

import android.os.Build
import android.util.Log
import app.morphe.manager.domain.history.RunHistoryEntry
import app.morphe.manager.domain.history.RunHistoryStore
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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    private val json: Json,
    private val runHistoryStore: RunHistoryStore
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

    /** Dedicated client with HTTP/2 and wider per-host pooling for faster APKMirror/CDN downloads. */
    private val downloadClient: OkHttpClient by lazy {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 8
        }
        okHttpClient.newBuilder()
            .dispatcher(dispatcher)
            .connectionPool(okhttp3.ConnectionPool(8, 5, java.util.concurrent.TimeUnit.MINUTES))
            .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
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

        if (existingBytes == 0L) {
            val parallelResult = tryParallelDownload(
                url = url,
                outputDir = outputDir,
                safeName = safeName,
                targetFile = targetFile,
                cookies = cookies,
                userAgent = userAgent,
                referer = referer,
                statusLabel = statusLabel,
                onProgress = onProgress
            )
            if (parallelResult != null) return@withContext parallelResult
        }

        downloadSingleStream(
            url = url,
            tempFile = tempFile,
            targetFile = targetFile,
            existingBytes = existingBytes,
            cookies = cookies,
            userAgent = userAgent,
            referer = referer,
            statusLabel = statusLabel,
            onProgress = onProgress
        )
    }

    private suspend fun tryParallelDownload(
        url: String,
        outputDir: File,
        safeName: String,
        targetFile: File,
        cookies: String?,
        userAgent: String?,
        referer: String?,
        statusLabel: String,
        onProgress: (ApkDownloadProgress) -> Unit
    ): DirectDownloadResult? {
        val probeReq = Request.Builder()
            .url(url)
            .applyHeaders(cookies, userAgent, referer)
            .header("Range", "bytes=0-0")
            .get()
            .build()

        val probe = runCatching {
            downloadClient.newCall(probeReq).execute().use { res ->
                if (res.code != 206) return@use null
                val ct = res.header("Content-Type").orEmpty()
                if (ct.contains("text/html", ignoreCase = true)) return@use null
                val total = res.header("Content-Range")
                    ?.substringAfter('/', "")
                    ?.trim()
                    ?.toLongOrNull() ?: return@use null
                if (total < PARALLEL_MIN_BYTES) return@use null
                res.request.url.toString() to total
            }
        }.getOrNull() ?: return null

        val (finalUrl, totalBytes) = probe
        val chunkSize = (totalBytes + PARALLEL_CHUNKS - 1) / PARALLEL_CHUNKS
        val chunkFiles = (0 until PARALLEL_CHUNKS).map { idx ->
            File(outputDir, "$safeName.chunk$idx")
        }
        val readAtomic = java.util.concurrent.atomic.AtomicLong(0L)
        val lastReport = java.util.concurrent.atomic.AtomicLong(0L)
        val startNanos = System.nanoTime()

        return try {
            coroutineScope {
                val jobs = chunkFiles.mapIndexed { idx, chunkFile ->
                    val start = idx * chunkSize
                    val end = minOf(totalBytes - 1, start + chunkSize - 1)
                    async(Dispatchers.IO) {
                        val req = Request.Builder()
                            .url(finalUrl)
                            .applyHeaders(cookies, userAgent, referer)
                            .header("Range", "bytes=$start-$end")
                            .get()
                            .build()
                        val call = downloadClient.newCall(req)
                        suspendCancellableCoroutine<Unit> { cont ->
                            cont.invokeOnCancellation { call.cancel() }
                            try {
                                call.execute().use { res ->
                                    if (res.code != 206) {
                                        throw IOException("Parallel chunk $idx got HTTP ${res.code}")
                                    }
                                    val buffer = ByteArray(STREAM_BUFFER_BYTES)
                                    res.body.byteStream().use { input ->
                                        FileOutputStream(chunkFile).use { output ->
                                            while (true) {
                                                if (cont.isCancelled) throw CancellationException("Cancelled")
                                                val read = input.read(buffer)
                                                if (read == -1) break
                                                output.write(buffer, 0, read)
                                                val totalRead = readAtomic.addAndGet(read.toLong())
                                                val now = System.currentTimeMillis()
                                                val prev = lastReport.get()
                                                if (now - prev >= PROGRESS_THROTTLE_MS && lastReport.compareAndSet(prev, now)) {
                                                    val elapsedSec = ((System.nanoTime() - startNanos) / 1e9).coerceAtLeast(0.05)
                                                    onProgress(
                                                        ApkDownloadProgress(
                                                            status = "$statusLabel (${PARALLEL_CHUNKS}x)",
                                                            bytesRead = totalRead,
                                                            totalBytes = totalBytes,
                                                            currentFile = 1,
                                                            totalFiles = 1,
                                                            speedBytesPerSec = (totalRead / elapsedSec).toLong()
                                                        )
                                                    )
                                                }
                                            }
                                            output.flush()
                                        }
                                    }
                                    val expectedLen = end - start + 1
                                    if (chunkFile.length() != expectedLen) {
                                        throw IOException("Chunk $idx size mismatch")
                                    }
                                }
                                cont.resumeWith(Result.success(Unit))
                            } catch (t: Throwable) {
                                cont.resumeWith(Result.failure(t))
                            }
                        }
                    }
                }
                jobs.forEach { it.await() }
            }

            if (targetFile.exists()) targetFile.delete()
            val mergeBuf = ByteArray(STREAM_BUFFER_BYTES)
            FileOutputStream(targetFile).use { out ->
                for (chunk in chunkFiles) {
                    chunk.inputStream().use { input ->
                        while (true) {
                            val r = input.read(mergeBuf)
                            if (r == -1) break
                            out.write(mergeBuf, 0, r)
                        }
                    }
                    chunk.delete()
                }
                out.flush()
            }
            val elapsedSec = ((System.nanoTime() - startNanos) / 1e9).coerceAtLeast(0.05)
            val avgSpeed = (totalBytes / elapsedSec).toLong()
            onProgress(
                ApkDownloadProgress(
                    status = statusLabel,
                    bytesRead = totalBytes,
                    totalBytes = totalBytes,
                    currentFile = 1,
                    totalFiles = 1,
                    speedBytesPerSec = avgSpeed
                )
            )
            runCatching {
                runHistoryStore.record(
                    RunHistoryEntry(
                        kind = "download",
                        title = safeName,
                        status = "success",
                        sizeBytes = totalBytes,
                        durationMs = (elapsedSec * 1000).toLong(),
                        avgSpeedBytesPerSec = avgSpeed,
                        detail = "${PARALLEL_CHUNKS}x parallel"
                    )
                )
            }
            DirectDownloadResult.Success(targetFile)
        } catch (e: CancellationException) {
            chunkFiles.forEach { it.delete() }
            targetFile.delete()
            DirectDownloadResult.Cancelled
        } catch (e: Exception) {
            chunkFiles.forEach { it.delete() }
            Log.w(LOG_TAG, "Parallel download fell back to single stream for $url: ${e.message}")
            null
        }
    }

    private suspend fun downloadSingleStream(
        url: String,
        tempFile: File,
        targetFile: File,
        existingBytes: Long,
        cookies: String?,
        userAgent: String?,
        referer: String?,
        statusLabel: String,
        onProgress: (ApkDownloadProgress) -> Unit
    ): DirectDownloadResult {
        var keepPartOnError = false
        val startNanos = System.nanoTime()
        return try {
            fun buildRequest(rangeStart: Long): Request = Request.Builder()
                .url(url)
                .applyHeaders(cookies, userAgent, referer)
                .apply {
                    if (rangeStart > 0L) header("Range", "bytes=$rangeStart-")
                }
                .get()
                .build()

            var call = downloadClient.newCall(buildRequest(existingBytes))
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                try {
                    var response = call.execute()
                    if (response.code == 416 && existingBytes > 0L) {
                        response.close()
                        tempFile.delete()
                        call = downloadClient.newCall(buildRequest(0L))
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
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
                        var sessionRead = 0L
                        var readTotal = if (resumed) existingBytes else 0L
                        var lastReport = 0L
                        val effectiveStatus = if (resumed) "Resuming download…" else statusLabel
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
                                    sessionRead += read
                                    val now = System.currentTimeMillis()
                                    if (now - lastReport >= PROGRESS_THROTTLE_MS) {
                                        lastReport = now
                                        val elapsedSec = ((System.nanoTime() - startNanos) / 1e9).coerceAtLeast(0.05)
                                        onProgress(
                                            ApkDownloadProgress(
                                                status = effectiveStatus,
                                                bytesRead = readTotal,
                                                totalBytes = total,
                                                currentFile = 1,
                                                totalFiles = 1,
                                                speedBytesPerSec = (sessionRead / elapsedSec).toLong()
                                            )
                                        )
                                    }
                                }
                                output.flush()
                            }
                        }
                        val elapsedSec = ((System.nanoTime() - startNanos) / 1e9).coerceAtLeast(0.05)
                        onProgress(
                            ApkDownloadProgress(
                                status = effectiveStatus,
                                bytesRead = readTotal,
                                totalBytes = if (total > 0L) total else readTotal,
                                currentFile = 1,
                                totalFiles = 1,
                                speedBytesPerSec = (sessionRead / elapsedSec).toLong()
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
            val elapsedSec = ((System.nanoTime() - startNanos) / 1e9).coerceAtLeast(0.05)
            val totalSize = targetFile.length()
            val avgSpeed = ((totalSize - existingBytes).coerceAtLeast(0L) / elapsedSec).toLong()
            runCatching {
                runHistoryStore.record(
                    RunHistoryEntry(
                        kind = "download",
                        title = targetFile.name,
                        status = "success",
                        sizeBytes = totalSize,
                        durationMs = (elapsedSec * 1000).toLong(),
                        avgSpeedBytesPerSec = avgSpeed,
                        detail = if (existingBytes > 0L) "resumed stream" else "single stream"
                    )
                )
            }
            DirectDownloadResult.Success(targetFile)
        } catch (e: CancellationException) {
            tempFile.delete()
            targetFile.delete()
            DirectDownloadResult.Cancelled
        } catch (e: Exception) {
            if (!keepPartOnError) tempFile.delete()
            Log.w(LOG_TAG, "Direct APK download failed for $url (keptPart=$keepPartOnError)", e)
            runCatching {
                runHistoryStore.record(
                    RunHistoryEntry(
                        kind = "download",
                        title = targetFile.name,
                        status = "failed",
                        detail = e.message ?: "Download failed"
                    )
                )
            }
            DirectDownloadResult.Error(e.message ?: "Download failed")
        }
    }

    private fun Request.Builder.applyHeaders(
        cookies: String?,
        userAgent: String?,
        referer: String?
    ): Request.Builder = apply {
        if (!userAgent.isNullOrBlank()) header("User-Agent", userAgent)
        if (!cookies.isNullOrBlank()) header("Cookie", cookies)
        if (!referer.isNullOrBlank()) header("Referer", referer)
        header("Accept-Encoding", "identity")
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
        const val PARALLEL_CHUNKS = 4
        const val PARALLEL_MIN_BYTES = 4L * 1024L * 1024L // 4 MB
        const val STREAM_BUFFER_BYTES = 64 * 1024 // 64 KB
    }
}
