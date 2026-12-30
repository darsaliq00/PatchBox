/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.bundles

import app.morphe.manager.patcher.patch.PatchBundleInfo

data class CloneableAppInfo(
    val packageName: String,
    val displayName: String,
    val bundleName: String,
    val patchName: String,
    val suggestedClonePackage: String,
    val needsGmsCore: Boolean
)

/**
 * Finds apps whose loaded patch bundles include a package-rename / cloning patch so users
 * can install a second copy side-by-side with the stock app.
 */
class AppCloneHelper {

    fun findCloneableApps(
        bundles: Map<Int, PatchBundleInfo.Global>,
        sourcesByUid: Map<Int, PatchBundleSource>
    ): List<CloneableAppInfo> {
        val seen = mutableSetOf<String>()
        val results = mutableListOf<CloneableAppInfo>()

        for ((uid, info) in bundles) {
            val bundleName = sourcesByUid[uid]?.displayTitle ?: info.name
            for (patch in info.patches) {
                val lower = patch.displayName.lowercase()
                val isClonePatch = lower.contains("change package") ||
                    lower.contains("rename package") ||
                    lower.contains("clone")
                if (!isClonePatch) continue

                for (compat in patch.compatiblePackages.orEmpty()) {
                    val pkg = compat.packageName ?: continue
                    if (!seen.add("$pkg:$bundleName:${patch.name}")) continue
                    val display = compat.displayName?.takeIf { it.isNotBlank() } ?: pkg
                    val needsGms = pkg == "com.google.android.youtube" ||
                        pkg == "com.google.android.apps.youtube.music"
                    results += CloneableAppInfo(
                        packageName = pkg,
                        displayName = display,
                        bundleName = bundleName,
                        patchName = patch.displayName,
                        suggestedClonePackage = "$pkg.patchbox",
                        needsGmsCore = needsGms
                    )
                }
            }
        }
        return results.sortedBy { it.displayName.lowercase() }
    }
}
