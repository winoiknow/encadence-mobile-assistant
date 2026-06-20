package com.homelab.voiceassistant.wake

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.net.Uri
import com.homelab.voiceassistant.config.WakeConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Resolves wake-word model bytes. Framework models (melspectrogram, embedding) always come from
 * bundled assets. The classifier is either a bundled built-in (assets/wakeword/<name>.onnx) or a
 * user-imported custom model copied into app-private storage (filesDir/wakeword/<name>).
 *
 * Custom import (file pick / URL download) + validation is added in the Settings UI step; this
 * store just reads whatever the [WakeConfig] points at.
 */
class WakeModelStore(context: Context) {
    private val appContext = context.applicationContext
    val customDir: File = File(appContext.filesDir, "wakeword").apply { mkdirs() }

    fun melModel(): ByteArray = asset("wakeword/melspectrogram.onnx")
    fun embeddingModel(): ByteArray = asset("wakeword/embedding_model.onnx")

    /** The active classifier per [config]: built-in asset or imported custom file. */
    fun classifierModel(config: WakeConfig): ByteArray =
        if (config.mode == WakeConfig.MODE_CUSTOM && config.customName != null) {
            File(customDir, config.customName!!).readBytes()
        } else {
            asset("wakeword/${config.builtinName}.onnx")
        }

    private fun asset(path: String): ByteArray =
        appContext.assets.open(path).use { it.readBytes() }

    /** Result of importing a custom classifier. [error] is null on success. */
    data class ImportResult(val ok: Boolean, val error: String?)

    /**
     * Copy a user-picked .onnx (content URI) into app storage as [CUSTOM_NAME], after validation.
     * Rejects non-.onnx (e.g. .tflite) and anything that doesn't load as an openWakeWord classifier.
     */
    fun importFromUri(uri: Uri, displayName: String?): ImportResult {
        if (displayName != null && displayName.lowercase().endsWith(".tflite")) {
            return ImportResult(false, "TFLite models aren't supported — supply a .onnx model.")
        }
        val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return ImportResult(false, "Could not read the selected file.")
        return saveValidated(bytes)
    }

    /** Download a .onnx from [url] into app storage as [CUSTOM_NAME], after validation. */
    fun downloadFromUrl(url: String): ImportResult {
        if (url.substringBefore('?').lowercase().endsWith(".tflite")) {
            return ImportResult(false, "TFLite models aren't supported — supply a .onnx URL.")
        }
        val bytes = try {
            OkHttpClient().newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return ImportResult(false, "Download failed: HTTP ${resp.code}")
                resp.body?.bytes() ?: return ImportResult(false, "Empty download body.")
            }
        } catch (t: Throwable) {
            return ImportResult(false, "Download error: ${t.message}")
        }
        return saveValidated(bytes)
    }

    private fun saveValidated(bytes: ByteArray): ImportResult {
        validateClassifier(bytes)?.let { return ImportResult(false, it) }
        File(customDir, CUSTOM_NAME).writeBytes(bytes)
        return ImportResult(true, null)
    }

    /** Returns an error string if [bytes] isn't a loadable openWakeWord classifier, else null. */
    private fun validateClassifier(bytes: ByteArray): String? = try {
        OrtEnvironment.getEnvironment().createSession(bytes).use { s ->
            val shape = (s.inputInfo.values.first().info as TensorInfo).shape
            if (shape.none { it.toInt() == EMBED_DIM }) {
                "Not an openWakeWord classifier (no 96-dim embedding axis)."
            } else null
        }
    } catch (t: Throwable) {
        "Failed to load as ONNX: ${t.message}"
    }

    companion object {
        const val CUSTOM_NAME = "custom.onnx"
        private const val EMBED_DIM = 96
    }
}
