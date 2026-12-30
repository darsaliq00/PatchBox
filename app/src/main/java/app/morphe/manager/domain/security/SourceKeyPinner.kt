/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.security

import android.app.Application
import app.morphe.manager.domain.bundles.PatchBundleSource
import app.morphe.manager.domain.bundles.RemotePatchBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class PinnedKeysFile(
    val pins: Map<String, String> = emptyMap()
)

sealed interface PinAuditStatus {
    data object PinnedNew : PinAuditStatus
    data object Verified : PinAuditStatus
    data class Changed(val pinnedFingerprint: String, val currentFingerprint: String) : PinAuditStatus
    data object Unsigned : PinAuditStatus
}

data class PinAuditEntry(
    val sourceName: String,
    val endpoint: String,
    val currentFingerprint: String?,
    val status: PinAuditStatus
)

/**
 * Trust-On-First-Use (TOFU) signing-key pinner for third-party patch sources.
 * Records the first-seen signing key fingerprint per remote source and flags any unexpected change.
 */
class SourceKeyPinner(
    private val app: Application,
    private val json: Json
) {
    private val file: File
        get() = File(app.filesDir, "patchbox_pinned_keys.json")

    suspend fun auditAndPin(sources: List<PatchBundleSource>): List<PinAuditEntry> =
        withContext(Dispatchers.IO) {
            val pins = readPins().toMutableMap()
            var dirty = false
            val results = mutableListOf<PinAuditEntry>()

            for (source in sources) {
                val remote = source as? RemotePatchBundle ?: continue
                val key = remote.endpoint.lowercase()
                val current = remote.signingKeyFingerprint
                val status = when {
                    current.isNullOrBlank() -> PinAuditStatus.Unsigned
                    key !in pins -> {
                        pins[key] = current
                        dirty = true
                        PinAuditStatus.PinnedNew
                    }
                    pins[key] == current -> PinAuditStatus.Verified
                    else -> PinAuditStatus.Changed(pins.getValue(key), current)
                }
                results += PinAuditEntry(
                    sourceName = remote.displayTitle,
                    endpoint = remote.endpoint,
                    currentFingerprint = current,
                    status = status
                )
            }

            if (dirty) writePins(pins)
            results
        }

    suspend fun acceptNewKey(endpoint: String, fingerprint: String) = withContext(Dispatchers.IO) {
        val pins = readPins().toMutableMap()
        pins[endpoint.lowercase()] = fingerprint
        writePins(pins)
    }

    suspend fun resetAll() = withContext(Dispatchers.IO) {
        if (file.exists()) file.delete()
    }

    private fun readPins(): Map<String, String> {
        if (!file.exists()) return emptyMap()
        return runCatching {
            json.decodeFromString<PinnedKeysFile>(file.readText()).pins
        }.getOrDefault(emptyMap())
    }

    private fun writePins(pins: Map<String, String>) {
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(PinnedKeysFile(pins)))
    }
}
