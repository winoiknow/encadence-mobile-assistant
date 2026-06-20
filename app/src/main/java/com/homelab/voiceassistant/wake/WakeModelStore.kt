package com.homelab.voiceassistant.wake

import android.content.Context
import com.homelab.voiceassistant.config.WakeConfig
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
}
