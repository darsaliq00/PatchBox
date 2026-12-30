/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.backup

import android.app.Application
import android.net.Uri
import android.util.Base64
import app.morphe.manager.data.platform.Filesystem
import app.morphe.manager.domain.manager.SettingsSection
import app.morphe.manager.domain.presets.PatchPresetStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class PatchBoxBackupBundle(
    val formatVersion: Int = 1,
    val createdAt: String = Instant.now().toString(),
    val settingsJson: String,
    val presetsJson: String,
    val keystoreBase64: String? = null
)

@Serializable
private data class EncryptedEnvelope(
    val magic: String = EncryptedBackupManager.MAGIC,
    val version: Int = 1,
    val iterations: Int = EncryptedBackupManager.PBKDF2_ITERATIONS,
    val saltBase64: String,
    val ivBase64: String,
    val cipherBase64: String
)

/**
 * Exports and imports a single password-protected `.patchbox` archive encrypted with
 * AES-256-GCM and a key derived via PBKDF2-HMAC-SHA256 (100,000 iterations).
 * Bundles settings, sources/selections, presets, and the internal app-patching keystore.
 */
class EncryptedBackupManager(
    private val app: Application,
    private val fs: Filesystem,
    private val settingsExporter: SettingsExporter,
    private val presetStore: PatchPresetStore,
    private val json: Json
) {
    suspend fun exportToBytes(password: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            require(password.length >= 6) { "Password must be at least 6 characters" }
            val settingsExport = settingsExporter.managerSettings(SettingsSection.entries.toSet())
            val settingsStr = SettingsExporter.settingsJson.encodeToString(settingsExport)
            val presetsStr = presetStore.exportAllJson()
            val keystoreBytes = fs.keystoreFile.takeIf { it.exists() }?.readBytes()
            val bundle = PatchBoxBackupBundle(
                settingsJson = settingsStr,
                presetsJson = presetsStr,
                keystoreBase64 = keystoreBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
            )
            val plaintext = json.encodeToString(bundle).toByteArray(Charsets.UTF_8)

            val rng = SecureRandom()
            val salt = ByteArray(16).also(rng::nextBytes)
            val iv = ByteArray(12).also(rng::nextBytes)
            val key = deriveKey(password, salt, PBKDF2_ITERATIONS)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ciphertext = cipher.doFinal(plaintext)

            val envelope = EncryptedEnvelope(
                saltBase64 = Base64.encodeToString(salt, Base64.NO_WRAP),
                ivBase64 = Base64.encodeToString(iv, Base64.NO_WRAP),
                cipherBase64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
            )
            json.encodeToString(envelope).toByteArray(Charsets.UTF_8)
        }
    }

    suspend fun exportToUri(uri: Uri, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = exportToBytes(password).getOrThrow()
            app.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(payload)
                out.flush()
            } ?: error("Could not open backup destination")
        }
    }

    suspend fun decryptFromBytes(bytes: ByteArray, password: String): Result<PatchBoxBackupBundle> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(password.isNotEmpty()) { "Password is required" }
                val raw = bytes.toString(Charsets.UTF_8)
                val env = json.decodeFromString<EncryptedEnvelope>(raw)
                require(env.magic == MAGIC) { "Not a valid .patchbox encrypted backup" }
                val salt = Base64.decode(env.saltBase64, Base64.NO_WRAP)
                val iv = Base64.decode(env.ivBase64, Base64.NO_WRAP)
                val ciphertext = Base64.decode(env.cipherBase64, Base64.NO_WRAP)
                val key = deriveKey(password, salt, env.iterations)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                val plaintext = cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
                json.decodeFromString<PatchBoxBackupBundle>(plaintext)
            }
        }

    suspend fun decryptFromUri(uri: Uri, password: String): Result<PatchBoxBackupBundle> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Could not read backup file")
                decryptFromBytes(bytes, password).getOrThrow()
            }
        }

    suspend fun restoreKeystoreAndPresets(bundle: PatchBoxBackupBundle) = withContext(Dispatchers.IO) {
        bundle.keystoreBase64?.let { b64 ->
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            fs.keystoreFile.parentFile?.mkdirs()
            fs.keystoreFile.writeBytes(bytes)
        }
        if (bundle.presetsJson.isNotBlank()) {
            presetStore.importFromText(bundle.presetsJson)
        }
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }

    companion object {
        const val MAGIC = "PATCHBOX_BACKUP"
        const val PBKDF2_ITERATIONS = 100_000
    }
}
