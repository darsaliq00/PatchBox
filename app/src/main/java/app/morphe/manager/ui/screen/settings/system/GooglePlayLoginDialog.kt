/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.settings.system

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.morphe.manager.R
import app.morphe.manager.ui.screen.shared.AppDialog
import app.morphe.manager.ui.screen.shared.AppDialogButtonRow
import app.morphe.manager.ui.screen.shared.DialogHostScope
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Refresh

private const val EMBEDDED_SETUP_URL = "https://accounts.google.com/EmbeddedSetup"

/**
 * Full-screen embedded Google sign-in dialog (matching Aurora Store's EmbeddedSetup flow).
 *
 * Watches cookies for `oauth_token` and attempts to read the signed-in email address from the page.
 * If the email cannot be read automatically, shows a quick confirmation field before finishing.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GooglePlayLoginDialog(
    onCredentialsCaptured: (email: String, oauthToken: String) -> Unit,
    onDismiss: () -> Unit
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var capturedToken by remember { mutableStateOf<String?>(null) }
    var detectedEmail by remember { mutableStateOf("") }
    var emailInput by remember { mutableStateOf("") }
    var awaitingEmailConfirm by remember { mutableStateOf(false) }

    val cookieManager = remember { CookieManager.getInstance() }

    LaunchedEffect(Unit) {
        cookieManager.setAcceptCookie(true)
        cookieManager.removeAllCookies(null)
        cookieManager.flush()
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    fun inspectCookies(view: WebView?, url: String?) {
        if (capturedToken != null || url.isNullOrBlank()) return
        val cookies = cookieManager.getCookie(url) ?: return
        val token = cookies.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("oauth_token=") }
            ?.substringAfter("oauth_token=")
            ?.takeIf { it.isNotBlank() }
            ?: return

        capturedToken = token
        val js = """
            (function() {
                var el = document.querySelector('[data-email], input[type="email"], #profileIdentifier');
                if (el) return el.getAttribute('data-email') || el.value || el.innerText || '';
                var m = (document.body ? document.body.innerText : '').match(/[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}/);
                return m ? m[0] : '';
            })();
        """.trimIndent()

        if (view != null) {
            view.evaluateJavascript(js) { raw ->
                val email = raw
                    ?.trim()
                    ?.removeSurrounding("\"")
                    ?.replace("\\n", "")
                    ?.trim()
                    .orEmpty()
                if (email.contains('@') && !email.contains(' ')) {
                    detectedEmail = email
                    onCredentialsCaptured(email, token)
                } else {
                    emailInput = detectedEmail
                    awaitingEmailConfirm = true
                }
            }
        } else {
            emailInput = detectedEmail
            awaitingEmailConfirm = true
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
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
                val wv = webViewRef
                if (wv != null && wv.canGoBack()) {
                    wv.goBack()
                } else {
                    onDismiss()
                }
            }

            Column(modifier = Modifier.fillMaxSize()) {
                Surface(tonalElevation = 2.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Close,
                                contentDescription = stringResource(android.R.string.cancel)
                            )
                        }
                        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text(
                                text = stringResource(R.string.play_store_google_login_title),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "accounts.google.com",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        IconButton(onClick = { webViewRef?.reload() }) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Refresh,
                                contentDescription = stringResource(R.string.refresh)
                            )
                        }
                    }
                }

                if (loading) {
                    LinearProgressIndicator(
                        progress = { (progress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (awaitingEmailConfirm && capturedToken != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = stringResource(R.string.play_store_confirm_email_title),
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = stringResource(R.string.play_store_confirm_email_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = emailInput,
                            onValueChange = { emailInput = it },
                            label = { Text(stringResource(R.string.play_store_email_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)
                        ) {
                            TextButton(onClick = onDismiss) {
                                Text(stringResource(android.R.string.cancel))
                            }
                            Button(
                                enabled = emailInput.contains('@'),
                                onClick = {
                                    capturedToken?.let { token ->
                                        onCredentialsCaptured(emailInput.trim(), token)
                                    }
                                }
                            ) {
                                Text(stringResource(android.R.string.ok))
                            }
                        }
                    }
                } else {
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
                                    allowContentAccess = false
                                    allowFileAccess = false
                                    setSupportMultipleWindows(false)
                                }
                                cookieManager.setAcceptThirdPartyCookies(this, true)
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        progress = newProgress
                                        loading = newProgress < 100
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        loading = true
                                        inspectCookies(view, url)
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        loading = false
                                        inspectCookies(view, url)
                                        // Also grab the email input value while the user progresses through login
                                        view?.evaluateJavascript(
                                            "(function(){var e=document.querySelector('input[type=\"email\"], [data-email]');return e?(e.value||e.getAttribute('data-email')||''):'';})();"
                                        ) { raw ->
                                            val candidate = raw?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
                                            if (candidate.contains('@') && !candidate.contains(' ')) {
                                                detectedEmail = candidate
                                            }
                                        }
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        inspectCookies(view, request?.url?.toString())
                                        return false
                                    }
                                }
                                webViewRef = this
                                loadUrl(EMBEDDED_SETUP_URL)
                            }
                        }
                    )
                }
            }
        }
    }
}

/**
 * Advanced dialog letting the user sign in directly with a Google email and AAS token (`aas_et/...`).
 */
@Composable
fun DialogHostScope.AasTokenLoginDialog(
    onSubmit: (email: String, aasToken: String) -> Unit,
    onDismiss: () -> Unit
) {
    var email by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }

    AppDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.play_store_aas_login_title),
        description = stringResource(R.string.play_store_aas_login_desc),
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.play_store_sign_in),
                onPrimaryClick = { onSubmit(email.trim(), token.trim()) },
                primaryEnabled = email.contains('@') && token.isNotBlank(),
                secondaryText = stringResource(android.R.string.cancel),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text(stringResource(R.string.play_store_email_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text(stringResource(R.string.play_store_aas_token_label)) },
                singleLine = false,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
