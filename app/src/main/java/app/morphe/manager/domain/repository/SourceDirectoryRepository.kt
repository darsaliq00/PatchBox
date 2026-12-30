/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.repository

import android.app.Application
import android.util.Log
import app.morphe.manager.util.GITHUB_RAW_HOST
import app.morphe.manager.util.LOG_TAG
import app.morphe.manager.util.PATCHBOX_GITHUB_ORG
import app.morphe.manager.util.PATCHBOX_REPO_NAME
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class DirectorySourceEntry(
    val name: String,
    val url: String,
    val bundleUrl: String = "",
    val patchesListUrl: String? = null,
    val category: String = "Community",
    val description: String = "",
    val apps: List<String> = emptyList(),
    val packages: List<String> = emptyList()
)

@Serializable
private data class DirectoryManifest(
    val version: Int = 1,
    val sources: List<DirectorySourceEntry> = emptyList()
)

@Serializable
private data class DeepScanCacheFile(
    val packagesByRepoUrl: Map<String, List<String>> = emptyMap()
)

/**
 * Loads PatchBox's native patch source directory from `darsaliq00/PatchBox` on GitHub,
 * falling back to built-in verified entries when offline. Also caches deep-scanned package IDs.
 */
class SourceDirectoryRepository(
    private val app: Application,
    private val http: HttpClient,
    private val json: Json
) {
    private val cacheFile: File
        get() = File(app.filesDir, "patchbox_discover_cache.json")

    suspend fun load(): List<DirectorySourceEntry> = withContext(Dispatchers.IO) {
        val remote = runCatching {
            val res = http.get(DIRECTORY_URL)
            if (!res.status.isSuccess()) return@runCatching null
            json.decodeFromString<DirectoryManifest>(res.bodyAsText()).sources
        }.onFailure {
            Log.w(LOG_TAG, "Failed to load remote source directory, using built-in list", it)
        }.getOrNull()

        val base = if (!remote.isNullOrEmpty()) remote else BUILT_IN_SOURCES
        val cached = readDeepScanCache()
        base.map { entry ->
            val extra = cached[entry.url].orEmpty()
            if (extra.isEmpty()) entry else entry.copy(packages = (entry.packages + extra).distinct())
        }
    }

    /**
     * Deep-scans directory entries that expose a `patchesListUrl`, extracting compatible package
     * names and persisting them to disk so future Discover scans are instant.
     */
    suspend fun deepScanPackages(entries: List<DirectorySourceEntry>): Map<String, List<String>> =
        withContext(Dispatchers.IO) {
            val pkgRegex = Regex(""""[a-z][a-z0-9_]*(\.[a-z0-9_]+){2,}"""")
            val result = readDeepScanCache().toMutableMap()
            for (entry in entries) {
                val listUrl = entry.patchesListUrl?.takeIf { it.isNotBlank() } ?: continue
                runCatching {
                    val res = http.get(listUrl)
                    if (!res.status.isSuccess()) return@runCatching
                    val body = res.bodyAsText()
                    val found = pkgRegex.findAll(body)
                        .map { it.value.trim('"') }
                        .filterNot { it.startsWith("app.morphe.") || it.startsWith("app.crimera.") || it.startsWith("java.") || it.startsWith("kotlin.") || it.startsWith("android.") }
                        .distinct()
                        .toList()
                    if (found.isNotEmpty()) {
                        result[entry.url] = (entry.packages + found).distinct()
                    }
                }.onFailure {
                    Log.w(LOG_TAG, "Deep scan failed for ${entry.name}", it)
                }
            }
            runCatching { cacheFile.writeText(json.encodeToString(DeepScanCacheFile(result))) }
            result
        }

    private fun readDeepScanCache(): Map<String, List<String>> {
        if (!cacheFile.exists()) return emptyMap()
        return runCatching {
            json.decodeFromString<DeepScanCacheFile>(cacheFile.readText()).packagesByRepoUrl
        }.getOrDefault(emptyMap())
    }

    companion object {
        const val DIRECTORY_URL =
            "https://$GITHUB_RAW_HOST/$PATCHBOX_GITHUB_ORG/$PATCHBOX_REPO_NAME/refs/heads/main/sources-directory.json"

        val BUILT_IN_SOURCES = listOf(
            DirectorySourceEntry(
                name = "Morphe Patches",
                url = "https://github.com/MorpheApp/morphe-patches",
                bundleUrl = "https://raw.githubusercontent.com/MorpheApp/morphe-patches/main/patches-bundle.json",
                category = "Official",
                description = "Default upstream patch bundle maintained by MorpheApp.",
                apps = listOf("YouTube", "YouTube Music", "Reddit"),
                packages = listOf(
                    "com.google.android.youtube",
                    "com.google.android.apps.youtube.music",
                    "com.reddit.frontpage"
                )
            ),
            DirectorySourceEntry(
                name = "Piko",
                url = "https://github.com/crimera/piko",
                bundleUrl = "https://raw.githubusercontent.com/crimera/piko/main/patches-bundle.json",
                patchesListUrl = "https://raw.githubusercontent.com/crimera/piko/main/patches-list.json",
                category = "Community",
                description = "Patches for X (Twitter) and Instagram.",
                apps = listOf("X", "Instagram"),
                packages = listOf(
                    "com.twitter.android",
                    "com.instagram.android"
                )
            ),
            DirectorySourceEntry(
                name = "Gboard Patches",
                url = "https://github.com/jasonwu1994/Gboard-patches",
                bundleUrl = "https://raw.githubusercontent.com/jasonwu1994/Gboard-patches/main/patches-bundle.json",
                category = "Community",
                description = "Practical upgrades and enhancements for Gboard.",
                apps = listOf("Gboard"),
                packages = listOf("com.google.android.inputmethod.latin")
            )
        )
    }
}
