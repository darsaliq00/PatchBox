/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.ui.screen.discover

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.domain.discover.DiscoverAppItem
import app.morphe.manager.domain.discover.DiscoverScanResult
import app.morphe.manager.domain.discover.PatchableAppScanner
import app.morphe.manager.domain.repository.DirectorySourceEntry
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.notification.UserMessages
import app.morphe.manager.ui.screen.shared.*
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private enum class DiscoverFilter(val label: String) {
    ALL("All"),
    ONLINE("New online"),
    READY("Ready"),
    PATCHED("Patched")
}

/**
 * 4th main tab: scans installed apps on the device, checks added + online patch catalogs,
 * and lets users consent-add recommended third-party sources or jump straight into patching.
 */
@Composable
fun DiscoverPage(
    bottomBarHeight: Dp,
    onPatchApp: (packageName: String) -> Unit,
    onSourceAdded: () -> Unit,
    onHeaderHeightChange: (Dp) -> Unit,
    scanner: PatchableAppScanner = koinInject(),
    patchBundleRepository: PatchBundleRepository = koinInject(),
    messages: UserMessages = koinInject()
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var loading by remember { mutableStateOf(true) }
    var deepScanning by remember { mutableStateOf(false) }
    var scanResult by remember { mutableStateOf<DiscoverScanResult?>(null) }
    var filter by remember { mutableStateOf(DiscoverFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var pendingConsent by remember { mutableStateOf<Pair<DiscoverAppItem, DirectorySourceEntry>?>(null) }
    var addingSource by remember { mutableStateOf(false) }

    fun runScan(deep: Boolean = false) {
        scope.launch {
            if (deep) deepScanning = true else loading = true
            scanResult = scanner.scan(includeSystemApps = false, deepScan = deep)
            loading = false
            deepScanning = false
        }
    }

    LaunchedEffect(Unit) { runScan(deep = false) }

    DialogHost(target = pendingConsent) { (appItem, source) ->
        ConfirmDialog(
            title = "Add ${source.name}?",
            message = "Download the recommended patch bundle from ${source.url} to patch ${appItem.label}?\n\n${source.description}",
            primaryText = if (addingSource) "Adding…" else "Add & download",
            isPrimaryDestructive = false,
            onDismiss = { if (!addingSource) pendingConsent = null },
            onConfirm = {
                if (addingSource) return@ConfirmDialog
                addingSource = true
                scope.launch {
                    val targetUrl = source.bundleUrl.ifBlank { source.url }
                    val addedUids = patchBundleRepository.createRemotes(listOf(targetUrl))
                    addingSource = false
                    pendingConsent = null
                    if (addedUids.isNotEmpty()) {
                        messages.show("Added ${source.name}! Downloading patches…")
                        onSourceAdded()
                        runScan(deep = false)
                    } else {
                        messages.show("Source already added or could not be added.")
                    }
                }
            }
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .onSizeChanged { onHeaderHeightChange(with(density) { it.height.toDp() }) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Defaults.SpaceLarge, vertical = Defaults.SpaceSmall),
                    verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.discover),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold
                            )
                            val sub = scanResult?.let {
                                "Scanned ${it.totalAppsScanned} apps · ${it.recommendedOnline.size} online · ${it.readyToPatch.size} ready"
                            } ?: "Scanning installed apps…"
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row {
                            IconButton(
                                enabled = !loading && !deepScanning,
                                onClick = { runScan(deep = true) }
                            ) {
                                ThemedIcon(icon = MaterialSymbols.Rounded.Cloud_download)
                            }
                            IconButton(
                                enabled = !loading && !deepScanning,
                                onClick = { runScan(deep = false) }
                            ) {
                                ThemedIcon(icon = MaterialSymbols.Rounded.Refresh)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Search patchable apps…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DiscoverFilter.entries.forEach { chip ->
                            FilterChip(
                                selected = filter == chip,
                                onClick = { filter = chip },
                                label = { Text(chip.label) }
                            )
                        }
                    }
                }
            }

            if (loading || deepScanning) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = if (deepScanning) "Checking online patch lists…" else "Scanning installed apps…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                val res = scanResult
                fun matches(item: DiscoverAppItem): Boolean {
                    if (query.isBlank()) return true
                    return item.label.contains(query, ignoreCase = true) ||
                        item.packageName.contains(query, ignoreCase = true) ||
                        item.readySourceNames.any { it.contains(query, ignoreCase = true) } ||
                        item.onlineSources.any { it.name.contains(query, ignoreCase = true) }
                }

                val showOnline = filter == DiscoverFilter.ALL || filter == DiscoverFilter.ONLINE
                val showReady = filter == DiscoverFilter.ALL || filter == DiscoverFilter.READY
                val showPatched = filter == DiscoverFilter.ALL || filter == DiscoverFilter.PATCHED

                val onlineItems = if (showOnline) res?.recommendedOnline.orEmpty().filter(::matches) else emptyList()
                val readyItems = if (showReady) res?.readyToPatch.orEmpty().filter(::matches) else emptyList()
                val patchedItems = if (showPatched) res?.alreadyPatched.orEmpty().filter(::matches) else emptyList()

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = Defaults.SpaceLarge,
                        end = Defaults.SpaceLarge,
                        top = Defaults.SpaceSmall,
                        bottom = bottomBarHeight + 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(Defaults.SpaceMedium)
                ) {
                    if (onlineItems.isEmpty() && readyItems.isEmpty() && patchedItems.isEmpty()) {
                        item {
                            EmptyState(
                                message = "No matching patchable apps found. Tap the refresh icon to scan again.",
                                icon = MaterialSymbols.Rounded.Search_off
                            )
                        }
                    }

                    if (onlineItems.isNotEmpty()) {
                        item {
                            Text(
                                text = "Recommended online sources",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(onlineItems, key = { "online_${it.packageName}" }) { item ->
                            val source = item.onlineSources.first()
                            DiscoverAppCard(
                                item = item,
                                subtitle = "${item.installedVersion ?: "installed"} · Suggested: ${source.name}",
                                actionLabel = "Add",
                                onClick = { pendingConsent = item to source }
                            )
                        }
                    }

                    if (readyItems.isNotEmpty()) {
                        item {
                            Text(
                                text = "Ready to patch",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(readyItems, key = { "ready_${it.packageName}" }) { item ->
                            DiscoverAppCard(
                                item = item,
                                subtitle = "${item.installedVersion ?: "installed"} · ${item.readySourceNames.joinToString()}",
                                actionLabel = "Patch",
                                onClick = { onPatchApp(item.packageName) }
                            )
                        }
                    }

                    if (patchedItems.isNotEmpty()) {
                        item {
                            Text(
                                text = "Already patched",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        items(patchedItems, key = { "patched_${it.packageName}" }) { item ->
                            DiscoverAppCard(
                                item = item,
                                subtitle = "${item.installedVersion ?: "installed"} · Patched",
                                actionLabel = "Open",
                                onClick = { onPatchApp(item.packageName) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverAppCard(
    item: DiscoverAppItem,
    subtitle: String,
    actionLabel: String,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var iconBitmap by remember(item.packageName) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(item.packageName) {
        iconBitmap = withContext(Dispatchers.IO) {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(item.packageName)
                val size = 96
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
                bmp
            }.getOrNull()
        }
    }

    SurfaceCard(cornerRadius = Defaults.CornerLargeIncreased) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Defaults.SpaceMedium, vertical = Defaults.SpaceMedium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap!!.asImageBitmap(),
                    contentDescription = item.label,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            } else {
                ThemedIcon(icon = MaterialSymbols.Rounded.Android, modifier = Modifier.size(44.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilledTonalButton(onClick = onClick) {
                Text(actionLabel)
            }
        }
    }
}
