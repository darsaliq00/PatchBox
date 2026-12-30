/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.discover

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import app.morphe.manager.domain.bundles.AppVersionCatalog
import app.morphe.manager.domain.bundles.RemotePatchBundle
import app.morphe.manager.domain.repository.DirectorySourceEntry
import app.morphe.manager.domain.repository.InstalledAppRepository
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.domain.repository.SourceDirectoryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** One installed app matched against either an added patch bundle or an online directory source. */
data class DiscoverAppItem(
    val packageName: String,
    val label: String,
    val installedVersion: String?,
    val isAlreadyPatched: Boolean,
    val readySourceNames: List<String>,
    val onlineSources: List<DirectorySourceEntry>
) {
    val isReadyToPatch: Boolean get() = readySourceNames.isNotEmpty() && !isAlreadyPatched
    val hasNewOnlineSource: Boolean get() = onlineSources.isNotEmpty()
}

data class DiscoverScanResult(
    val readyToPatch: List<DiscoverAppItem>,
    val recommendedOnline: List<DiscoverAppItem>,
    val alreadyPatched: List<DiscoverAppItem>,
    val totalAppsScanned: Int
)

/**
 * Scans installed apps on the device and matches them against:
 * 1. Already-added patch bundles (via [AppVersionCatalog]).
 * 2. Online third-party patch repositories (via [SourceDirectoryRepository]).
 *
 * Preinstalled apps like YouTube, YouTube Music, and Gboard are always included when launchable,
 * updated system apps, or explicitly listed in the online directory.
 */
class PatchableAppScanner(
    private val app: Application,
    private val patchBundleRepository: PatchBundleRepository,
    private val versionCatalog: AppVersionCatalog,
    private val installedAppRepository: InstalledAppRepository,
    private val sourceDirectoryRepository: SourceDirectoryRepository
) {
    suspend fun scan(
        includeSystemApps: Boolean = false,
        deepScan: Boolean = false
    ): DiscoverScanResult = withContext(Dispatchers.IO) {
        val pm = app.packageManager
        val directoryEntries = sourceDirectoryRepository.load().let { base ->
            if (deepScan) {
                sourceDirectoryRepository.deepScanPackages(base)
                sourceDirectoryRepository.load()
            } else base
        }

        val addedSources = patchBundleRepository.sources.value
        val addedEndpoints = addedSources
            .mapNotNull { (it as? RemotePatchBundle)?.endpoint?.lowercase() }
            .toSet()

        val compatibleByPkg = versionCatalog.loadedVersions.value.orEmpty()
        val patchedPkgs = runCatching { installedAppRepository.getAll().first() }
            .getOrDefault(emptyList())
            .map { it.currentPackageName }
            .toSet()

        val knownOnlinePkgs = directoryEntries.flatMap { it.packages }.toSet()
        val apps = runCatching { pm.getInstalledApplications(PackageManager.GET_META_DATA) }
            .getOrDefault(emptyList())

        val candidates = apps.filter { info ->
            if (info.packageName == app.packageName) return@filter false
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSystem = (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            val launchable = pm.getLaunchIntentForPackage(info.packageName) != null
            includeSystemApps || !isSystem || isUpdatedSystem || launchable || info.packageName in knownOnlinePkgs
        }

        val ready = mutableListOf<DiscoverAppItem>()
        val online = mutableListOf<DiscoverAppItem>()
        val patched = mutableListOf<DiscoverAppItem>()

        for (info in candidates) {
            val pkg = info.packageName
            val readyNames = compatibleByPkg[pkg]
                ?.map { it.bundleName }
                ?.distinct()
                .orEmpty()

            val matchingOnline = directoryEntries.filter { entry ->
                pkg in entry.packages && !isSourceAdded(entry, addedEndpoints)
            }

            if (readyNames.isEmpty() && matchingOnline.isEmpty()) continue

            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg)
            val version = runCatching { pm.getPackageInfo(pkg, 0).versionName }.getOrNull()
            val isPatched = pkg in patchedPkgs

            val item = DiscoverAppItem(
                packageName = pkg,
                label = label,
                installedVersion = version,
                isAlreadyPatched = isPatched,
                readySourceNames = readyNames,
                onlineSources = matchingOnline
            )

            if (isPatched) {
                patched += item
            } else {
                if (matchingOnline.isNotEmpty()) online += item
                if (readyNames.isNotEmpty()) ready += item
            }
        }

        DiscoverScanResult(
            readyToPatch = ready.sortedBy { it.label.lowercase() },
            recommendedOnline = online.sortedBy { it.label.lowercase() },
            alreadyPatched = patched.sortedBy { it.label.lowercase() },
            totalAppsScanned = candidates.size
        )
    }

    private fun isSourceAdded(entry: DirectorySourceEntry, addedEndpoints: Set<String>): Boolean {
        val repoUrl = entry.url.trimEnd('/').lowercase()
        val bundleUrl = entry.bundleUrl.lowercase()
        val repoPath = repoUrl.removePrefix("https://github.com/").removePrefix("https://")
        return addedEndpoints.any { ep ->
            ep == bundleUrl || ep == repoUrl || (repoPath.isNotBlank() && ep.contains(repoPath))
        }
    }
}
