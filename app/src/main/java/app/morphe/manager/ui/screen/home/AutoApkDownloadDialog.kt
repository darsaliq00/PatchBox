/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.home

import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.data.platform.Filesystem
import app.morphe.manager.domain.bundles.BundledAppTarget
import app.morphe.manager.domain.bundles.PatchSourceHeaders
import app.morphe.manager.domain.manager.DownloadUrlResolver
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.play.ApkDownloadProgress
import app.morphe.manager.domain.play.ApkVerificationResult
import app.morphe.manager.domain.play.ApkVerifier
import app.morphe.manager.domain.play.DirectApkDownloader
import app.morphe.manager.domain.play.DirectDownloadResult
import app.morphe.manager.domain.play.PlayDownloadResult
import app.morphe.manager.domain.play.PlayStoreService
import app.morphe.manager.ui.screen.shared.*
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Open_in_new
import com.composables.icons.materialsymbols.rounded.Public
import com.composables.icons.materialsymbols.rounded.Refresh
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private sealed interface AutoDownloadUiState {
    data class Working(val progress: ApkDownloadProgress) : AutoDownloadUiState
    data class VerificationWarning(val result: ApkVerificationResult) : AutoDownloadUiState
    data class FallbackReady(val url: String, val reason: String?) : AutoDownloadUiState
    data class Failed(val reason: String, val fallbackUrl: String?) : AutoDownloadUiState
}

/**
 * Automatic APK download dialog:
 * 1. Tries Google Play via [PlayStoreService] (anonymous or signed-in Google account) for the exact build code.
 * 2. Falls back to resolving the download link via [DownloadUrlResolver] and accelerated 4x parallel HTTP download.
 * 3. Falls back to [InAppWebViewDialog] for web pages (e.g. APKMirror, Uptodown, APKCube) so downloads stay in PatchBox.
 * 4. Verifies package name, version, ABI, and SHA-256 via [ApkVerifier] before handing off to patching.
 */
@Composable
fun DialogHostScope.AutoApkDownloadDialog(
    appName: String,
    packageName: String?,
    requestedVersion: String?,
    compatible: List<BundledAppTarget>,
    target: BundledAppTarget?,
    allowSplitArchive: Boolean,
    patchSources: suspend () -> PatchSourceHeaders?,
    onApkDownloaded: (Uri) -> Unit,
    onDismiss: () -> Unit,
    prefs: PreferencesManager = koinInject(),
    playStoreService: PlayStoreService = koinInject(),
    directDownloader: DirectApkDownloader = koinInject(),
    downloadUrlResolver: DownloadUrlResolver = koinInject(),
    apkVerifier: ApkVerifier = koinInject(),
    filesystem: Filesystem = koinInject()
) {
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val playEnabled by prefs.playDownloadEnabled.getAsState()
    val autoWebView by prefs.autoFallbackToWebView.getAsState()
    val mirrorOrderRaw by prefs.mirrorFallbackOrder.getAsState()

    var attempt by remember { mutableIntStateOf(0) }
    var state by remember {
        mutableStateOf<AutoDownloadUiState>(
            AutoDownloadUiState.Working(ApkDownloadProgress(status = "Preparing download…"))
        )
    }
    var webViewUrl by remember { mutableStateOf<String?>(null) }

    suspend fun verifyAndDeliver(file: File) {
        state = AutoDownloadUiState.Working(ApkDownloadProgress(status = "Verifying APK…"))
        val verification = apkVerifier.verify(
            file = file,
            expectedPackageName = packageName,
            expectedVersionName = requestedVersion,
            tempDir = filesystem.uiTempDir
        )
        if (verification.hasWarnings) {
            state = AutoDownloadUiState.VerificationWarning(verification)
        } else {
            onApkDownloaded(Uri.fromFile(file))
        }
    }

    val fallbackFileName = remember(packageName, requestedVersion) {
        val pkg = (packageName ?: "app").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val ver = (requestedVersion ?: "latest").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        "${pkg}-${ver}"
    }

    LaunchedEffect(attempt, packageName, requestedVersion) {
        var playSkipReason: String? = null

        try {
            // 1. Try Google Play (Aurora / gplayapi) for exact build code
            if (playEnabled && packageName != null) {
                val forVersion = compatible.filter { it.target.version == requestedVersion }
                val versionCodes = forVersion
                    .flatMap { it.buildCodes.orEmpty() }
                    .distinct()
                    .map(Int::toLong)
                    .toLongArray()
                val deviceVersionCode = forVersion
                    .firstNotNullOfOrNull { it.abiBuild(Build.SUPPORTED_ABIS) }
                    ?.versionCode
                    ?.toLong()
                val formFactor = forVersion.ifEmpty { compatible }
                    .firstNotNullOfOrNull { it.formFactor }

                val playResult = playStoreService.downloadApk(
                    packageName = packageName,
                    versionName = requestedVersion,
                    deviceVersionCode = deviceVersionCode,
                    versionCodes = versionCodes,
                    formFactor = formFactor,
                    allowSplitArchive = allowSplitArchive,
                    outputDir = filesystem.uiTempDir,
                    onProgress = { progress ->
                        state = AutoDownloadUiState.Working(progress)
                    }
                )

                when (playResult) {
                    is PlayDownloadResult.Success -> {
                        verifyAndDeliver(playResult.file)
                        return@LaunchedEffect
                    }
                    is PlayDownloadResult.Cancelled -> return@LaunchedEffect
                    is PlayDownloadResult.SplitNotAllowed -> {
                        playSkipReason = "Play Store only offers split APKs for this build, but this patch bundle requires a single APK."
                    }
                    is PlayDownloadResult.Unavailable -> playSkipReason = playResult.reason
                    is PlayDownloadResult.AuthError -> playSkipReason = playResult.reason
                    is PlayDownloadResult.Error -> playSkipReason = playResult.reason
                }
            }

            // 2. Resolve fallback URL and try direct HTTP download (DirectFile / GitHub releases)
            if (packageName == null) {
                state = AutoDownloadUiState.Failed(
                    reason = playSkipReason ?: "No package name available to download automatically.",
                    fallbackUrl = null
                )
                return@LaunchedEffect
            }

            state = AutoDownloadUiState.Working(
                ApkDownloadProgress(status = playSkipReason?.let { "$it\nFinding fallback link…" } ?: "Finding download link…")
            )
            val resolvedUrl = downloadUrlResolver.resolve(
                packageName = packageName,
                version = requestedVersion,
                patchSources = patchSources(),
                target = target
            )

            val directResult = directDownloader.tryDownloadFromUrl(
                url = resolvedUrl,
                outputDir = filesystem.uiTempDir,
                fallbackName = fallbackFileName,
                onProgress = { progress ->
                    state = AutoDownloadUiState.Working(progress)
                }
            )

            when (directResult) {
                is DirectDownloadResult.Success -> {
                    verifyAndDeliver(directResult.file)
                    return@LaunchedEffect
                }
                is DirectDownloadResult.Cancelled -> return@LaunchedEffect
                is DirectDownloadResult.Error -> {
                    val combined = listOfNotNull(playSkipReason, directResult.reason).joinToString(" ")
                    state = AutoDownloadUiState.FallbackReady(url = resolvedUrl, reason = combined)
                }
                DirectDownloadResult.NotDirect -> {
                    state = AutoDownloadUiState.FallbackReady(url = resolvedUrl, reason = playSkipReason)
                    if (autoWebView) {
                        webViewUrl = resolvedUrl
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state = AutoDownloadUiState.Failed(
                reason = e.message ?: "Automatic download failed.",
                fallbackUrl = null
            )
        }
    }

    webViewUrl?.let { url ->
        InAppWebViewDialog(
            initialUrl = url,
            fallbackFileName = fallbackFileName,
            onFileDownloaded = { uri ->
                webViewUrl = null
                val path = uri.path
                if (path != null) {
                    scope.launch { verifyAndDeliver(File(path)) }
                } else {
                    onApkDownloaded(uri)
                }
            },
            onDismiss = {
                webViewUrl = null
            }
        )
    }

    val titleSuffix = requestedVersion?.let { " · $it" }.orEmpty()
    AppDialog(
        onDismissRequest = onDismiss,
        accentColor = rememberAppColor(packageName),
        title = stringResource(R.string.auto_download_title),
        description = "$appName$titleSuffix",
        footer = {
            when (val current = state) {
                is AutoDownloadUiState.Working -> {
                    AppDialogButtonRow(
                        primaryText = stringResource(android.R.string.cancel),
                        onPrimaryClick = onDismiss
                    )
                }
                is AutoDownloadUiState.VerificationWarning -> {
                    AppDialogButtonRow(
                        primaryText = "Continue anyway",
                        onPrimaryClick = { onApkDownloaded(Uri.fromFile(current.result.file)) },
                        secondaryText = stringResource(android.R.string.cancel),
                        onSecondaryClick = onDismiss
                    )
                }
                is AutoDownloadUiState.FallbackReady -> {
                    AppDialogActions(
                        actions = buildList {
                            add(
                                DialogAction(
                                    text = stringResource(R.string.auto_download_open_in_app_browser),
                                    onClick = { webViewUrl = current.url },
                                    icon = MaterialSymbols.Rounded.Public
                                )
                            )
                            if (packageName != null) {
                                app.morphe.manager.domain.manager.ApkMirrorSite.parseOrder(mirrorOrderRaw).forEach { site ->
                                    val (label, url) = when (site) {
                                        app.morphe.manager.domain.manager.ApkMirrorSite.APKMIRROR ->
                                            "Search APKMirror" to downloadUrlResolver.apkMirrorSearchUrl(packageName, requestedVersion)
                                        app.morphe.manager.domain.manager.ApkMirrorSite.APKPURE ->
                                            "Search APKPure" to downloadUrlResolver.apkPureSearchUrl(packageName, requestedVersion)
                                        app.morphe.manager.domain.manager.ApkMirrorSite.UPTODOWN ->
                                            "Search Uptodown" to downloadUrlResolver.uptodownSearchUrl(packageName, requestedVersion)
                                    }
                                    add(
                                        DialogAction(
                                            text = label,
                                            onClick = { webViewUrl = url },
                                            icon = MaterialSymbols.Rounded.Public
                                        )
                                    )
                                }
                            }
                            add(
                                DialogAction(
                                    text = stringResource(R.string.auto_download_open_external_browser),
                                    onClick = { runCatching { uriHandler.openUri(current.url) } },
                                    icon = MaterialSymbols.Rounded.Open_in_new
                                )
                            )
                            add(
                                DialogAction(
                                    text = stringResource(R.string.auto_download_try_again),
                                    onClick = { attempt++ },
                                    icon = MaterialSymbols.Rounded.Refresh
                                )
                            )
                            add(
                                DialogAction(
                                    text = stringResource(android.R.string.cancel),
                                    onClick = onDismiss
                                )
                            )
                        },
                        layout = DialogButtonLayout.Vertical
                    )
                }
                is AutoDownloadUiState.Failed -> {
                    AppDialogActions(
                        actions = listOfNotNull(
                            current.fallbackUrl?.let { url ->
                                DialogAction(
                                    text = stringResource(R.string.auto_download_open_in_app_browser),
                                    onClick = { webViewUrl = url },
                                    icon = MaterialSymbols.Rounded.Public
                                )
                            },
                            DialogAction(
                                text = stringResource(R.string.auto_download_try_again),
                                onClick = { attempt++ },
                                icon = MaterialSymbols.Rounded.Refresh
                            ),
                            DialogAction(
                                text = stringResource(android.R.string.cancel),
                                onClick = onDismiss
                            )
                        ),
                        layout = DialogButtonLayout.Vertical
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Defaults.SpaceMedium)
        ) {
            when (val current = state) {
                is AutoDownloadUiState.Working -> {
                    val progress = current.progress
                    Text(
                        text = progress.status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = dialogTextColor()
                    )
                    if (progress.totalBytes > 0L) {
                        val fraction = (progress.bytesRead.toFloat() / progress.totalBytes.toFloat())
                            .coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                        val speedSuffix = if (progress.speedBytesPerSec > 0L) {
                            String.format(Locale.US, " · %.1f MB/s", progress.speedBytesPerSec / (1024f * 1024f))
                        } else ""
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.1f / %.1f MB",
                                progress.bytesRead / (1024f * 1024f),
                                progress.totalBytes / (1024f * 1024f)
                            ) + speedSuffix,
                            style = MaterialTheme.typography.bodySmall,
                            color = dialogSecondaryTextColor()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                is AutoDownloadUiState.VerificationWarning -> {
                    val r = current.result
                    Text(
                        text = "APK verification found issues:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = dialogTextColor()
                    )
                    r.warnings.forEach { w ->
                        Footnote(text = w, tone = SemanticTone.Warning)
                    }
                    Text(
                        text = "SHA-256: ${r.sha256.take(24)}…" +
                            (r.certSha256?.let { "\nCert: ${it.take(23)}…" }.orEmpty()),
                        style = MaterialTheme.typography.bodySmall,
                        color = dialogSecondaryTextColor()
                    )
                }
                is AutoDownloadUiState.FallbackReady -> {
                    Text(
                        text = stringResource(R.string.auto_download_fallback_ready),
                        style = MaterialTheme.typography.bodyMedium,
                        color = dialogTextColor()
                    )
                    current.reason?.takeIf { it.isNotBlank() }?.let { reason ->
                        Footnote(
                            text = reason,
                            tone = SemanticTone.Warning
                        )
                    }
                    Text(
                        text = current.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = dialogSecondaryTextColor(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                is AutoDownloadUiState.Failed -> {
                    Footnote(
                        text = current.reason,
                        tone = SemanticTone.Error
                    )
                }
            }
        }
    }
}
