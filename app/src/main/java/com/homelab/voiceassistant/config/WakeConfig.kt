package com.homelab.voiceassistant.config

import android.content.Context

/**
 * On-device wake-word configuration (alongside [ServerConfig]). The active classifier is
 * per-user data: a bundled built-in by default, or a custom .onnx the user imported (file/URL)
 * which lives in app-private storage. See DEVELOPMENT_PLAN.md Phase 3.
 */
class WakeConfig(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Master on/off for always-listening wake detection (saves CPU/battery when off). */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    /** "builtin" or "custom". */
    var mode: String
        get() = prefs.getString(KEY_MODE, MODE_BUILTIN) ?: MODE_BUILTIN
        set(v) = prefs.edit().putString(KEY_MODE, v).apply()

    /** Built-in classifier asset name (file in assets/wakeword/), default hey_jarvis. */
    var builtinName: String
        get() = prefs.getString(KEY_BUILTIN, DEFAULT_BUILTIN) ?: DEFAULT_BUILTIN
        set(v) = prefs.edit().putString(KEY_BUILTIN, v).apply()

    /** Custom classifier file name within filesDir/wakeword (when mode == custom). */
    var customName: String?
        get() = prefs.getString(KEY_CUSTOM, null)
        set(v) = prefs.edit().putString(KEY_CUSTOM, v).apply()

    var threshold: Float
        get() = prefs.getFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD)
        set(v) = prefs.edit().putFloat(KEY_THRESHOLD, v).apply()

    companion object {
        const val MODE_BUILTIN = "builtin"
        const val MODE_CUSTOM = "custom"
        const val DEFAULT_BUILTIN = "hey_jarvis_v0.1"
        const val DEFAULT_THRESHOLD = 0.5f
        private const val PREFS = "wake_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_MODE = "mode"
        private const val KEY_BUILTIN = "builtin"
        private const val KEY_CUSTOM = "custom"
        private const val KEY_THRESHOLD = "threshold"
    }
}
