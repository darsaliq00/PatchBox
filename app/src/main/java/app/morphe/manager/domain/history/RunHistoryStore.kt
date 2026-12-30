/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.history

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class RunHistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val kind: String, // "download", "install", "rollback", "backup"
    val packageName: String = "",
    val title: String,
    val status: String, // "success", "failed"
    val sizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val avgSpeedBytesPerSec: Long = 0L,
    val detail: String = ""
)

@Serializable
private data class RunHistoryFile(
    val entries: List<RunHistoryEntry> = emptyList()
)

/**
 * Local ring-buffered log of downloads, installs, rollbacks, and backups with transfer speeds.
 */
class RunHistoryStore(
    private val app: Application,
    private val json: Json
) {
    private val mutex = Mutex()
    private val file: File
        get() = File(app.filesDir, "patchbox_run_history.json")

    suspend fun list(): List<RunHistoryEntry> = withContext(Dispatchers.IO) {
        mutex.withLock { readAll() }
    }

    suspend fun record(entry: RunHistoryEntry) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = (listOf(entry) + readAll()).take(MAX_ENTRIES)
            writeAll(updated)
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (file.exists()) file.delete()
        }
    }

    private fun readAll(): List<RunHistoryEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<RunHistoryFile>(file.readText()).entries
        }.getOrDefault(emptyList())
    }

    private fun writeAll(entries: List<RunHistoryEntry>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(RunHistoryFile(entries)))
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    companion object {
        private const val MAX_ENTRIES = 100
    }
}
