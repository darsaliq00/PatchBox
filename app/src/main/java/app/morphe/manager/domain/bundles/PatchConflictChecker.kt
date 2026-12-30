/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.bundles

import app.morphe.manager.domain.play.MicroGHelper
import app.morphe.manager.patcher.patch.PatchBundleInfo

enum class ConflictSeverity {
    INFO,
    WARNING,
    ERROR
}

data class PatchConflictIssue(
    val title: String,
    val detail: String,
    val severity: ConflictSeverity
)

/**
 * Inspects loaded enabled patch bundles and device state to detect cross-source duplicate patches,
 * mutually exclusive branding/package-name collisions, and missing GmsCore/MicroG dependencies.
 */
class PatchConflictChecker(private val microGHelper: MicroGHelper) {

    fun analyze(
        bundles: Map<Int, PatchBundleInfo.Global>,
        sourcesByUid: Map<Int, PatchBundleSource>
    ): List<PatchConflictIssue> {
        val issues = mutableListOf<PatchConflictIssue>()
        val enabledBundles = bundles.filter { (uid, info) ->
            info.enabled && (sourcesByUid[uid]?.enabled ?: true)
        }

        // 1. Cross-source duplicate patch names targeting the same package
        val byPkgAndPatch = mutableMapOf<Pair<String, String>, MutableSet<String>>()
        for ((uid, info) in enabledBundles) {
            val bundleName = sourcesByUid[uid]?.displayTitle ?: info.name
            for (patch in info.patches) {
                val normPatch = patch.displayName.trim().lowercase()
                for (compat in patch.compatiblePackages.orEmpty()) {
                    val pkg = compat.packageName ?: continue
                    byPkgAndPatch.getOrPut(pkg to normPatch) { mutableSetOf() } += bundleName
                }
            }
        }
        for ((key, sources) in byPkgAndPatch) {
            if (sources.size > 1) {
                val (pkg, patchName) = key
                issues += PatchConflictIssue(
                    title = "Duplicate patch across sources ($pkg)",
                    detail = "\"$patchName\" appears in ${sources.joinToString(" & ")}. Keep only one enabled per app to avoid conflicts.",
                    severity = ConflictSeverity.WARNING
                )
            }
        }

        // 2. Check GmsCore / MicroG companion dependency
        val needsGmsCore = enabledBundles.values.any { info ->
            info.patches.any { p ->
                val lower = p.displayName.lowercase()
                (lower.contains("gmscore") || lower.contains("microg")) &&
                    p.compatiblePackages.orEmpty().any {
                        it.packageName == "com.google.android.youtube" ||
                            it.packageName == "com.google.android.apps.youtube.music"
                    }
            }
        }
        if (needsGmsCore && !microGHelper.checkStatus().isInstalled) {
            issues += PatchConflictIssue(
                title = "Missing MicroG / GmsCore companion",
                detail = "Your enabled sources include GmsCore patches for YouTube/Music, but no MicroG/GmsCore build is installed. Open MicroG Helper in PatchBox Tools.",
                severity = ConflictSeverity.ERROR
            )
        }

        // 3. Multiple custom-branding or package-rename patches for same package
        val renameProviders = mutableMapOf<String, MutableSet<String>>()
        for ((uid, info) in enabledBundles) {
            val bundleName = sourcesByUid[uid]?.displayTitle ?: info.name
            for (patch in info.patches) {
                val lower = patch.displayName.lowercase()
                if (lower.contains("change package") || lower.contains("rename package") || lower.contains("clone")) {
                    for (compat in patch.compatiblePackages.orEmpty()) {
                        val pkg = compat.packageName ?: continue
                        renameProviders.getOrPut(pkg) { mutableSetOf() } += bundleName
                    }
                }
            }
        }
        for ((pkg, sources) in renameProviders) {
            if (sources.size > 1) {
                issues += PatchConflictIssue(
                    title = "Multiple clone/rename patches ($pkg)",
                    detail = "${sources.joinToString(" & ")} both provide package-rename patches. Pick only one when cloning.",
                    severity = ConflictSeverity.WARNING
                )
            }
        }

        if (issues.isEmpty() && enabledBundles.isNotEmpty()) {
            issues += PatchConflictIssue(
                title = "No conflicts detected",
                detail = "Scanned ${enabledBundles.size} enabled source(s) and companion dependencies.",
                severity = ConflictSeverity.INFO
            )
        }

        return issues.sortedByDescending { it.severity.ordinal }
    }
}
