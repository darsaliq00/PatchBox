/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.ui.screen.settings.system

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.morphe.manager.R
import app.morphe.manager.data.platform.Filesystem
import app.morphe.manager.domain.apk.ApkExtractor
import app.morphe.manager.domain.apk.ExtractableApp
import app.morphe.manager.domain.apk.SplitApkMerger
import app.morphe.manager.domain.backup.EncryptedBackupManager
import app.morphe.manager.domain.backup.WebDavSyncClient
import app.morphe.manager.domain.bundles.AppCloneHelper
import app.morphe.manager.domain.bundles.PatchConflictChecker
import app.morphe.manager.domain.bundles.PatchDiffStore
import app.morphe.manager.domain.bundles.RemotePatchBundle
import app.morphe.manager.domain.health.DeviceHealthGuard
import app.morphe.manager.domain.history.RunHistoryStore
import app.morphe.manager.domain.installer.ApkInstaller
import app.morphe.manager.domain.installer.RollbackStore
import app.morphe.manager.domain.installer.SplitArchiveInstaller
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.play.MicroGHelper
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
import app.morphe.manager.domain.security.PinAuditEntry
import app.morphe.manager.domain.security.PinAuditStatus
import app.morphe.manager.domain.security.SourceKeyPinner
import app.morphe.manager.domain.share.LocalWifiShareServer
import app.morphe.manager.notification.UserMessages
import app.morphe.manager.ui.screen.shared.*
import app.morphe.manager.ui.viewmodel.ImportExportViewModel
import app.morphe.manager.ui.viewmodel.MainViewModel
import app.morphe.manager.ui.viewmodel.ThemeSettingsViewModel
import app.morphe.manager.util.communityPatchesUrl
import app.morphe.manager.worker.AutoPatchWorker
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.io.File
import java.util.Locale

/**
 * Unified PatchBox Tools hub: Health Dashboard, Native Source Directory, Patch Presets + QR,
 * Encrypted `.patchbox` Backup & Restore, WebDAV Sync, DoH & Proxy, Local Wi-Fi Quick Share,
 * Patch Diff Viewer, Run History & Speed Log, 1-Tap Rollback, Icon & Branding Studio,
 * Battery & Thermal Guard, Mirror Fallback Order, Conflict Checker, App Cloning Helper,
 * Split APK Merger, Standalone Split Installer, APK Extractor, MicroG Helper, Key Pinning & Queue.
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
    webDavClient: WebDavSyncClient = koinInject(),
    patchDiffStore: PatchDiffStore = koinInject(),
    conflictChecker: PatchConflictChecker = koinInject(),
    cloneHelper: AppCloneHelper = koinInject(),
    healthGuard: DeviceHealthGuard = koinInject(),
    splitMerger: SplitApkMerger = koinInject(),
    runHistoryStore: RunHistoryStore = koinInject(),
    rollbackStore: RollbackStore = koinInject(),
    apkInstaller: ApkInstaller = koinInject(),
    wifiShareServer: LocalWifiShareServer = koinInject(),
    splitInstaller: SplitArchiveInstaller = koinInject(),
    apkExtractor: ApkExtractor = koinInject(),
    microGHelper: MicroGHelper = koinInject(),
    keyPinner: SourceKeyPinner = koinInject(),
    playStoreService: PlayStoreService = koinInject(),
    fs: Filesystem = koinInject(),
    messages: UserMessages = koinInject(),
    importExportViewModel: ImportExportViewModel = koinViewModel(),
    themeSettingsViewModel: ThemeSettingsViewModel = koinViewModel(),
    mainViewModel: MainViewModel = koinViewModel(
        viewModelStoreOwner = LocalActivity.current as ComponentActivity
    )
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val sources by patchBundleRepository.sources.collectAsStateWithLifecycle(initialValue = emptyList())
    val installedApps by installedAppRepository.getAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val savedApks by originalApkRepository.getAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val wifiShareState by wifiShareServer.state.collectAsStateWithLifecycle()

    val autoQueueEnabled by prefs.autoPatchQueueEnabled.getAsState()
    val wifiOnly by prefs.autoPatchWifiOnly.getAsState()
    val chargingOnly by prefs.autoPatchChargingOnly.getAsState()
    val autoDeleteStock by prefs.autoDeleteStockApkAfterInstall.getAsState()
    val autoPatchNotifyBatch by prefs.autoPatchNotifyBatch.getAsState()

    val cachedBytes = remember(savedApks) {
        savedApks.sumOf { runCatching { File(it.filePath).length() }.getOrDefault(0L) }
    }

    var busyMessage by remember { mutableStateOf<String?>(null) }
    var showDirectory by remember { mutableStateOf(false) }
    var showPresets by remember { mutableStateOf(false) }
    var showInspector by remember { mutableStateOf(false) }
    var showExtractor by remember { mutableStateOf(false) }
    var showMicroG by remember { mutableStateOf(false) }
    var showKeyPins by remember { mutableStateOf(false) }
    var showDohProxy by remember { mutableStateOf(false) }
    var showWifiShare by remember { mutableStateOf(false) }
    var showWebDav by remember { mutableStateOf(false) }
    var showPatchDiff by remember { mutableStateOf(false) }
    var showRunHistory by remember { mutableStateOf(false) }
    var showRollback by remember { mutableStateOf(false) }
    var showBranding by remember { mutableStateOf(false) }
    var showHealthGuard by remember { mutableStateOf(false) }
    var showMirrorOrder by remember { mutableStateOf(false) }
    var showConflicts by remember { mutableStateOf(false) }
    var showCloner by remember { mutableStateOf(false) }
    var showMerger by remember { mutableStateOf(false) }
    var showEncryptExportPassword by remember { mutableStateOf(false) }
    var pendingDecryptUri by remember { mutableStateOf<Uri?>(null) }
    var pendingExtractPkg by remember { mutableStateOf<ExtractableApp?>(null) }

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

    val extractSaver = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val appToExtract = pendingExtractPkg
        pendingExtractPkg = null
        if (uri != null && appToExtract != null) {
            scope.launch {
                busyMessage = "Extracting ${appToExtract.label}…"
                val res = apkExtractor.extractToUri(appToExtract.packageName, uri)
                busyMessage = null
                res.onSuccess { isSplit ->
                    messages.show(
                        if (isSplit) "Exported ${appToExtract.label} as split .apks"
                        else "Exported ${appToExtract.label} APK"
                    )
                }.onFailure { err ->
                    messages.show("Export failed: ${err.message}", long = true)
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
                    url = entry.bundleUrl.ifBlank { entry.url },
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
            patchBundleRepository = patchBundleRepository,
            currentSourceUrls = sources.mapNotNull { (it as? RemotePatchBundle)?.endpoint },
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

    DialogHost(visible = showExtractor) {
        ApkExtractorDialog(
            extractor = apkExtractor,
            onPickApp = { item ->
                showExtractor = false
                pendingExtractPkg = item
                val safe = item.label.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val ext = if (item.isSplit) "apks" else "apk"
                extractSaver.launch("$safe.$ext")
            },
            onDismiss = { showExtractor = false }
        )
    }

    DialogHost(visible = showMicroG) {
        MicroGDialog(
            helper = microGHelper,
            onDismiss = { showMicroG = false }
        )
    }

    DialogHost(visible = showKeyPins) {
        SourceKeyPinDialog(
            pinner = keyPinner,
            sources = sources,
            messages = messages,
            onDismiss = { showKeyPins = false }
        )
    }

    DialogHost(visible = showDohProxy) {
        DohProxyDialog(
            prefs = prefs,
            messages = messages,
            onDismiss = { showDohProxy = false }
        )
    }

    DialogHost(visible = showWifiShare) {
        LocalWifiShareDialog(
            server = wifiShareServer,
            presetStore = presetStore,
            apkExtractor = apkExtractor,
            messages = messages,
            onDismiss = { showWifiShare = false }
        )
    }

    DialogHost(visible = showWebDav) {
        WebDavSyncDialog(
            prefs = prefs,
            client = webDavClient,
            messages = messages,
            onBundleRestored = { bundle ->
                showWebDav = false
                scope.launch {
                    busyMessage = "Restoring WebDAV backup…"
                    backupManager.restoreKeystoreAndPresets(bundle)
                    val tmpSettings = withContext(Dispatchers.IO) {
                        File(context.cacheDir, "webdav_restore_${System.currentTimeMillis()}.json").apply {
                            writeText(bundle.settingsJson)
                        }
                    }
                    importExportViewModel.importManagerSettings(
                        source = Uri.fromFile(tmpSettings),
                        mode = PatchBundleRepository.ImportMode.Merge
                    ) {
                        messages.show("WebDAV backup restored!")
                    }.invokeOnCompletion {
                        tmpSettings.delete()
                        busyMessage = null
                    }
                }
            },
            onDismiss = { showWebDav = false }
        )
    }

    DialogHost(visible = showPatchDiff) {
        PatchDiffDialog(
            diffStore = patchDiffStore,
            patchBundleRepository = patchBundleRepository,
            messages = messages,
            onDismiss = { showPatchDiff = false }
        )
    }

    DialogHost(visible = showRunHistory) {
        RunHistoryDialog(
            store = runHistoryStore,
            messages = messages,
            onDismiss = { showRunHistory = false }
        )
    }

    DialogHost(visible = showRollback) {
        RollbackDialog(
            store = rollbackStore,
            apkInstaller = apkInstaller,
            prefs = prefs,
            messages = messages,
            onDismiss = { showRollback = false }
        )
    }

    DialogHost(visible = showBranding) {
        BrandingStudioDialog(
            currentIcon = themeSettingsViewModel.appIcon,
            onApplyIcon = { themeSettingsViewModel.applyAppIcon(it) },
            onDismiss = { showBranding = false }
        )
    }

    DialogHost(visible = showHealthGuard) {
        HealthGuardDialog(
            guard = healthGuard,
            prefs = prefs,
            messages = messages,
            onDismiss = { showHealthGuard = false }
        )
    }

    DialogHost(visible = showMirrorOrder) {
        MirrorOrderDialog(
            prefs = prefs,
            messages = messages,
            onDismiss = { showMirrorOrder = false }
        )
    }

    DialogHost(visible = showConflicts) {
        ConflictCheckerDialog(
            checker = conflictChecker,
            patchBundleRepository = patchBundleRepository,
            onDismiss = { showConflicts = false }
        )
    }

    DialogHost(visible = showCloner) {
        AppCloneDialog(
            helper = cloneHelper,
            patchBundleRepository = patchBundleRepository,
            messages = messages,
            onDismiss = { showCloner = false }
        )
    }

    DialogHost(visible = showMerger) {
        SplitMergerDialog(
            merger = splitMerger,
            messages = messages,
            onDismiss = { showMerger = false }
        )
    }

    DialogHost(visible = showEncryptExportPassword) {
        PasswordPromptDialog(
            title = "Encrypt backup",
            description = "Choose a password (min 6 chars) to encrypt settings, sources, selections, presets, and your internal patching keystore into a single .patchbox file.",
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
            description = "Enter the password for this .patchbox archive to restore settings, sources, selections, presets, and your internal patching keystore.",
            confirmLabel = "Decrypt & restore",
            onConfirm = { password ->
                pendingDecryptUri = null
                scope.launch {
                    busyMessage = "Decrypting backup…"
                    val res = backupManager.decryptFromUri(uri, password)
                    res.onSuccess { bundle ->
                        backupManager.restoreKeystoreAndPresets(bundle)
                        val tmpSettings = withContext(Dispatchers.IO) {
                            File(context.cacheDir, "restore_settings_${System.currentTimeMillis()}.json").apply {
                                writeText(bundle.settingsJson)
                            }
                        }
                        importExportViewModel.importManagerSettings(
                            source = Uri.fromFile(tmpSettings),
                            mode = PatchBundleRepository.ImportMode.Merge
                        ) {
                            messages.show("Full .patchbox backup restored!")
                        }.invokeOnCompletion {
                            tmpSettings.delete()
                            busyMessage = null
                        }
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
                subtitle = "Save, apply, scan QR image, or share reusable profiles",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Qr_code) }
            )
            SettingsItem(
                onClick = { showKeyPins = true },
                title = "Source Key Pinning",
                subtitle = "Audit signing keys for third-party patch sources",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Verified) }
            )
            SettingsItem(
                onClick = { showMicroG = true },
                title = "MicroG / GmsCore Helper",
                subtitle = "Check version, battery exemptions & download links",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Shield) }
            )
        }

        SettingsGroup {
            SettingsItem(
                onClick = { showInspector = true },
                title = "Play Store Inspector",
                subtitle = "Inspect splits, sizes, and download a specific version code",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Search) }
            )
            SettingsItem(
                onClick = { showExtractor = true },
                title = "Extract Installed APK",
                subtitle = "Export any installed app as .apk or split .apks archive",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Download) }
            )
            SettingsItem(
                onClick = { splitPicker.launch(arrayOf("*/*")) },
                title = "Install Split APK Bundle",
                subtitle = "Directly install .apk, .apks, .xapk, or .apkm without patching",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Install_mobile) }
            )
        }

        if (wifiShareState.running && wifiShareState.url != null) {
            SurfaceCard(cornerRadius = Defaults.CornerLargeIncreased) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Defaults.SpaceMedium),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Wi-Fi Share Active",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${wifiShareState.fileName} · ${wifiShareState.downloadsServed} served",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = { wifiShareServer.stop() }) { Text("Stop") }
                }
            }
        }

        SettingsGroup {
            SettingsItem(
                onClick = { showDohProxy = true },
                title = "DNS-over-HTTPS & Proxy",
                subtitle = "Cloudflare, Google, Quad9, AdGuard DoH & HTTP/SOCKS5 proxy",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Dns) }
            )
            SettingsItem(
                onClick = { showWifiShare = true },
                title = "Local Wi-Fi Quick Share",
                subtitle = "Share APKs or backups over LAN with a scannable QR code",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Qr_code_2) }
            )
            SettingsItem(
                onClick = { showWebDav = true },
                title = "WebDAV Cloud Sync",
                subtitle = "Sync encrypted .patchbox backups with Nextcloud / WebDAV",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Cloud_upload) }
            )
        }

        SettingsGroup {
            SettingsItem(
                onClick = { showPatchDiff = true },
                title = "Patch Diff Viewer",
                subtitle = "See added/removed patches & version changes per source",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Difference) }
            )
            SettingsItem(
                onClick = { showRunHistory = true },
                title = "Run History & Speed Log",
                subtitle = "Recent downloads (MB/s), installs, and rollbacks",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.History) }
            )
            SettingsItem(
                onClick = { showRollback = true },
                title = "1-Tap Rollback",
                subtitle = "Restore previous single-APK builds saved before updates",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Undo) }
            )
            SettingsItem(
                onClick = { showBranding = true },
                title = "Icon & Branding Studio",
                subtitle = "Switch launcher icon or build custom icons & headers",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Palette) }
            )
        }

        SettingsGroup {
            SettingsItem(
                onClick = { backupSaver.launch("backup.patchbox") },
                title = "Export Encrypted Backup",
                subtitle = "Save settings, sources, presets & key to one AES-256 .patchbox file",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Lock) }
            )
            SettingsItem(
                onClick = { backupPicker.launch(arrayOf("*/*")) },
                title = "Restore Encrypted Backup",
                subtitle = "Decrypt and restore full settings, sources, presets & key",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Key) }
            )
        }

        SettingsGroup {
            SettingsItem(
                onClick = { showHealthGuard = true },
                title = "Battery & Thermal Guard",
                subtitle = "Pause queue runs on low battery or high temperature",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Thermostat) }
            )
            SettingsItem(
                onClick = { showMirrorOrder = true },
                title = "Mirror Fallback Order",
                subtitle = "Reorder APKMirror, APKPure & Uptodown fallback buttons",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Sort) }
            )
            SettingsItem(
                onClick = { showConflicts = true },
                title = "Conflict & Dependency Checker",
                subtitle = "Detect duplicate patches, rename clashes & missing MicroG",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Health_and_safety) }
            )
            SettingsItem(
                onClick = { showCloner = true },
                title = "App Cloning Helper",
                subtitle = "Find cloneable apps & copy side-by-side package IDs",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Content_copy) }
            )
            SettingsItem(
                onClick = { showMerger = true },
                title = "Split APK Merger",
                subtitle = "Combine .apks/.xapk/.apkm into one signed .apk file",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Merge) }
            )
        }

        SettingsGroup {
            SettingsSwitchItem(
                checked = autoDeleteStock,
                onToggle = { scope.launch { prefs.autoDeleteStockApkAfterInstall.update(!autoDeleteStock) } },
                icon = MaterialSymbols.Rounded.Delete,
                title = "Auto-delete stock APK after install",
                subtitle = "Frees storage automatically once a patched app installs"
            )
            SettingsSwitchItem(
                checked = autoPatchNotifyBatch,
                onToggle = { scope.launch { prefs.autoPatchNotifyBatch.update(!autoPatchNotifyBatch) } },
                icon = MaterialSymbols.Rounded.Notifications_active,
                title = "1-tap Patch Outdated action",
                subtitle = "Show a quick batch-patch button on queue notifications"
            )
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
    var uri: Uri? = null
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
    patchBundleRepository: PatchBundleRepository,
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

    val qrImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val decoded = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val bmp = BitmapFactory.decodeStream(stream) ?: return@use null
                        presetStore.decodeQrFromBitmap(bmp)
                    }
                }
                if (decoded == null) {
                    messages.show("Could not find a QR code in that image")
                } else {
                    presetStore.importFromText(decoded).onSuccess {
                        presets = presetStore.listPresets()
                        messages.show("Imported preset \"${it.name}\" from QR!")
                    }.onFailure {
                        importText = decoded
                        messages.show("QR decoded; paste/verify JSON below")
                    }
                }
            }
        }
    }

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
                primaryText = "Scan QR image",
                onPrimaryClick = { qrImagePicker.launch(arrayOf("image/*")) },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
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
                            subtitle = "${preset.sourceUrls.size} source(s) · Tap for QR",
                            leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Qr_code) },
                            trailingContent = {
                                Row {
                                    IconButton(onClick = {
                                        scope.launch {
                                            val added = patchBundleRepository.createRemotes(preset.sourceUrls)
                                            messages.show(
                                                if (added.isNotEmpty()) "Applied \"${preset.name}\" (${added.size} added)"
                                                else "All sources from \"${preset.name}\" already added"
                                            )
                                        }
                                    }) {
                                        ThemedIcon(icon = MaterialSymbols.Rounded.Play_arrow)
                                    }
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
private fun DialogHostScope.ApkExtractorDialog(
    extractor: ApkExtractor,
    onPickApp: (ExtractableApp) -> Unit,
    onDismiss: () -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var apps by remember { mutableStateOf<List<ExtractableApp>>(emptyList()) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        apps = extractor.listApps()
        loading = false
    }

    val filtered = remember(apps, query) {
        if (query.isBlank()) apps.take(40)
        else apps.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }.take(40)
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Extract Installed APK",
        description = "Pick an app to save as .apk or split .apks archive.",
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.close),
                onPrimaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search installed apps…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (loading) {
                Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            } else {
                SettingsGroup {
                    filtered.forEach { item ->
                        val mb = String.format(Locale.US, "%.1f MB", item.totalSizeBytes / (1024f * 1024f))
                        val kind = if (item.isSplit) "split .apks" else ".apk"
                        SettingsItem(
                            onClick = { onPickApp(item) },
                            title = item.label,
                            subtitle = "${item.versionName ?: "?"} · $kind · $mb",
                            leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Download) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogHostScope.MicroGDialog(
    helper: MicroGHelper,
    onDismiss: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    val status = remember { helper.checkStatus() }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "MicroG / GmsCore Helper",
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.close),
                onPrimaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            if (status.isInstalled) {
                Text(
                    text = "Installed: ${status.installedPackage} (${status.versionName ?: "unknown"})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                val optNote = when (status.ignoringBatteryOptimizations) {
                    true -> "Battery optimization: Unrestricted (OK)"
                    false -> "Battery optimization is ON — may break notifications & sign-in!"
                    null -> "Battery optimization status unavailable"
                }
                Footnote(
                    text = optNote,
                    tone = when (status.ignoringBatteryOptimizations) {
                        true -> SemanticTone.Success
                        false -> SemanticTone.Warning
                        null -> SemanticTone.Neutral
                    }
                )
                if (status.ignoringBatteryOptimizations == false) {
                    Button(
                        onClick = { helper.openBatteryOptimizationSettings(status.installedPackage!!) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Disable battery optimization") }
                }
            } else {
                Footnote(
                    text = "No MicroG / GmsCore build detected. Non-root patched YouTube & Music need GmsCore for Google login and notifications.",
                    tone = SemanticTone.Warning
                )
            }
            OutlinedButton(
                onClick = { runCatching { uriHandler.openUri(MicroGHelper.REVANCED_GMSCORE_RELEASES) } },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Open ReVanced GmsCore Releases") }
            OutlinedButton(
                onClick = { runCatching { uriHandler.openUri(MicroGHelper.MICROG_RELEASES) } },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Open microG Releases") }
        }
    }
}

@Composable
private fun DialogHostScope.SourceKeyPinDialog(
    pinner: SourceKeyPinner,
    sources: List<app.morphe.manager.domain.bundles.PatchBundleSource>,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<PinAuditEntry>>(emptyList()) }

    LaunchedEffect(sources) {
        entries = pinner.auditAndPin(sources)
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Source Signing-Key Pinning",
        description = "Tracks each remote source's first-seen signing key to alert you if a key unexpectedly changes.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Reset pins",
                onPrimaryClick = {
                    scope.launch {
                        pinner.resetAll()
                        entries = pinner.auditAndPin(sources)
                        messages.show("Signing key pins refreshed")
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            if (entries.isEmpty()) {
                Text(
                    text = "No remote patch sources configured.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = dialogSecondaryTextColor()
                )
            } else {
                entries.forEach { entry ->
                    val statusText = when (val s = entry.status) {
                        PinAuditStatus.Verified -> "Verified · ${entry.currentFingerprint?.take(16)}…"
                        PinAuditStatus.PinnedNew -> "Newly pinned · ${entry.currentFingerprint?.take(16)}…"
                        PinAuditStatus.Unsigned -> "Unsigned bundle (no key to pin)"
                        is PinAuditStatus.Changed -> "KEY CHANGED! Expected ${s.pinnedFingerprint.take(12)}…, got ${s.currentFingerprint.take(12)}…"
                    }
                    val tone = when (entry.status) {
                        is PinAuditStatus.Changed -> SemanticTone.Error
                        PinAuditStatus.Verified, PinAuditStatus.PinnedNew -> SemanticTone.Success
                        PinAuditStatus.Unsigned -> SemanticTone.Neutral
                    }
                    Footnote(text = "${entry.sourceName}: $statusText", tone = tone)
                    val changed = entry.status as? PinAuditStatus.Changed
                    if (changed != null) {
                        TextButton(onClick = {
                            scope.launch {
                                pinner.acceptNewKey(entry.endpoint, changed.currentFingerprint)
                                entries = pinner.auditAndPin(sources)
                                messages.show("Accepted new key for ${entry.sourceName}")
                            }
                        }) { Text("Trust new key") }
                    }
                }
            }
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
