/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.presets

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

@Serializable
data class PatchPreset(
    val name: String,
    val description: String = "",
    val sourceUrls: List<String> = emptyList(),
    val selectionsJson: String = "",
    val createdAt: String = Instant.now().toString()
)

@Serializable
private data class PatchPresetFile(
    val version: Int = 1,
    val presets: List<PatchPreset> = emptyList()
)

/**
 * Stores reusable PatchBox presets locally and renders shareable QR codes / JSON payloads.
 */
class PatchPresetStore(
    private val app: Application,
    private val json: Json
) {
    private val storeFile: File
        get() = File(app.filesDir, "patchbox_presets.json")

    suspend fun listPresets(): List<PatchPreset> = withContext(Dispatchers.IO) {
        if (!storeFile.exists()) return@withContext emptyList()
        runCatching {
            json.decodeFromString<PatchPresetFile>(storeFile.readText()).presets
        }.getOrDefault(emptyList())
    }

    suspend fun savePreset(preset: PatchPreset): List<PatchPreset> = withContext(Dispatchers.IO) {
        val current = listPresets().filterNot { it.name.equals(preset.name, ignoreCase = true) }
        val updated = listOf(preset) + current
        writeAll(updated)
        updated
    }

    suspend fun deletePreset(name: String): List<PatchPreset> = withContext(Dispatchers.IO) {
        val updated = listPresets().filterNot { it.name.equals(name, ignoreCase = true) }
        writeAll(updated)
        updated
    }

    suspend fun exportAllJson(): String = json.encodeToString(PatchPresetFile(presets = listPresets()))

    fun encodePresetJson(preset: PatchPreset): String = json.encodeToString(preset)

    suspend fun importFromText(raw: String): Result<PatchPreset> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = raw.trim()
            require(trimmed.isNotBlank()) { "Preset text is empty" }
            val preset = if (trimmed.startsWith("{") && trimmed.contains("\"presets\"")) {
                val file = json.decodeFromString<PatchPresetFile>(trimmed)
                file.presets.forEach { savePreset(it) }
                file.presets.firstOrNull() ?: error("No presets found in payload")
            } else {
                val single = json.decodeFromString<PatchPreset>(trimmed)
                savePreset(single)
                single
            }
            preset
        }
    }

    /** Generates a crisp black-on-white QR code [Bitmap] for sharing a preset or URL. */
    fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap? = runCatching {
        val hints = mapOf(
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx) { i ->
            val x = i % sizePx
            val y = i / sizePx
            if (matrix[x, y]) Color.BLACK else Color.WHITE
        }
        Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    }.getOrNull()

    /** Decodes a QR code payload from a picked [Bitmap] image (no camera permission needed). */
    fun decodeQrFromBitmap(bitmap: Bitmap): String? = runCatching {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val source = com.google.zxing.RGBLuminanceSource(w, h, pixels)
        val binary = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source))
        com.google.zxing.MultiFormatReader().decode(binary).text
    }.getOrNull()

    private fun writeAll(presets: List<PatchPreset>) {
        storeFile.parentFile?.mkdirs()
        storeFile.writeText(json.encodeToString(PatchPresetFile(presets = presets)))
    }
}
