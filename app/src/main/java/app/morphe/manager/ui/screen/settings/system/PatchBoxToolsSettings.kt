/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.ui.screen.settings.system

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.morphe.manager.R
import app.morphe.manager.data.platform.Filesystem
import app.morphe.manager.domain.backup.EncryptedBackupManager
import app.morphe.manager.domain.installer.SplitArchiveInstaller
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.play.PlayDownloadResult
import app.morphe.manager.domain.play.PlayInspectInfo
import app.morphe.manager.domain.play.PlayStoreService
import app.morphe.manager.domain.presets.PatchPreset
import app.morphe.manager.domain.presets.PatchPresetStore
import app.morphe.manager.domain.repository.DirectorySourceEntry
import app.morphe.manager.domain.repository.InstalledAppRepository
import app.morphe.manager.domain.repository.OriginalApkRepository
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.domain.repository.SourceDirectoryRepository
import app.morphe.manager.notification.UserMessages
import app.morphe.manager.ui.screen.shared.*
import app.morphe.manager.ui.viewmodel.MainViewModel
import app.morphe.manager.util.communityPatchesUrl
import app.morphe.manager.worker.AutoPatchWorker
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.io.File
import java.util.Locale

/**
 * Unified PatchBox Tools hub: Health Dashboard, Native Source Directory, Patch Presets + QR,
 * Encrypted `.patchbox` Backup, Standalone Split Installer, Play Store Inspector, and Auto Queue.
 */
@Composable
fun PatchBoxToolsSettings(
    prefs: PreferencesManager = koinInject(),
    patchBundleRepository: PatchBundleRepository = koinInject(),
    installedAppRepository: InstalledAppRepository = koinInject(),
    originalApkRepository: OriginalApkRepository = koinInject(),
    directoryRepo: SourceDirectoryRepository = koinInject(),
    presetStore: PatchPresetStore = koinInject(),
    backupManager: EncryptedBackupManager = koinInject(),
    splitInstaller: SplitArchiveInstaller = koinInject(),
    playStoreService: PlayStoreService = koinInject(),
    fs: Filesystem = koinInject(),
    messages: UserMessages = koinInject(),
    mainViewModel: MainViewModel = koinViewModel(
        viewModelStoreOwner = LocalActivity.current as ComponentActivity
    )
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val sources by patchBundleRepository.sources.collectAsStateWithLifecycle(initialValue = emptyList())
    val installedApps by installedAppRepository.getAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val savedApks by originalApkRepository.getAll().collectAsStateWithLifecycle(initialValue = emptyList())

    val autoQueueEnabled by prefs.autoPatchQueueEnabled.getAsState()
    val wifiOnly by prefs.autoPatchWifiOnly.getAsState()
    val chargingOnly by prefs.autoPatchChargingOnly.getAsState()

    val cachedBytes = remember(savedApks) {
        savedApks.sumOf { runCatching { File(it.filePath).length() }.getOrDefault(0L) }
    }

    var busyMessage by remember { mutableStateOf<String?>(null) }
    var showDirectory by remember { mutableStateOf(false) }
    var showPresets by remember { mutableStateOf(false) }
    var showInspector by remember { mutableStateOf(false) }
    var showEncryptExportPassword by remember { mutableStateOf(false) }
    var pendingDecryptUri by remember { mutableStateOf<android.net.Uri?>(null) }

    val splitPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                busyMessage = "Preparing split install…"
                val result = splitInstaller.installFromUri(uri) { status -> busyMessage = status }
                busyMessage = null
                result.onSuccess {
                    messages.show("Install completed!")
                }.onFailure { err ->
                    messages.show("Install failed: ${err.message}", long = true)
                }
            }
        }
    }

    val backupSaver = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            pendingBackupSaveUriHolder.uri = uri
            showEncryptExportPassword = true
        }
    }

    val backupPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) pendingDecryptUri = uri
    }

    // Dialogs
    DialogHost(visible = showDirectory) {
        SourceDirectoryDialog(
            repo = directoryRepo,
            onAddSource = { entry ->
                showDirectory = false
                mainViewModel.pendingDeepLinkSource = MainViewModel.DeepLinkSource(
                    url = entry.url,
                    name = entry.name
                )
            },
            onOpenWebDirectory = {
                showDirectory = false
                mainViewModel.pendingCommunityBrowserUrl = communityPatchesUrl("")
            },
            onDismiss = { showDirectory = false }
        )
    }

    DialogHost(visible = showPresets) {
        PresetsDialog(
            presetStore = presetStore,
            currentSourceUrls = sources.mapNotNull {
                (it as? app.morphe.manager.domain.bundles.RemotePatchBundle)?.endpoint
            },
            messages = messages,
            onDismiss = { showPresets = false }
        )
    }

    DialogHost(visible = showInspector) {
        PlayInspectorDialog(
            playStoreService = playStoreService,
            fs = fs,
            messages = messages,
            onDismiss = { showInspector = false }
        )
    }

    DialogHost(visible = showEncryptExportPassword) {
        PasswordPromptDialog(
            title = "Encrypt backup",
            description = "Choose a password (min 6 chars) to encrypt settings, presets, and your internal patching keystore into a single .patchbox file.",
            confirmLabel = "Encrypt & save",
            onConfirm = { password ->
                val targetUri = pendingBackupSaveUriHolder.uri
                showEncryptExportPassword = false
                if (targetUri != null) {
                    scope.launch {
                        busyMessage = "Encrypting backup…"
                        val res = backupManager.exportToUri(targetUri, password)
                        busyMessage = null
                        res.onSuccess {
                            messages.show("Encrypted .patchbox backup saved!")
                        }.onFailure { err ->
                            messages.show("Backup failed: ${err.message}", long = true)
                        }
                    }
                }
            },
            onDismiss = { showEncryptExportPassword = false }
        )
    }

    DialogHost(target = pendingDecryptUri) { uri ->
        PasswordPromptDialog(
            title = "Restore encrypted backup",
            description = "Enter the password used to encrypt this .patchbox file. Restores presets and your internal patching keystore.",
            confirmLabel = "Decrypt & restore",
            onConfirm = { password ->
                pendingDecryptUri = null
                scope.launch {
                    busyMessage = "Decrypting backup…"
                    val res = backupManager.decryptFromUri(uri, password)
                    res.onSuccess { bundle ->
                        backupManager.restoreKeystoreAndPresets(bundle)
                        busyMessage = null
                        messages.show("Restored keystore and presets from .patchbox backup!")
                    }.onFailure { err ->
                        busyMessage = null
                        messages.show("Restore failed: ${err.message}", long = true)
                    }
                }
            },
            onDismiss = { pendingDecryptUri = null }
        )
    }

    SettingsColumn {
        // Health & Compatibility Dashboard Card
        SurfaceCard(cornerRadius = Defaults.CornerLargeIncreased) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(Defaults.SpaceLarge),
                verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)
            ) {
                Text(
                    text = "Health & Overview",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val cachedMb = String.format(Locale.US, "%.1f MB", cachedBytes / (1024f * 1024f))
                Text(
                    text = "Sources: ${sources.size}  ·  Patched apps: ${installedApps.size}  ·  Cached APKs: ${savedApks.size} ($cachedMb)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        busyMessage?.let { msg ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(text = msg, style = MaterialTheme.typography.bodySmall)
            }
        }

        SettingsGroup {
            SettingsItem(
                onClick = { showDirectory = true },
                title = "Source Directory",
                subtitle = "Browse verified patch repos natively with 1-tap add",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Explore) }
            )
            SettingsItem(
                onClick = { showPresets = true },
                title = "Patch Presets & QR",
                subtitle = "Save reusable profiles and share them as QR codes or JSON",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Qr_code) }
            )
            SettingsItem(
                onClick = { showInspector = true },
                title = "Play Store Inspector",
                subtitle = "Inspect splits, sizes, and download a specific version code",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Search) }
            )
            SettingsItem(
                onClick = { splitPicker.launch(arrayOf("*/*")) },
                title = "Install Split APK Bundle",
                subtitle = "Directly install .apk, .apks, .xapk, or .apkm without patching",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Install_mobile) }
            )
        }

        SettingsGroup {
            SettingsItem(
                onClick = { backupSaver.launch("backup.patchbox") },
                title = "Export Encrypted Backup",
                subtitle = "Save settings, presets & signing key to one AES-256 .patchbox file",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Lock) }
            )
            SettingsItem(
                onClick = { backupPicker.launch(arrayOf("*/*")) },
                title = "Restore Encrypted Backup",
                subtitle = "Decrypt and restore a .patchbox archive",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Key) }
            )
        }

        SettingsGroup {
            SettingsSwitchItem(
                checked = autoQueueEnabled,
                onToggle = {
                    val next = !autoQueueEnabled
                    scope.launch {
                        prefs.autoPatchQueueEnabled.update(next)
                        AutoPatchWorker.schedule(context, next, wifiOnly, chargingOnly)
                    }
                },
                icon = MaterialSymbols.Rounded.Schedule,
                title = "Auto-download queue",
                subtitle = "Pre-download stock APKs for patched apps every 12h"
            )
            SettingsSwitchItem(
                checked = wifiOnly,
                onToggle = {
                    val next = !wifiOnly
                    scope.launch {
                        prefs.autoPatchWifiOnly.update(next)
                        if (autoQueueEnabled) AutoPatchWorker.schedule(context, true, next, chargingOnly)
                    }
                },
                icon = MaterialSymbols.Rounded.Wifi,
                title = "Queue on Wi-Fi only",
                subtitle = "Avoid mobile data for background APK downloads"
            )
            SettingsSwitchItem(
                checked = chargingOnly,
                onToggle = {
                    val next = !chargingOnly
                    scope.launch {
                        prefs.autoPatchChargingOnly.update(next)
                        if (autoQueueEnabled) AutoPatchWorker.schedule(context, true, wifiOnly, next)
                    }
                },
                icon = MaterialSymbols.Rounded.Battery_charging_full,
                title = "Queue while charging",
                subtitle = "Run background queue only when plugged in"
            )
            SettingsItem(
                onClick = {
                    AutoPatchWorker.runNow(context, wifiOnly = false)
                    messages.show("Queued background APK download check")
                },
                title = "Run download queue now",
                subtitle = "Download missing stock APKs for tracked patched apps",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Play_arrow) }
            )
        }
    }
}

private object pendingBackupSaveUriHolder {
    var uri: android.net.Uri? = null
}

@Composable
private fun DialogHostScope.SourceDirectoryDialog(
    repo: SourceDirectoryRepository,
    onAddSource: (DirectorySourceEntry) -> Unit,
    onOpenWebDirectory: () -> Unit,
    onDismiss: () -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var entries by remember { mutableStateOf<List<DirectorySourceEntry>>(emptyList()) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        entries = repo.load()
        loading = false
    }

    val filtered = remember(entries, query) {
        if (query.isBlank()) entries
        else entries.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.description.contains(query, ignoreCase = true) ||
                it.apps.any { a -> a.contains(query, ignoreCase = true) }
        }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Source Directory",
        description = "Tap any repository to add it directly into PatchBox.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Browse online",
                onPrimaryClick = onOpenWebDirectory,
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search sources or apps…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (loading) {
                Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            } else {
                SettingsGroup {
                    filtered.forEach { entry ->
                        SettingsItem(
                            onClick = { onAddSource(entry) },
                            title = "${entry.name} (${entry.category})",
                            subtitle = buildString {
                                if (entry.description.isNotBlank()) append(entry.description)
                                if (entry.apps.isNotEmpty()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(entry.apps.joinToString(", "))
                                }
                            },
                            leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Add) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogHostScope.PresetsDialog(
    presetStore: PatchPresetStore,
    currentSourceUrls: List<String>,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var presets by remember { mutableStateOf<List<PatchPreset>>(emptyList()) }
    var newName by remember { mutableStateOf("") }
    var importText by remember { mutableStateOf("") }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var qrTitle by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { presets = presetStore.listPresets() }

    if (qrBitmap != null) {
        AppDialog(
            onDismissRequest = { qrBitmap = null },
            title = qrTitle,
            footer = {
                AppDialogButtonRow(
                    primaryText = stringResource(R.string.close),
                    onPrimaryClick = { qrBitmap = null }
                )
            }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = qrBitmap!!.asImageBitmap(),
                    contentDescription = "Preset QR Code",
                    modifier = Modifier.size(220.dp)
                )
            }
        }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Patch Presets & QR",
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.close),
                onPrimaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("Preset name (e.g. Minimal)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val name = newName.trim()
                        newName = ""
                        scope.launch {
                            presets = presetStore.savePreset(
                                PatchPreset(name = name, sourceUrls = currentSourceUrls)
                            )
                            messages.show("Saved preset \"$name\"")
                        }
                    }
                ) { Text("Save") }
            }

            if (presets.isNotEmpty()) {
                SettingsGroup {
                    presets.forEach { preset ->
                        SettingsItem(
                            onClick = {
                                val payload = presetStore.encodePresetJson(preset)
                                qrTitle = preset.name
                                qrBitmap = presetStore.generateQrBitmap(payload)
                                if (qrBitmap == null) {
                                    messages.show("Preset too large for QR; share JSON instead")
                                }
                            },
                            title = preset.name,
                            subtitle = "${preset.sourceUrls.size} source(s) · Tap for QR code",
                            leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Qr_code) },
                            trailingContent = {
                                IconButton(onClick = {
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, presetStore.encodePresetJson(preset))
                                    }
                                    runCatching { context.startActivity(Intent.createChooser(share, preset.name)) }
                                }) {
                                    ThemedIcon(icon = MaterialSymbols.Rounded.Share)
                                }
                            }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = importText,
                onValueChange = { importText = it },
                placeholder = { Text("Paste preset JSON to import…") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                enabled = importText.isNotBlank(),
                onClick = {
                    val raw = importText
                    importText = ""
                    scope.launch {
                        presetStore.importFromText(raw).onSuccess {
                            presets = presetStore.listPresets()
                            messages.show("Imported preset \"${it.name}\"")
                        }.onFailure {
                            messages.show("Invalid preset JSON: ${it.message}", long = true)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Import Preset JSON") }
        }
    }
}

@Composable
private fun DialogHostScope.PlayInspectorDialog(
    playStoreService: PlayStoreService,
    fs: Filesystem,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var pkg by remember { mutableStateOf("") }
    var codeText by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<PlayInspectInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Play Store Inspector",
        description = "Inspect splits and sizes, or download a specific version code.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Inspect",
                onPrimaryClick = {
                    val trimmedPkg = pkg.trim()
                    if (trimmedPkg.isNotBlank()) {
                        loading = true
                        error = null
                        info = null
                        scope.launch {
                            val vc = codeText.trim().toLongOrNull()
                            playStoreService.inspectApp(trimmedPkg, vc)
                                .onSuccess { info = it }
                                .onFailure { error = it.message ?: "Inspection failed" }
                            loading = false
                        }
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            OutlinedTextField(
                value = pkg,
                onValueChange = { pkg = it },
                placeholder = { Text("Package name (e.g. com.google.android.youtube)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = codeText,
                onValueChange = { codeText = it.filter(Char::isDigit) },
                placeholder = { Text("Version code (optional — blank = latest)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (loading) {
                Box(modifier = Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            }
            error?.let { Footnote(text = it, tone = SemanticTone.Error) }
            info?.let { data ->
                val totalMb = String.format(Locale.US, "%.1f MB", data.totalSizeBytes / (1024f * 1024f))
                Text(
                    text = "Build ${data.versionCode} · ${if (data.isSplit) "Split (${data.files.size} files)" else "Single APK"} · $totalMb",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                data.files.take(8).forEach { f ->
                    val mb = String.format(Locale.US, "%.1f MB", f.sizeBytes / (1024f * 1024f))
                    Text(
                        text = "• ${f.name} (${f.type}) — $mb",
                        style = MaterialTheme.typography.bodySmall,
                        color = dialogSecondaryTextColor(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = {
                        loading = true
                        scope.launch {
                            val res = playStoreService.downloadApk(
                                packageName = data.packageName,
                                versionName = data.versionCode.toString(),
                                deviceVersionCode = data.versionCode,
                                versionCodes = longArrayOf(data.versionCode),
                                formFactor = null,
                                allowSplitArchive = true,
                                outputDir = fs.uiTempDir,
                                onProgress = {}
                            )
                            loading = false
                            when (res) {
                                is PlayDownloadResult.Success -> messages.show("Saved to ${res.file.name}")
                                is PlayDownloadResult.Error -> error = res.reason
                                is PlayDownloadResult.Unavailable -> error = res.reason
                                is PlayDownloadResult.AuthError -> error = res.reason
                                is PlayDownloadResult.SplitNotAllowed -> error = "Split APKs not allowed"
                                PlayDownloadResult.Cancelled -> Unit
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Download Build ${data.versionCode}") }
            }
        }
    }
}

@Composable
private fun DialogHostScope.PasswordPromptDialog(
    title: String,
    description: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    AppDialog(
        onDismissRequest = onDismiss,
        title = title,
        description = description,
        footer = {
            AppDialogButtonRow(
                primaryText = confirmLabel,
                onPrimaryClick = { if (password.isNotEmpty()) onConfirm(password) },
                secondaryText = stringResource(android.R.string.cancel),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            placeholder = { Text("Password") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
