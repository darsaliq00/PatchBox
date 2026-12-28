/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.domain.play

import android.util.Log
import app.morphe.manager.domain.manager.PlayAuthMode
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.util.LOG_TAG
import app.morphe.patcher.patch.FormFactor
import com.aurora.gplayapi.PlayClient
import com.aurora.gplayapi.PlayEndpoints
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.device.DeviceProfile
import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.engine.OkHttpEngine
import com.aurora.gplayapi.model.AppFile
import com.aurora.gplayapi.model.Delivery
import com.aurora.gplayapi.model.Restriction
import com.aurora.gplayapi.session.AuthSessionSource
import com.aurora.gplayapi.session.AuthenticatedSession
import com.aurora.gplayapi.session.DefaultPlaySessions
import com.aurora.gplayapi.session.SessionFactory
import com.aurora.gplayapi.session.TokenType
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.coroutines.coroutineContext

/** Progress snapshot emitted while downloading APK(s) inside the app. */
data class ApkDownloadProgress(
    val status: String,
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L,
    val currentFile: Int = 0,
    val totalFiles: Int = 0,
    val speedBytesPerSec: Long = 0L
)

/** One APK file entry reported by Google Play delivery inspection. */
data class PlayInspectFile(
    val name: String,
    val type: String,
    val sizeBytes: Long
)

/** Metadata returned by [PlayStoreService.inspectApp] without downloading the APK. */
data class PlayInspectInfo(
    val packageName: String,
    val versionCode: Long,
    val isSplit: Boolean,
    val files: List<PlayInspectFile>,
    val totalSizeBytes: Long
)

/** Outcome of attempting to fetch an APK from Google Play via Aurora OSS gplayapi. */
sealed interface PlayDownloadResult {
    data class Success(
        val file: File,
        val versionCode: Long,
        val isSplit: Boolean
    ) : PlayDownloadResult

    /** Google Play returned split APKs, but the patch bundle requires a monolithic APK. */
    data class SplitNotAllowed(val versionCode: Long) : PlayDownloadResult

    /** App or requested versionCode could not be delivered by Play. */
    data class Unavailable(val reason: String) : PlayDownloadResult

    /** Authentication failed (bad/expired session or account rejected). */
    data class AuthError(val reason: String) : PlayDownloadResult

    /** Caller cancelled the download. */
    data object Cancelled : PlayDownloadResult

    /** Network or unexpected error. */
    data class Error(val reason: String) : PlayDownloadResult
}

/** Result of signing in with a Google account or verifying an existing session. */
sealed interface PlayAuthResult {
    data class Success(val email: String) : PlayAuthResult
    data class Error(val reason: String) : PlayAuthResult
}

/**
 * Built-in Google Play APK downloader backed by Aurora OSS `gplayapi` 4.x.
 *
 * Supports both:
 * - **Anonymous mode**: direct Play checkin with no Google account or external dispenser server.
 * - **Account mode**: signed-in Google account session (persisted as JSON with its AAS token).
 */
class PlayStoreService(
    private val okHttpClient: OkHttpClient,
    private val prefs: PreferencesManager,
    private val json: Json
) {
    private val engine = OkHttpEngine(okHttpClient)
    private val sessionFactory = SessionFactory(engine)
    private val sessionMutex = Mutex()

    @Volatile
    private var cachedAuthSession: AuthenticatedSession? = null

    @Volatile
    private var activeProfileOverride: DeviceProfile? = null

    private val defaultLocale: Locale
        get() = Locale.getDefault().takeIf { it.language.isNotBlank() && it.country.isNotBlank() }
            ?: Locale.US

    private val sessions = DefaultPlaySessions(
        engine = engine,
        device = { activeProfileOverride ?: selectedDeviceProfile() },
        locale = { defaultLocale },
        authenticated = AuthSessionSource {
            if (prefs.playAuthMode.getBlocking() == PlayAuthMode.ACCOUNT) {
                loadCachedAuthSession()
            } else {
                null
            }
        }
    )

    private val client = PlayClient(engine, sessions)

    fun availableDeviceProfiles(): List<DeviceProfile> = DeviceRegistry.available()

    fun selectedDeviceProfile(): DeviceProfile {
        val id = prefs.playDeviceProfileId.getBlocking()
        return DeviceRegistry.byId(id) ?: DeviceRegistry.default
    }

    private fun profileFor(formFactor: FormFactor?): DeviceProfile = when (formFactor) {
        FormFactor.TV -> DeviceRegistry.byId(TV_PROFILE_ID) ?: selectedDeviceProfile()
        else -> selectedDeviceProfile()
    }

    private fun loadCachedAuthSession(): AuthenticatedSession? {
        cachedAuthSession?.let { return it }
        val raw = prefs.playSessionJson.getBlocking()
        if (raw.isBlank()) return null
        return runCatching {
            json.decodeFromString<AuthenticatedSession>(raw)
        }.onFailure {
            Log.w(LOG_TAG, "Failed to decode cached Play session", it)
        }.getOrNull()?.also { cachedAuthSession = it }
    }

    /**
     * Exchanges an `oauth_token` captured from `accounts.google.com/EmbeddedSetup` for a long-lived
     * AAS token, mints a Play [AuthenticatedSession], and persists it in [prefs].
     */
    suspend fun signInWithOAuth(email: String, oauthToken: String): PlayAuthResult =
        withContext(Dispatchers.IO) {
            try {
                val trimmedEmail = email.trim()
                require(trimmedEmail.isNotBlank()) { "Email address is required" }
                require(oauthToken.isNotBlank()) { "OAuth token is missing" }

                val device = selectedDeviceProfile()
                val locale = defaultLocale
                val aasToken = exchangeOAuthForAas(trimmedEmail, oauthToken.trim(), device, locale)
                authenticateAndPersist(trimmedEmail, aasToken, device, locale)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(LOG_TAG, "Google Play OAuth sign-in failed", e)
                PlayAuthResult.Error(e.message ?: "Sign-in failed")
            }
        }

    /**
     * Signs in directly with an existing Google AAS token (`aas_et/...`) and persists the session.
     */
    suspend fun signInWithAasToken(email: String, aasToken: String): PlayAuthResult =
        withContext(Dispatchers.IO) {
            try {
                val trimmedEmail = email.trim()
                val trimmedToken = aasToken.trim()
                require(trimmedEmail.isNotBlank()) { "Email address is required" }
                require(trimmedToken.isNotBlank()) { "AAS token is required" }

                authenticateAndPersist(trimmedEmail, trimmedToken, selectedDeviceProfile(), defaultLocale)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(LOG_TAG, "Google Play AAS sign-in failed", e)
                PlayAuthResult.Error(e.message ?: "Sign-in failed")
            }
        }

    private suspend fun authenticateAndPersist(
        email: String,
        aasToken: String,
        device: DeviceProfile,
        locale: Locale
    ): PlayAuthResult = sessionMutex.withLock {
        val session = sessionFactory.authenticate(
            email = email,
            token = aasToken,
            tokenType = TokenType.AAS,
            device = device,
            locale = locale
        )
        cachedAuthSession = session
        prefs.playAccountEmail.update(email)
        prefs.playAasToken.update(aasToken)
        prefs.playSessionJson.update(json.encodeToString(session))
        prefs.playAuthMode.update(PlayAuthMode.ACCOUNT)
        PlayAuthResult.Success(email)
    }

    /** Validates the stored account session (or tests an anonymous checkin in anonymous mode). */
    suspend fun verifySession(): PlayAuthResult = withContext(Dispatchers.IO) {
        try {
            val mode = prefs.playAuthMode.get()
            if (mode == PlayAuthMode.ANONYMOUS) {
                activeProfileOverride = null
                sessions.invalidateAnonymous()
                sessions.session()
                return@withContext PlayAuthResult.Success("Anonymous")
            }

            val current = loadCachedAuthSession()
                ?: return@withContext PlayAuthResult.Error("No saved Google account session")
            val device = selectedDeviceProfile()
            val valid = sessionFactory.validate(current, expectedDevice = device)
            if (valid) {
                PlayAuthResult.Success(current.email)
            } else {
                val refreshed = refreshAccountSession(device)
                if (refreshed != null) {
                    PlayAuthResult.Success(refreshed.email)
                } else {
                    PlayAuthResult.Error("Session expired. Please sign in again.")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Play session verification failed", e)
            PlayAuthResult.Error(e.message ?: "Verification failed")
        }
    }

    /** Clears saved Google account credentials and switches back to anonymous mode. */
    suspend fun signOut() {
        sessionMutex.withLock {
            cachedAuthSession = null
            prefs.playAccountEmail.update("")
            prefs.playAasToken.update("")
            prefs.playSessionJson.update("")
            prefs.playAuthMode.update(PlayAuthMode.ANONYMOUS)
            sessions.invalidateAnonymous()
        }
    }

    /**
     * Resolves delivery metadata for [packageName] (and optional [versionCode]) without
     * downloading the files, returning split names and sizes for inspection.
     */
    suspend fun inspectApp(
        packageName: String,
        versionCode: Long? = null,
        formFactor: FormFactor? = null
    ): Result<PlayInspectInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPkg = packageName.trim()
            require(cleanPkg.isNotBlank()) { "Package name is required" }
            val targetProfile = profileFor(formFactor)
            activeProfileOverride = targetProfile
            val authMode = prefs.playAuthMode.get()
            if (authMode == PlayAuthMode.ACCOUNT && loadCachedAuthSession() == null) {
                error("Google account mode is selected, but you are not signed in.")
            }
            val code = versionCode?.takeIf { it > 0L }
                ?: lookupLatestVersionCode(cleanPkg)
                ?: error("App not found or unavailable on Google Play.")
            when (val attempt = tryResolveDelivery(cleanPkg, code, targetProfile, authMode)) {
                is DeliveryAttempt.Ok -> {
                    val apkFiles = attempt.delivery.files.filter {
                        (it.type == AppFile.Type.BASE || it.type == AppFile.Type.SPLIT) && it.url.isNotBlank()
                    }
                    if (apkFiles.isEmpty()) error("Google Play returned no APK files for build $code.")
                    val isSplit = apkFiles.size > 1 || apkFiles.any { it.type == AppFile.Type.SPLIT }
                    val items = apkFiles.map { f ->
                        PlayInspectFile(
                            name = f.name.ifBlank { f.type.name.lowercase() },
                            type = f.type.name,
                            sizeBytes = f.size.coerceAtLeast(0L)
                        )
                    }
                    PlayInspectInfo(
                        packageName = cleanPkg,
                        versionCode = code,
                        isSplit = isSplit,
                        files = items,
                        totalSizeBytes = items.sumOf { it.sizeBytes }
                    )
                }
                is DeliveryAttempt.Unavailable -> error(attempt.reason)
                is DeliveryAttempt.AuthFailed -> error(attempt.reason)
            }
        }
    }

    private suspend fun refreshAccountSession(device: DeviceProfile): AuthenticatedSession? =
        sessionMutex.withLock {
            val email = prefs.playAccountEmail.get()
            val aas = prefs.playAasToken.get()
            if (email.isBlank() || aas.isBlank()) return@withLock null
            return@withLock runCatching {
                val fresh = sessionFactory.authenticate(
                    email = email,
                    token = aas,
                    tokenType = TokenType.AAS,
                    device = device,
                    locale = defaultLocale
                )
                cachedAuthSession = fresh
                prefs.playSessionJson.update(json.encodeToString(fresh))
                fresh
            }.onFailure {
                Log.w(LOG_TAG, "Failed to refresh Play account session", it)
            }.getOrNull()
        }

    /**
     * Resolves and downloads [packageName] at the matching build code from Google Play.
     *
     * Tries [deviceVersionCode] first, then any remaining [versionCodes]. When neither is given
     * (e.g. a bundle that accepts any version), fetches Play's latest `versionCode` for the app.
     */
    suspend fun downloadApk(
        packageName: String,
        versionName: String?,
        deviceVersionCode: Long?,
        versionCodes: LongArray,
        formFactor: FormFactor?,
        allowSplitArchive: Boolean,
        outputDir: File,
        onProgress: (ApkDownloadProgress) -> Unit
    ): PlayDownloadResult = withContext(Dispatchers.IO) {
        val workDir = File(outputDir, "play_dl_${System.currentTimeMillis()}").apply { mkdirs() }
        var deliveredFile: File? = null
        try {
            val targetProfile = profileFor(formFactor)
            activeProfileOverride = targetProfile
            val authMode = prefs.playAuthMode.get()

            if (authMode == PlayAuthMode.ACCOUNT && loadCachedAuthSession() == null) {
                return@withContext PlayDownloadResult.AuthError(
                    "Google account mode is selected, but you are not signed in."
                )
            }

            // Ensure account session matches current profile if TV overrides it
            onProgress(
                ApkDownloadProgress(
                    status = if (authMode == PlayAuthMode.ACCOUNT) {
                        "Connecting to Google Play…"
                    } else {
                        "Connecting anonymously to Google Play…"
                    }
                )
            )

            val candidateCodes = buildList {
                deviceVersionCode?.takeIf { it > 0L }?.let(::add)
                versionCodes.forEach { if (it > 0L && it !in this) add(it) }
            }.ifEmpty {
                val latestCode = lookupLatestVersionCode(packageName)
                    ?: return@withContext PlayDownloadResult.Unavailable(
                        "App not found or unavailable on Google Play."
                    )
                listOf(latestCode)
            }

            var resolvedCode = 0L
            var delivery: Delivery? = null
            var lastReason = "Requested version is not available on Google Play."

            for (code in candidateCodes) {
                coroutineContext.ensureActive()
                onProgress(ApkDownloadProgress(status = "Requesting build $code from Google Play…"))
                val attempt = tryResolveDelivery(packageName, code, targetProfile, authMode)
                when (attempt) {
                    is DeliveryAttempt.Ok -> {
                        delivery = attempt.delivery
                        resolvedCode = code
                        break
                    }
                    is DeliveryAttempt.Unavailable -> {
                        lastReason = attempt.reason
                    }
                    is DeliveryAttempt.AuthFailed -> {
                        return@withContext PlayDownloadResult.AuthError(attempt.reason)
                    }
                }
            }

            val resolvedDelivery = delivery
                ?: return@withContext PlayDownloadResult.Unavailable(lastReason)

            val apkFiles = resolvedDelivery.files.filter {
                (it.type == AppFile.Type.BASE || it.type == AppFile.Type.SPLIT) && it.url.isNotBlank()
            }
            if (apkFiles.isEmpty()) {
                return@withContext PlayDownloadResult.Unavailable("Google Play returned no APK files.")
            }

            val isSplit = apkFiles.size > 1 || apkFiles.any { it.type == AppFile.Type.SPLIT }
            if (isSplit && !allowSplitArchive) {
                return@withContext PlayDownloadResult.SplitNotAllowed(resolvedCode)
            }

            val cookieHeader = resolvedDelivery.downloadAuthCookies
                .takeIf { it.isNotEmpty() }
                ?.joinToString("; ") { "${it.name}=${it.value}" }

            val totalBytes = apkFiles.sumOf { it.size.coerceAtLeast(0L) }
            var completedBytes = 0L
            val partFiles = mutableListOf<Pair<String, File>>()

            apkFiles.forEachIndexed { index, appFile ->
                coroutineContext.ensureActive()
                val safeName = appFile.name
                    .ifBlank { if (appFile.type == AppFile.Type.BASE) "base.apk" else "split_$index.apk" }
                    .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
                val dest = File(workDir, "${index}_$safeName")

                streamFile(
                    url = appFile.url,
                    cookieHeader = cookieHeader,
                    destination = dest
                ) { readForFile ->
                    onProgress(
                        ApkDownloadProgress(
                            status = if (apkFiles.size > 1) {
                                "Downloading from Google Play (${index + 1}/${apkFiles.size})…"
                            } else {
                                "Downloading from Google Play…"
                            },
                            bytesRead = completedBytes + readForFile,
                            totalBytes = totalBytes,
                            currentFile = index + 1,
                            totalFiles = apkFiles.size
                        )
                    )
                }
                completedBytes += dest.length()
                partFiles += safeName to dest
            }

            val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val safeVer = (versionName ?: resolvedCode.toString()).replace(Regex("[^a-zA-Z0-9._-]"), "_")

            outputDir.mkdirs()
            val finalFile = if (!isSplit) {
                val target = File(outputDir, "${safePkg}-${safeVer}.apk")
                if (target.exists()) target.delete()
                val single = partFiles.first().second
                if (!single.renameTo(target)) {
                    single.copyTo(target, overwrite = true)
                    single.delete()
                }
                target
            } else {
                onProgress(
                    ApkDownloadProgress(
                        status = "Packaging ${partFiles.size} split APKs…",
                        bytesRead = completedBytes,
                        totalBytes = completedBytes,
                        currentFile = partFiles.size,
                        totalFiles = partFiles.size
                    )
                )
                val target = File(outputDir, "${safePkg}-${safeVer}.apks")
                if (target.exists()) target.delete()
                packSplitArchive(partFiles, target)
                target
            }

            deliveredFile = finalFile
            PlayDownloadResult.Success(
                file = finalFile,
                versionCode = resolvedCode,
                isSplit = isSplit
            )
        } catch (e: CancellationException) {
            deliveredFile?.delete()
            PlayDownloadResult.Cancelled
        } catch (e: Exception) {
            deliveredFile?.delete()
            Log.w(LOG_TAG, "Play Store APK download failed for $packageName", e)
            PlayDownloadResult.Error(e.message ?: "Download from Google Play failed")
        } finally {
            activeProfileOverride = null
            workDir.deleteRecursively()
        }
    }

    private suspend fun lookupLatestVersionCode(packageName: String): Long? {
        return try {
            val app = client.apps.details(packageName)
            if (app.restriction == Restriction.UNAVAILABLE_COUNTRY) {
                null
            } else {
                app.versionCode.takeIf { it > 0L }
            }
        } catch (e: PlayException) {
            Log.w(LOG_TAG, "Play app details lookup failed for $packageName: $e")
            null
        }
    }

    private sealed interface DeliveryAttempt {
        data class Ok(val delivery: Delivery) : DeliveryAttempt
        data class Unavailable(val reason: String) : DeliveryAttempt
        data class AuthFailed(val reason: String) : DeliveryAttempt
    }

    private suspend fun tryResolveDelivery(
        packageName: String,
        versionCode: Long,
        device: DeviceProfile,
        authMode: PlayAuthMode,
        retried: Boolean = false
    ): DeliveryAttempt = try {
        val delivery = client.delivery.resolveDelivery(
            packageName = packageName,
            versionCode = versionCode,
            offerType = 1
        )
        DeliveryAttempt.Ok(delivery)
    } catch (e: PlayException.Unauthorized) {
        if (!retried) {
            if (authMode == PlayAuthMode.ANONYMOUS) {
                sessions.invalidateAnonymous()
                return tryResolveDelivery(packageName, versionCode, device, authMode, retried = true)
            } else if (refreshAccountSession(device) != null) {
                return tryResolveDelivery(packageName, versionCode, device, authMode, retried = true)
            }
        }
        DeliveryAttempt.AuthFailed("Google Play rejected authentication: ${e.reason}")
    } catch (e: PlayException.AppNotPurchased) {
        DeliveryAttempt.Unavailable("Not available for this account/region (${e.reason}).")
    } catch (e: PlayException.AppNotSupported) {
        DeliveryAttempt.Unavailable("Build not supported for this device profile (${e.reason}).")
    } catch (e: PlayException.AppRemoved) {
        DeliveryAttempt.Unavailable("App removed from Google Play.")
    } catch (e: PlayException.NoFilesAvailable) {
        DeliveryAttempt.Unavailable("Google Play returned no files for build $versionCode.")
    } catch (e: PlayException.NotFound) {
        DeliveryAttempt.Unavailable("Build $versionCode is not available on Google Play.")
    } catch (e: PlayException.RateLimited) {
        DeliveryAttempt.Unavailable("Google Play rate limited this request. Try again later.")
    } catch (e: PlayException) {
        DeliveryAttempt.Unavailable(e.message ?: "Google Play error")
    }

    private suspend fun streamFile(
        url: String,
        cookieHeader: String?,
        destination: File,
        onBytes: (Long) -> Unit
    ) {
        val request = Request.Builder()
            .url(url)
            .apply {
                if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader)
            }
            .get()
            .build()

        val call = okHttpClient.newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} while downloading APK")
                    }
                    val body = response.body
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                    var readTotal = 0L
                    var lastReport = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(destination).use { output ->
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
                                    onBytes(readTotal)
                                }
                            }
                            output.flush()
                        }
                    }
                    onBytes(readTotal)
                    continuation.resumeWith(Result.success(Unit))
                }
            } catch (t: Throwable) {
                destination.delete()
                continuation.resumeWith(Result.failure(t))
            }
        }
    }

    private fun packSplitArchive(parts: List<Pair<String, File>>, output: File) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(output))).use { zip ->
            val usedNames = mutableSetOf<String>()
            for ((rawName, file) in parts) {
                var entryName = rawName
                var counter = 1
                while (!usedNames.add(entryName)) {
                    entryName = "${rawName.removeSuffix(".apk")}_$counter.apk"
                    counter++
                }
                val crc = CRC32()
                file.inputStream().use { input ->
                    val buf = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        crc.update(buf, 0, n)
                    }
                }
                val entry = ZipEntry(entryName).apply {
                    method = ZipEntry.STORED
                    size = file.length()
                    compressedSize = file.length()
                    this.crc = crc.value
                }
                zip.putNextEntry(entry)
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * Exchanges an `oauth_token` from `accounts.google.com/EmbeddedSetup` for a long-lived AAS token
     * against Google's `/auth` endpoint (mirroring Aurora Store / gplayapi's AuthParams).
     */
    private fun exchangeOAuthForAas(
        email: String,
        oauthToken: String,
        device: DeviceProfile,
        locale: Locale
    ): String {
        val sdkInt = device.property("Build.VERSION.SDK_INT") ?: "35"
        val gsfVersion = device.property("GSF.version") ?: "240000000"
        val buildDevice = device.property("Build.DEVICE") ?: "tegu"
        val buildId = device.property("Build.ID") ?: "BP1A.250305.019"

        val url = PlayEndpoints.URL_AUTH.toHttpUrl().newBuilder()
            .addQueryParameter("sdk_version", sdkInt)
            .addQueryParameter("Email", email)
            .addQueryParameter("google_play_services_version", gsfVersion)
            .addQueryParameter("device_country", locale.country.lowercase(Locale.ROOT))
            .addQueryParameter("lang", locale.language.lowercase(Locale.ROOT))
            .addQueryParameter("callerSig", GMS_SIGNING_CERT_SHA1)
            .addQueryParameter("service", "ac2dm")
            .addQueryParameter("add_account", "1")
            .addQueryParameter("get_accountid", "1")
            .addQueryParameter("ACCESS_TOKEN", "1")
            .addQueryParameter("callerPkg", "com.google.android.gms")
            .addQueryParameter("Token", oauthToken)
            .addQueryParameter("droidguard_results", "null")
            .build()

        val request = Request.Builder()
            .url(url)
            .header("app", "com.android.vending")
            .header("User-Agent", "GoogleAuth/1.4 ($buildDevice $buildId)")
            .post(ByteArray(0).toRequestBody(null))
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                throw IOException("Google rejected OAuth exchange (HTTP ${response.code})")
            }
            val map = body.lineSequence()
                .filter { it.contains('=') }
                .associate { line ->
                    val idx = line.indexOf('=')
                    line.substring(0, idx) to line.substring(idx + 1)
                }
            return map["Auth"]?.takeIf { it.isNotBlank() }
                ?: map["Token"]?.takeIf { it.isNotBlank() }
                ?: throw IOException(map["Error"] ?: "Google did not return an AAS token")
        }
    }

    private companion object {
        const val TV_PROFILE_ID = "bravia_vu2"
        const val GMS_SIGNING_CERT_SHA1 = "38918a453d07199354f8b19af05ec6562ced5788"
        const val PROGRESS_THROTTLE_MS = 120L
    }
}
