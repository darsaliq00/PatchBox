/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.bundles

import android.app.Application
import app.morphe.manager.patcher.patch.PatchBundleInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PatchSnapshotItem(
    val name: String,
    val displayName: String,
    val description: String = "",
    val category: String = ""
)

@Serializable
data class BundleSnapshot(
    val uid: Int,
    val name: String,
    val version: String = "",
    val savedAtMs: Long = System.currentTimeMillis(),
    val patches: List<PatchSnapshotItem> = emptyList()
)

@Serializable
private data class PatchSnapshotsFile(
    val snapshots: Map<Int, BundleSnapshot> = emptyMap()
)

data class BundlePatchDiff(
    val uid: Int,
    val name: String,
    val previousVersion: String?,
    val currentVersion: String,
    val hasBaseline: Boolean,
    val totalPatches: Int,
    val added: List<PatchSnapshotItem>,
    val removed: List<PatchSnapshotItem>
)

/**
 * Tracks local snapshots of loaded patch bundles so users can diff added/removed patches
 * and version changes after updating any source.
 */
class PatchDiffStore(
    private val app: Application,
    private val json: Json
) {
    private val file: File
        get() = File(app.filesDir, "patchbox_patch_snapshots.json")

    suspend fun computeDiffs(
        bundles: Map<Int, PatchBundleInfo.Global>,
        sourcesByUid: Map<Int, PatchBundleSource>
    ): List<BundlePatchDiff> = withContext(Dispatchers.IO) {
        val saved = readAll()
        bundles.entries.map { (uid, info) ->
            val src = sourcesByUid[uid]
            val currentName = src?.displayTitle ?: info.name
            val currentVersion = src?.version ?: "unknown"
            val currentItems = info.patches.map { p ->
                PatchSnapshotItem(
                    name = p.name,
                    displayName = p.displayName,
                    description = p.description.orEmpty(),
                    category = p.category.orEmpty()
                )
            }
            val prev = saved[uid]
            if (prev == null) {
                BundlePatchDiff(
                    uid = uid,
                    name = currentName,
                    previousVersion = null,
                    currentVersion = currentVersion,
                    hasBaseline = false,
                    totalPatches = currentItems.size,
                    added = emptyList(),
                    removed = emptyList()
                )
            } else {
                val prevNames = prev.patches.mapTo(mutableSetOf()) { it.name }
                val currNames = currentItems.mapTo(mutableSetOf()) { it.name }
                BundlePatchDiff(
                    uid = uid,
                    name = currentName,
                    previousVersion = prev.version,
                    currentVersion = currentVersion,
                    hasBaseline = true,
                    totalPatches = currentItems.size,
                    added = currentItems.filter { it.name !in prevNames },
                    removed = prev.patches.filter { it.name !in currNames }
                )
            }
        }.sortedBy { it.name.lowercase() }
    }

    suspend fun saveBaseline(
        bundles: Map<Int, PatchBundleInfo.Global>,
        sourcesByUid: Map<Int, PatchBundleSource>
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val snapshots = bundles.mapValues { (uid, info) ->
            val src = sourcesByUid[uid]
            BundleSnapshot(
                uid = uid,
                name = src?.displayTitle ?: info.name,
                version = src?.version ?: "unknown",
                savedAtMs = now,
                patches = info.patches.map { p ->
                    PatchSnapshotItem(
                        name = p.name,
                        displayName = p.displayName,
                        description = p.description.orEmpty(),
                        category = p.category.orEmpty()
                    )
                }
            )
        }
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(PatchSnapshotsFile(snapshots)))
    }

    private fun readAll(): Map<Int, BundleSnapshot> {
        if (!file.exists()) return emptyMap()
        return runCatching {
            json.decodeFromString<PatchSnapshotsFile>(file.readText()).snapshots
        }.getOrDefault(emptyMap())
    }
}
