/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.repository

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
import kotlinx.serialization.json.Json

@Serializable
data class DirectorySourceEntry(
    val name: String,
    val url: String,
    val category: String = "Community",
    val description: String = "",
    val apps: List<String> = emptyList()
)

@Serializable
private data class DirectoryManifest(
    val version: Int = 1,
    val sources: List<DirectorySourceEntry> = emptyList()
)

/**
 * Loads PatchBox's native patch source directory from `darsaliq00/PatchBox` on GitHub,
 * falling back to built-in verified entries when offline.
 */
class SourceDirectoryRepository(
    private val http: HttpClient,
    private val json: Json
) {
    suspend fun load(): List<DirectorySourceEntry> = withContext(Dispatchers.IO) {
        val remote = runCatching {
            val res = http.get(DIRECTORY_URL)
            if (!res.status.isSuccess()) return@runCatching null
            json.decodeFromString<DirectoryManifest>(res.bodyAsText()).sources
        }.onFailure {
            Log.w(LOG_TAG, "Failed to load remote source directory, using built-in list", it)
        }.getOrNull()

        if (!remote.isNullOrEmpty()) remote else BUILT_IN_SOURCES
    }

    companion object {
        const val DIRECTORY_URL =
            "https://$GITHUB_RAW_HOST/$PATCHBOX_GITHUB_ORG/$PATCHBOX_REPO_NAME/refs/heads/main/sources-directory.json"

        val BUILT_IN_SOURCES = listOf(
            DirectorySourceEntry(
                name = "Morphe Patches",
                url = "https://github.com/MorpheApp/morphe-patches",
                category = "Official",
                description = "Default upstream patch bundle maintained by MorpheApp.",
                apps = listOf("YouTube", "YouTube Music", "Reddit")
            ),
            DirectorySourceEntry(
                name = "Piko",
                url = "https://github.com/crimera/piko",
                category = "Community",
                description = "Patches for X (Twitter) and Instagram.",
                apps = listOf("X", "Instagram")
            ),
            DirectorySourceEntry(
                name = "Gboard Patches",
                url = "https://github.com/jasonwu1994/Gboard-patches",
                category = "Community",
                description = "Practical upgrades and enhancements for Gboard.",
                apps = listOf("Gboard")
            )
        )
    }
}
