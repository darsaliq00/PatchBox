/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.backup

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class WebDavConfig(
    val serverUrl: String,
    val username: String,
    val password: String,
    val remotePath: String
) {
    fun resolvedUrl(): String {
        val base = serverUrl.trim().trimEnd('/')
        val path = remotePath.trim().trimStart('/').ifBlank { "backup.patchbox" }
        return "$base/$path"
    }
}

/**
 * Uploads and downloads AES-256-GCM encrypted `.patchbox` backups over WebDAV (Nextcloud,
 * OwnCloud, Synology, Koofr, etc.) using HTTP Basic authentication.
 */
class WebDavSyncClient(
    private val okHttpClient: OkHttpClient,
    private val backupManager: EncryptedBackupManager
) {
    suspend fun testConnection(config: WebDavConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = config.serverUrl.trim()
            require(url.startsWith("http://") || url.startsWith("https://")) {
                "Server URL must start with http:// or https://"
            }
            val auth = Credentials.basic(config.username, config.password)
            val req = Request.Builder()
                .url(url)
                .header("Authorization", auth)
                .method("OPTIONS", null)
                .build()
            okHttpClient.newCall(req).execute().use { res ->
                when (res.code) {
                    in 200..299, 207 -> "Connected (HTTP ${res.code})"
                    401, 403 -> error("Authentication failed (HTTP ${res.code})")
                    else -> error("Server responded HTTP ${res.code}")
                }
            }
        }
    }

    suspend fun uploadEncryptedBackup(config: WebDavConfig, backupPassword: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val targetUrl = config.resolvedUrl()
                require(targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) {
                    "Invalid WebDAV URL"
                }
                val bytes = backupManager.exportToBytes(backupPassword).getOrThrow()
                val auth = Credentials.basic(config.username, config.password)
                val body = bytes.toRequestBody("application/octet-stream".toMediaType())
                val req = Request.Builder()
                    .url(targetUrl)
                    .header("Authorization", auth)
                    .put(body)
                    .build()
                okHttpClient.newCall(req).execute().use { res ->
                    if (res.code !in 200..299) {
                        error("Upload failed (HTTP ${res.code}). Make sure the remote folder exists.")
                    }
                    "Uploaded ${bytes.size / 1024} KB to $targetUrl"
                }
            }
        }

    suspend fun downloadEncryptedBackup(
        config: WebDavConfig,
        backupPassword: String
    ): Result<PatchBoxBackupBundle> = withContext(Dispatchers.IO) {
        runCatching {
            val targetUrl = config.resolvedUrl()
            require(targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) {
                "Invalid WebDAV URL"
            }
            val auth = Credentials.basic(config.username, config.password)
            val req = Request.Builder()
                .url(targetUrl)
                .header("Authorization", auth)
                .get()
                .build()
            val bytes = okHttpClient.newCall(req).execute().use { res ->
                if (res.code == 404) error("Backup not found at $targetUrl")
                if (res.code == 401 || res.code == 403) error("Authentication failed (HTTP ${res.code})")
                if (!res.isSuccessful) error("Download failed (HTTP ${res.code})")
                res.body.bytes()
            }
            backupManager.decryptFromBytes(bytes, backupPassword).getOrThrow()
        }
    }
}
