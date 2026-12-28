/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.home

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.morphe.manager.R
import app.morphe.manager.data.platform.Filesystem
import app.morphe.manager.domain.play.ApkDownloadProgress
import app.morphe.manager.domain.play.DirectApkDownloader
import app.morphe.manager.domain.play.DirectDownloadResult
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Arrow_back
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Open_in_new
import com.composables.icons.materialsymbols.rounded.Refresh
import java.net.URI
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Full-screen in-app browser dialog used as fallback when direct Google Play / HTTP downloads
 * cannot complete (e.g. APKMirror, Uptodown, APKCube, or pages requiring user interaction).
 *
 * Automatically intercepts file downloads via [WebView.setDownloadListener], copies WebView cookies,
 * User-Agent and Referer to [DirectApkDownloader], shows download progress inside Morphe, and
 * passes the finished file's `Uri` straight into the patching flow.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InAppWebViewDialog(
    initialUrl: String,
    fallbackFileName: String,
    onFileDownloaded: (Uri) -> Unit,
    onDismiss: () -> Unit,
    defaultTitle: String? = null,
    onInterceptUrl: ((String) -> Boolean)? = null,
    downloader: DirectApkDownloader = koinInject(),
    filesystem: Filesystem = koinInject()
) {
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var pageTitle by remember { mutableStateOf<String?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isLoadingPage by remember { mutableStateOf(true) }

    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var downloadProgress by remember { mutableStateOf<ApkDownloadProgress?>(null) }
    var downloadError by remember { mutableStateOf<String?>(null) }

    val host = remember(currentUrl) {
        runCatching { URI(currentUrl).host }.getOrNull().orEmpty().ifBlank { currentUrl }
    }

    DisposableEffect(Unit) {
        onDispose {
            downloadJob?.cancel()
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    fun startCapture(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        if (downloadJob?.isActive == true) return
        val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        val fileName = downloader.guessFileName(url, contentDisposition, mimeType, fallbackFileName)
        downloadError = null
        downloadProgress = ApkDownloadProgress(status = "Starting download…")
        downloadJob = scope.launch {
            val result = downloader.downloadWithHeaders(
                url = url,
                outputDir = filesystem.uiTempDir,
                fileName = fileName,
                cookies = cookies,
                userAgent = userAgent,
                referer = currentUrl,
                statusLabel = "Downloading $fileName…",
                onProgress = { progress -> downloadProgress = progress }
            )
            downloadProgress = null
            when (result) {
                is DirectDownloadResult.Success -> onFileDownloaded(Uri.fromFile(result.file))
                is DirectDownloadResult.Error -> downloadError = result.reason
                DirectDownloadResult.Cancelled,
                DirectDownloadResult.NotDirect -> Unit
            }
        }
    }

    Dialog(
        onDismissRequest = {
            downloadJob?.cancel()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            BackHandler {
                if (downloadJob?.isActive == true) {
                    downloadJob?.cancel()
                    downloadProgress = null
                } else {
                    val wv = webViewRef
                    if (wv != null && wv.canGoBack()) {
                        wv.goBack()
                    } else {
                        onDismiss()
                    }
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Surface(tonalElevation = 2.dp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = {
                                downloadJob?.cancel()
                                onDismiss()
                            }) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Close,
                                    contentDescription = stringResource(android.R.string.cancel)
                                )
                            }
                            IconButton(
                                enabled = webViewRef?.canGoBack() == true,
                                onClick = { webViewRef?.goBack() }
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Arrow_back,
                                    contentDescription = null
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 6.dp)
                            ) {
                                Text(
                                    text = pageTitle?.takeIf { it.isNotBlank() }
                                        ?: defaultTitle
                                        ?: stringResource(R.string.webview_download_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = host,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { webViewRef?.reload() }) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Refresh,
                                    contentDescription = null
                                )
                            }
                            IconButton(onClick = { runCatching { uriHandler.openUri(currentUrl) } }) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Open_in_new,
                                    contentDescription = stringResource(R.string.auto_download_open_external_browser)
                                )
                            }
                        }
                    }

                    if (isLoadingPage) {
                        LinearProgressIndicator(
                            progress = { (loadProgress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    downloadError?.let { error ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Download failed: $error",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { downloadError = null }) {
                                    Text(stringResource(android.R.string.ok))
                                }
                            }
                        }
                    }

                    AndroidView(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .navigationBarsPadding(),
                        factory = { context ->
                            WebView(context).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                    setSupportZoom(true)
                                    builtInZoomControls = true
                                    displayZoomControls = false
                                    allowContentAccess = false
                                    allowFileAccess = false
                                }
                                val webView = this
                                CookieManager.getInstance().apply {
                                    setAcceptCookie(true)
                                    setAcceptThirdPartyCookies(webView, true)
                                }
                                setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                                    startCapture(url, userAgent, contentDisposition, mimeType)
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                        isLoadingPage = newProgress < 100
                                    }

                                    override fun onReceivedTitle(view: WebView?, title: String?) {
                                        pageTitle = title
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        if (!url.isNullOrBlank() && onInterceptUrl?.invoke(url) == true) {
                                            view?.stopLoading()
                                            return
                                        }
                                        isLoadingPage = true
                                        if (!url.isNullOrBlank()) currentUrl = url
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        isLoadingPage = false
                                        if (!url.isNullOrBlank()) currentUrl = url
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val target = request?.url?.toString() ?: return false
                                        if (onInterceptUrl?.invoke(target) == true) return true
                                        // Keep http/https inside the WebView; ignore external app intents
                                        return !(target.startsWith("http://") || target.startsWith("https://"))
                                    }
                                }
                                webViewRef = this
                                loadUrl(initialUrl)
                            }
                        }
                    )
                }

                // In-app capture progress overlay
                downloadProgress?.let { progress ->
                    Surface(
                        color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(24.dp)) {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                tonalElevation = 6.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(24.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.webview_download_capturing),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = progress.status,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (progress.totalBytes > 0L) {
                                        val fraction = (progress.bytesRead.toFloat() / progress.totalBytes.toFloat())
                                            .coerceIn(0f, 1f)
                                        LinearProgressIndicator(
                                            progress = { fraction },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        val speedSuffix = if (progress.speedBytesPerSec > 0L) {
                                            " · ${formatMb(progress.speedBytesPerSec)} MB/s"
                                        } else ""
                                        Text(
                                            text = "${formatMb(progress.bytesRead)} / ${formatMb(progress.totalBytes)} MB$speedSuffix",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        if (progress.bytesRead > 0L) {
                                            Text(
                                                text = "${formatMb(progress.bytesRead)} MB",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        TextButton(onClick = {
                                            downloadJob?.cancel()
                                            downloadProgress = null
                                        }) {
                                            Text(stringResource(android.R.string.cancel))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatMb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f", bytes / (1024f * 1024f))
