/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.ui.screen.settings.system

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.morphe.manager.R
import app.morphe.manager.domain.apk.SplitApkMerger
import app.morphe.manager.domain.apk.SplitMergeReport
import app.morphe.manager.domain.bundles.AppCloneHelper
import app.morphe.manager.domain.bundles.CloneableAppInfo
import app.morphe.manager.domain.bundles.ConflictSeverity
import app.morphe.manager.domain.bundles.PatchConflictChecker
import app.morphe.manager.domain.bundles.PatchConflictIssue
import app.morphe.manager.domain.health.DeviceHealthGuard
import app.morphe.manager.domain.manager.ApkMirrorSite
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.notification.UserMessages
import app.morphe.manager.ui.screen.shared.*
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun DialogHostScope.HealthGuardDialog(
    guard: DeviceHealthGuard,
    prefs: PreferencesManager,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val enabled by prefs.thermalGuardEnabled.getAsState()
    val minBattery by prefs.minBatteryPercent.getAsState()
    val maxTemp by prefs.maxTempCelsius.getAsState()
    var minBattText by remember(minBattery) { mutableStateOf(minBattery.toString()) }
    var maxTempText by remember(maxTemp) { mutableStateOf(maxTemp.toString()) }
    val status = remember(minBattery, maxTemp) { guard.check(minBattery, maxTemp) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Battery & Thermal Guard",
        description = "Pauses background queue downloads when battery is low or your phone is running warm.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Save",
                onPrimaryClick = {
                    val b = minBattText.toIntOrNull()?.coerceIn(5, 80) ?: 20
                    val t = maxTempText.toIntOrNull()?.coerceIn(35, 55) ?: 43
                    scope.launch {
                        prefs.minBatteryPercent.update(b)
                        prefs.maxTempCelsius.update(t)
                        messages.show("Health guard saved ($b% · ${t}°C)")
                        onDismiss()
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            val chargingStr = if (status.isCharging) " · Charging" else ""
            val summary = "Battery: ${status.batteryPercent}%$chargingStr · Temp: ${String.format(Locale.US, "%.1f°C", status.temperatureCelsius)}"
            Footnote(
                text = if (status.isHealthy) "$summary (OK)" else "$summary — ${status.warnings.joinToString()}",
                tone = if (status.isHealthy) SemanticTone.Success else SemanticTone.Warning
            )
            SettingsSwitchItem(
                checked = enabled,
                onToggle = { scope.launch { prefs.thermalGuardEnabled.update(!enabled) } },
                icon = MaterialSymbols.Rounded.Thermostat,
                title = "Enable health guard",
                subtitle = "Protect battery during background tasks"
            )
            OutlinedTextField(
                value = minBattText,
                onValueChange = { minBattText = it.filter(Char::isDigit).take(2) },
                label = { Text("Min battery % (5–80)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = maxTempText,
                onValueChange = { maxTempText = it.filter(Char::isDigit).take(2) },
                label = { Text("Max temperature °C (35–55)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
internal fun DialogHostScope.MirrorOrderDialog(
    prefs: PreferencesManager,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val savedRaw by prefs.mirrorFallbackOrder.getAsState()
    var order by remember(savedRaw) { mutableStateOf(ApkMirrorSite.parseOrder(savedRaw)) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Mirror Fallback Order",
        description = "Sets the order of APK mirror buttons shown when direct Play downloads need a fallback.",
        footer = {
            AppDialogButtonRow(
                primaryText = "Save",
                onPrimaryClick = {
                    scope.launch {
                        prefs.mirrorFallbackOrder.update(ApkMirrorSite.serialize(order))
                        messages.show("Saved mirror order: ${order.joinToString(" → ") { it.label }}")
                        onDismiss()
                    }
                },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        SettingsGroup {
            order.forEachIndexed { idx, site ->
                SettingsItem(
                    onClick = {},
                    title = "${idx + 1}. ${site.label}",
                    subtitle = if (idx == 0) "Primary fallback mirror" else "Fallback #$idx",
                    leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Public) },
                    trailingContent = {
                        Row {
                            IconButton(
                                enabled = idx > 0,
                                onClick = { order = ApkMirrorSite.moveUp(order, site) }
                            ) { ThemedIcon(icon = MaterialSymbols.Rounded.Arrow_upward) }
                            IconButton(
                                enabled = idx < order.lastIndex,
                                onClick = { order = ApkMirrorSite.moveDown(order, site) }
                            ) { ThemedIcon(icon = MaterialSymbols.Rounded.Arrow_downward) }
                        }
                    }
                )
            }
        }
    }
}

@Composable
internal fun DialogHostScope.ConflictCheckerDialog(
    checker: PatchConflictChecker,
    patchBundleRepository: PatchBundleRepository,
    onDismiss: () -> Unit
) {
    val bundles by patchBundleRepository.allBundlesInfoFlow.collectAsStateWithLifecycle(initialValue = emptyMap())
    val sources by patchBundleRepository.sources.collectAsStateWithLifecycle(initialValue = emptyList())
    val sourcesByUid = remember(sources) { sources.associateBy { it.uid } }
    val issues: List<PatchConflictIssue> = remember(bundles, sourcesByUid) {
        checker.analyze(bundles, sourcesByUid)
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Conflict & Dependency Checker",
        description = "Scans enabled sources for duplicate patches, rename collisions, and missing MicroG/GmsCore.",
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.close),
                onPrimaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            if (issues.isEmpty()) {
                Text("No loaded sources to check yet.", style = MaterialTheme.typography.bodyMedium, color = dialogSecondaryTextColor())
            } else {
                issues.forEach { issue ->
                    val tone = when (issue.severity) {
                        ConflictSeverity.ERROR -> SemanticTone.Error
                        ConflictSeverity.WARNING -> SemanticTone.Warning
                        ConflictSeverity.INFO -> SemanticTone.Success
                    }
                    Footnote(text = "${issue.title}: ${issue.detail}", tone = tone)
                }
            }
        }
    }
}

@Composable
internal fun DialogHostScope.AppCloneDialog(
    helper: AppCloneHelper,
    patchBundleRepository: PatchBundleRepository,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val bundles by patchBundleRepository.allBundlesInfoFlow.collectAsStateWithLifecycle(initialValue = emptyMap())
    val sources by patchBundleRepository.sources.collectAsStateWithLifecycle(initialValue = emptyList())
    val sourcesByUid = remember(sources) { sources.associateBy { it.uid } }
    val items: List<CloneableAppInfo> = remember(bundles, sourcesByUid) {
        helper.findCloneableApps(bundles, sourcesByUid)
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "App Cloning Helper",
        description = "Apps whose patch bundles include a package-rename patch so you can run a second copy alongside the original.",
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.close),
                onPrimaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            Footnote(
                text = "Tip: Enable the package-rename patch when patching and paste a unique package ID (tap any row below to copy a suggested ID). Keep GmsCore installed for cloned YouTube/Music.",
                tone = SemanticTone.Neutral
            )
            if (items.isEmpty()) {
                Text(
                    "No clone/rename patches found in your currently loaded sources.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = dialogSecondaryTextColor()
                )
            } else {
                SettingsGroup {
                    items.forEach { item ->
                        SettingsItem(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Clone package", item.suggestedClonePackage))
                                messages.show("Copied ${item.suggestedClonePackage}")
                            },
                            title = item.displayName,
                            subtitle = "${item.bundleName} · ${item.patchName}\nSuggested: ${item.suggestedClonePackage}" +
                                if (item.needsGmsCore) " (needs GmsCore)" else "",
                            leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Content_copy) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DialogHostScope.SplitMergerDialog(
    merger: SplitApkMerger,
    messages: UserMessages,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var pickedSource by remember { mutableStateOf<Uri?>(null) }
    var busyStatus by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<SplitMergeReport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val destLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { destUri ->
        val src = pickedSource
        if (destUri != null && src != null) {
            scope.launch {
                error = null
                report = null
                busyStatus = "Starting merge…"
                val res = merger.mergeToUri(src, destUri) { busyStatus = it }
                busyStatus = null
                res.onSuccess {
                    report = it
                    messages.show("Merged ${it.splitsMerged} split(s) into single APK!")
                }.onFailure { err ->
                    error = err.message ?: "Merge failed"
                }
            }
        }
    }

    val srcLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { srcUri ->
        if (srcUri != null) {
            pickedSource = srcUri
            destLauncher.launch("merged.apk")
        }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "Split APK Merger",
        description = "Combines .apks / .xapk / .apkm splits into one signed .apk file.",
        footer = {
            AppDialogButtonRow(
                primaryText = if (busyStatus != null) "Merging…" else "Pick split bundle",
                onPrimaryClick = { if (busyStatus == null) srcLauncher.launch(arrayOf("*/*")) },
                secondaryText = stringResource(R.string.close),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
            busyStatus?.let { status ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(status, style = MaterialTheme.typography.bodySmall)
                }
            }
            error?.let { Footnote(text = it, tone = SemanticTone.Error) }
            report?.let { r ->
                val mb = String.format(Locale.US, "%.1f MB", r.outputBytes / (1024f * 1024f))
                Text(
                    text = "Base: ${r.baseApkName} + ${r.splitsMerged} split(s) · +${r.entriesAdded} entries · $mb",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Footnote(
                    text = r.note,
                    tone = if (r.signed) SemanticTone.Success else SemanticTone.Warning
                )
            }
        }
    }
}
