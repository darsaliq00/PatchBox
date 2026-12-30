/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.ui.screen.settings.system

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.morphe.manager.R
import app.morphe.manager.domain.apk.ApkExtractor
import app.morphe.manager.domain.apk.ExtractableApp
import app.morphe.manager.domain.backup.PatchBoxBackupBundle
import app.morphe.manager.domain.backup.WebDavConfig
import app.morphe.manager.domain.backup.WebDavSyncClient
import app.morphe.manager.domain.bundles.BundlePatchDiff
import app.morphe.manager.domain.bundles.PatchDiffStore
import app.morphe.manager.domain.history.RunHistoryEntry
import app.morphe.manager.domain.history.RunHistoryStore
import app.morphe.manager.domain.installer.ApkInstaller
import app.morphe.manager.domain.installer.InstallResult
import app.morphe.manager.domain.installer.InstallerManager
import app.morphe.manager.domain.installer.RollbackEntry
import app.morphe.manager.domain.installer.RollbackStore
import app.morphe.manager.domain.manager.AppIcon
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.network.DohProvider
import app.morphe.manager.domain.network.LiveNetworkConfig
import app.morphe.manager.domain.network.ProxyMode
import app.morphe.manager.domain.presets.PatchPresetStore
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.domain.share.LocalWifiShareServer
import app.morphe.manager.notification.UserMessages
import app.morphe.manager.ui.screen.settings.appearance.AppIconSettingsItem
import app.morphe.manager.ui.screen.shared.*
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun DialogHostScope.DohProxyDialog(
    prefs: PreferencesManager,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var doh by remember { mutableStateOf(LiveNetworkConfig.dohProvider) }
    var proxyMode by remember { mutableStateOf(LiveNetworkConfig.proxyMode) }
    var proxyHost by remember { mutableStateOf(LiveNetworkConfig.proxyHost) }
    var proxyPort by remember { mutableStateOf(LiveNetworkConfig.proxyPort.toString()) }

    LaunchedEffect(Unit) {
        doh = runCatching { DohProvider.valueOf(prefs.dohProvider.get()) }.getOrDefault(DohProvider.SYSTEM)
        proxyMode = runCatching { ProxyMode.valueOf(prefs.proxyMode.get()) }.getOrDefault(ProxyMode.NONE)
        proxyHost = prefs.proxyHost.get()
        proxyPort = prefs.proxyPort.get().toString()
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "DNS-over-HTTPS & Proxy",
        description = "Applies immediately to PatchBox downloads, updates, and patch source fetches.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Save",
                onPrimaryClick = {
                    val port = proxyPort.trim().toIntOrNull()?.coerceIn(1, 65535) ?: 8080
                    val trimmedHost = proxyHost.trim()
                    scope.launch {
                        prefs.dohProvider.update(doh.name)
                        prefs.proxyMode.update(proxyMode.name)
                        prefs.proxyHost.update(trimmedHost)
                        prefs.proxyPort.update(port)
                        LiveNetworkConfig.apply(doh, proxyMode, trimmedHost, port)
                        messages.show("Network settings applied (${doh.label})")
                        onDismiss()
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            Text(text = "DNS-over-HTTPS", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            DohProvider.entries.forEach { option ->
                FilterChip(
                    selected = doh == option,
                    onClick = { doh = option },
                    label = { Text(option.label) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = "Proxy", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProxyMode.entries.forEach { mode ->
                    FilterChip(
                        selected = proxyMode == mode,
                        onClick = { proxyMode = mode },
                        label = { Text(mode.label.substringBefore(' ')) }
                    )
                }
            }
            if (proxyMode != ProxyMode.NONE) {
                OutlinedTextField(
                    value = proxyHost,
                    onValueChange = { proxyHost = it },
                    placeholder = { Text("Host (e.g. 127.0.0.1)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = proxyPort,
                    onValueChange = { proxyPort = it.filter(Char::isDigit).take(5) },
                    placeholder = { Text("Port (e.g. 8080 or 1080)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
internal fun DialogHostScope.LocalWifiShareDialog(
    server: LocalWifiShareServer,
    presetStore: PatchPresetStore,
    apkExtractor: ApkExtractor,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by server.state.collectAsStateWithLifecycle()
    var installedApps by remember { mutableStateOf<List<ExtractableApp>>(emptyList()) }
    var preparing by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                preparing = true
                val copied = withContext(Dispatchers.IO) { copyUriToShareTemp(context, uri) }
                preparing = false
                if (copied != null) {
                    server.start(copied.first, displayName = copied.second, deleteOnStop = true)
                } else {
                    messages.show("Could not read selected file")
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        installedApps = apkExtractor.listApps().take(25)
    }

    val qrBitmap: Bitmap? = remember(state.url) {
        state.url?.let { presetStore.generateQrBitmap(it, 480) }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Local Wi-Fi Quick Share",
        description = "Share any APK or .patchbox backup directly over Wi-Fi/hotspot. Other devices scan the QR code to download.",
        footer = {
            AppDialogButtonRow(
                primaryText = if (state.running) "Stop sharing" else "Pick file",
                onPrimaryClick = {
                    if (state.running) server.stop()
                    else filePicker.launch(arrayOf("*/*"))
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            if (preparing) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Preparing file for LAN sharing…", style = MaterialTheme.typography.bodySmall)
                }
            }
            state.error?.let { Footnote(text = it, tone = SemanticTone.Error) }

            if (state.running && state.url != null) {
                val url = state.url!!
                if (qrBitmap != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.White, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Wi-Fi Share QR",
                            modifier = Modifier.size(190.dp)
                        )
                    }
                }
                val mb = String.format(Locale.US, "%.1f MB", state.sizeBytes / (1024f * 1024f))
                Text(
                    text = "${state.fileName} ($mb) · Downloads: ${state.downloadsServed}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    color = dialogSecondaryTextColor()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("PatchBox Wi-Fi Share", url))
                            messages.show("Link copied")
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Copy URL") }
                    OutlinedButton(
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, url)
                            }
                            runCatching { context.startActivity(Intent.createChooser(send, "Share link")) }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Share") }
                }
            } else {
                Text(
                    text = "Or share an installed app directly:",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                SettingsGroup {
                    installedApps.take(12).forEach { appItem ->
                        val ext = if (appItem.isSplit) "apks" else "apk"
                        val mb = String.format(Locale.US, "%.1f MB", appItem.totalSizeBytes / (1024f * 1024f))
                        SettingsItem(
                            onClick = {
                                scope.launch {
                                    preparing = true
                                    val safe = appItem.label.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                                    val tmp = File(context.cacheDir, "share_$safe.$ext")
                                    val res = apkExtractor.extractToUri(appItem.packageName, Uri.fromFile(tmp))
                                    preparing = false
                                    res.onSuccess {
                                        server.start(tmp, displayName = "$safe.$ext", deleteOnStop = true)
                                    }.onFailure { err ->
                                        tmp.delete()
                                        messages.show("Failed to prepare APK: ${err.message}")
                                    }
                                }
                            },
                            title = appItem.label,
                            subtitle = "${appItem.versionName ?: "?"} · .$ext · $mb",
                            leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Share) }
                        )
                    }
                }
            }
        }
    }
}

private fun copyUriToShareTemp(context: Context, uri: Uri): Pair<File, String>? = runCatching {
    var displayName = "patchbox_share.bin"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (col >= 0 && !c.isNull(col)) displayName = c.getString(col)
        }
    }
    val safe = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    val outFile = File(context.cacheDir, "wifi_share_${System.currentTimeMillis()}_$safe")
    context.contentResolver.openInputStream(uri)?.use { input ->
        outFile.outputStream().use { out -> input.copyTo(out, 65536) }
    } ?: return null
    outFile to safe
}.getOrNull()

@Composable
internal fun DialogHostScope.WebDavSyncDialog(
    prefs: PreferencesManager,
    client: WebDavSyncClient,
    messages: UserMessages,
    onBundleRestored: (PatchBoxBackupBundle) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var remotePath by remember { mutableStateOf("patchbox/backup.patchbox") }
    var backupPass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Pair<String, SemanticTone>?>(null) }

    LaunchedEffect(Unit) {
        url = prefs.webdavUrl.get()
        user = prefs.webdavUsername.get()
        pass = prefs.webdavPassword.get()
        remotePath = prefs.webdavRemotePath.get()
    }

    suspend fun saveConfig(): WebDavConfig {
        val cfg = WebDavConfig(url.trim(), user.trim(), pass, remotePath.trim())
        prefs.webdavUrl.update(cfg.serverUrl)
        prefs.webdavUsername.update(cfg.username)
        prefs.webdavPassword.update(cfg.password)
        prefs.webdavRemotePath.update(cfg.remotePath)
        return cfg
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "WebDAV Cloud Sync",
        description = "Sync encrypted .patchbox backups with Nextcloud, OwnCloud, Synology, or any WebDAV server.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Save",
                onPrimaryClick = {
                    scope.launch {
                        saveConfig()
                        messages.show("WebDAV settings saved")
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                placeholder = { Text("https://cloud.example.com/remote.php/dav/files/user") },
                label = { Text("Server URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text("Username") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                label = { Text("WebDAV Password / App Token") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = remotePath,
                onValueChange = { remotePath = it },
                label = { Text("Remote file path") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = backupPass,
                onValueChange = { backupPass = it },
                label = { Text("Backup encryption password (min 6 chars)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            status?.let { (msg, tone) -> Footnote(text = msg, tone = tone) }
            OutlinedButton(
                enabled = !busy && url.isNotBlank(),
                onClick = {
                    scope.launch {
                        busy = true
                        val cfg = saveConfig()
                        client.testConnection(cfg)
                            .onSuccess { status = it to SemanticTone.Success }
                            .onFailure { status = (it.message ?: "Connection failed") to SemanticTone.Error }
                        busy = false
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Test connection") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy && url.isNotBlank() && backupPass.length >= 6,
                    onClick = {
                        scope.launch {
                            busy = true
                            val cfg = saveConfig()
                            client.uploadEncryptedBackup(cfg, backupPass)
                                .onSuccess { status = it to SemanticTone.Success }
                                .onFailure { status = (it.message ?: "Upload failed") to SemanticTone.Error }
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Upload") }
                Button(
                    enabled = !busy && url.isNotBlank() && backupPass.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            busy = true
                            val cfg = saveConfig()
                            client.downloadEncryptedBackup(cfg, backupPass)
                                .onSuccess { bundle ->
                                    status = "Downloaded backup — restoring…" to SemanticTone.Success
                                    onBundleRestored(bundle)
                                }
                                .onFailure { status = (it.message ?: "Download failed") to SemanticTone.Error }
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Restore") }
            }
        }
    }
}

@Composable
internal fun DialogHostScope.PatchDiffDialog(
    diffStore: PatchDiffStore,
    patchBundleRepository: PatchBundleRepository,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val bundles by patchBundleRepository.allBundlesInfoFlow.collectAsStateWithLifecycle(initialValue = emptyMap())
    val sources by patchBundleRepository.sources.collectAsStateWithLifecycle(initialValue = emptyList())
    val sourcesByUid = remember(sources) { sources.associateBy { it.uid } }
    var diffs by remember { mutableStateOf<List<BundlePatchDiff>>(emptyList()) }

    LaunchedEffect(bundles, sourcesByUid) {
        diffs = diffStore.computeDiffs(bundles, sourcesByUid)
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Patch Diff Viewer",
        description = "Compares currently loaded patches against your saved baseline snapshot.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Save baseline",
                onPrimaryClick = {
                    scope.launch {
                        diffStore.saveBaseline(bundles, sourcesByUid)
                        diffs = diffStore.computeDiffs(bundles, sourcesByUid)
                        messages.show("Saved current patches as baseline")
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            if (diffs.isEmpty()) {
                Text("No loaded patch bundles yet.", style = MaterialTheme.typography.bodyMedium, color = dialogSecondaryTextColor())
            } else {
                diffs.forEach { diff ->
                    val header = if (!diff.hasBaseline) {
                        "${diff.name} (${diff.currentVersion}) · ${diff.totalPatches} patches (no baseline yet)"
                    } else if (diff.added.isEmpty() && diff.removed.isEmpty() && diff.previousVersion == diff.currentVersion) {
                        "${diff.name} (${diff.currentVersion}) · No changes (${diff.totalPatches} patches)"
                    } else {
                        "${diff.name}: ${diff.previousVersion} → ${diff.currentVersion} · +${diff.added.size} / -${diff.removed.size}"
                    }
                    val tone = when {
                        !diff.hasBaseline -> SemanticTone.Neutral
                        diff.added.isNotEmpty() || diff.removed.isNotEmpty() -> SemanticTone.Primary
                        else -> SemanticTone.Success
                    }
                    Footnote(text = header, tone = tone)
                    if (diff.added.isNotEmpty()) {
                        Text(
                            text = "Added: " + diff.added.take(10).joinToString { it.displayName } +
                                if (diff.added.size > 10) " (+${diff.added.size - 10} more)" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (diff.removed.isNotEmpty()) {
                        Text(
                            text = "Removed: " + diff.removed.take(10).joinToString { it.displayName } +
                                if (diff.removed.size > 10) " (+${diff.removed.size - 10} more)" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DialogHostScope.RunHistoryDialog(
    store: RunHistoryStore,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<RunHistoryEntry>>(emptyList()) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    LaunchedEffect(Unit) { entries = store.list() }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Run History & Speed Log",
        description = "Recent downloads (with average MB/s), installs, and rollbacks.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Clear log",
                onPrimaryClick = {
                    scope.launch {
                        store.clear()
                        entries = emptyList()
                        messages.show("History cleared")
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            if (entries.isEmpty()) {
                Text("No runs recorded yet.", style = MaterialTheme.typography.bodyMedium, color = dialogSecondaryTextColor())
            } else {
                SettingsGroup {
                    entries.take(30).forEach { e ->
                        val speedStr = if (e.avgSpeedBytesPerSec > 0L) {
                            String.format(Locale.US, " · %.2f MB/s", e.avgSpeedBytesPerSec / (1024f * 1024f))
                        } else ""
                        val sizeStr = if (e.sizeBytes > 0L) {
                            String.format(Locale.US, " · %.1f MB", e.sizeBytes / (1024f * 1024f))
                        } else ""
                        val statusTag = if (e.status == "success") "OK" else "FAIL"
                        SettingsItem(
                            onClick = {},
                            title = "[$statusTag] ${e.title}",
                            subtitle = "${fmt.format(Date(e.timestampMs))} · ${e.kind}$sizeStr$speedStr" +
                                if (e.detail.isNotBlank()) " · ${e.detail}" else "",
                            leadingContent = {
                                ThemedIcon(
                                    icon = when (e.kind) {
                                        "download" -> MaterialSymbols.Rounded.Download
                                        "rollback" -> MaterialSymbols.Rounded.History
                                        else -> MaterialSymbols.Rounded.Install_mobile
                                    }
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DialogHostScope.RollbackDialog(
    store: RollbackStore,
    apkInstaller: ApkInstaller,
    prefs: PreferencesManager,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val saveEnabled by prefs.saveRollbackBackup.getAsState()
    var entries by remember { mutableStateOf<List<RollbackEntry>>(emptyList()) }
    var busyPkg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { entries = store.list() }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "1-Tap Rollback",
        description = "Reinstall the previous single-APK build saved before PatchBox updated an app.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Clear all",
                onPrimaryClick = {
                    scope.launch {
                        store.clearAll()
                        entries = emptyList()
                        messages.show("Rollback cache cleared")
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            SettingsSwitchItem(
                checked = saveEnabled,
                onToggle = { scope.launch { prefs.saveRollbackBackup.update(!saveEnabled) } },
                icon = MaterialSymbols.Rounded.History,
                title = "Auto-snapshot before updates",
                subtitle = "Saves up to 8 previous single-APK builds locally"
            )
            if (entries.isEmpty()) {
                Text(
                    "No rollback snapshots saved yet. Install or update a single-APK app to create one automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = dialogSecondaryTextColor()
                )
            } else {
                SettingsGroup {
                    entries.forEach { e ->
                        val mb = String.format(Locale.US, "%.1f MB", e.sizeBytes / (1024f * 1024f))
                        SettingsItem(
                            onClick = {
                                if (busyPkg != null) return@SettingsItem
                                busyPkg = e.packageName
                                scope.launch {
                                    val res = runCatching {
                                        apkInstaller.install(
                                            plan = InstallerManager.InstallPlan.Internal,
                                            apk = File(e.apkPath),
                                            packageName = e.packageName,
                                            isRollback = true
                                        )
                                    }
                                    busyPkg = null
                                    res.onSuccess { ir ->
                                        when (ir) {
                                            InstallResult.Success -> messages.show("Rolled back ${e.label} to ${e.versionName}")
                                            is InstallResult.Failure -> messages.show("Rollback failed: ${ir.message ?: "unknown"}")
                                            is InstallResult.Conflict -> messages.show("Rollback conflict: ${ir.message ?: "signature mismatch"}")
                                            is InstallResult.Unconfirmed -> messages.show("Handed rollback to ${ir.installerLabel}")
                                        }
                                    }.onFailure { err ->
                                        messages.show("Rollback failed: ${err.message}")
                                    }
                                }
                            },
                            title = if (busyPkg == e.packageName) "Rolling back ${e.label}…" else e.label,
                            subtitle = "v${e.versionName} · $mb · Tap to restore",
                            leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.History) },
                            trailingContent = {
                                IconButton(onClick = {
                                    scope.launch {
                                        store.delete(e.packageName)
                                        entries = store.list()
                                    }
                                }) {
                                    ThemedIcon(icon = MaterialSymbols.Rounded.Delete)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DialogHostScope.BrandingStudioDialog(
    currentIcon: AppIcon,
    onApplyIcon: (AppIcon) -> Unit,
    onDismiss: () -> Unit
) {
    var targetPkg by remember { mutableStateOf("com.google.android.youtube") }
    var showAdaptive by remember { mutableStateOf(false) }
    var showHeader by remember { mutableStateOf(false) }

    DialogHost(visible = showAdaptive) {
        AdaptiveIconCreatorDialog(
            packageName = targetPkg.trim().ifBlank { "com.google.android.youtube" },
            onDismiss = { showAdaptive = false },
            onIconCreated = { showAdaptive = false }
        )
    }

    DialogHost(visible = showHeader) {
        HeaderCreatorDialog(
            packageName = targetPkg.trim().ifBlank { "com.google.android.youtube" },
            onDismiss = { showHeader = false },
            onHeaderCreated = { showHeader = false }
        )
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Icon & Branding Studio",
        description = "Customize PatchBox's own launcher icon or generate adaptive icons and headers for patched apps.",
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.close),
                onPrimaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            SettingsGroup {
                AppIconSettingsItem(
                    currentIcon = currentIcon,
                    onApply = onApplyIcon
                )
            }
            OutlinedTextField(
                value = targetPkg,
                onValueChange = { targetPkg = it },
                label = { Text("Target app package") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = targetPkg == "com.google.android.youtube",
                    onClick = { targetPkg = "com.google.android.youtube" },
                    label = { Text("YouTube") }
                )
                FilterChip(
                    selected = targetPkg == "com.google.android.apps.youtube.music",
                    onClick = { targetPkg = "com.google.android.apps.youtube.music" },
                    label = { Text("Music") }
                )
                FilterChip(
                    selected = targetPkg == "com.reddit.frontpage",
                    onClick = { targetPkg = "com.reddit.frontpage" },
                    label = { Text("Reddit") }
                )
            }
            Button(
                onClick = { showAdaptive = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Create Adaptive Icon") }
            OutlinedButton(
                onClick = { showHeader = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Create Custom Header") }
        }
    }
}
