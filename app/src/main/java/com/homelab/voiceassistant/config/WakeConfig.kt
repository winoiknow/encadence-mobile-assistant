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

    /**
     * Original display name of the imported custom model (the picked filename or URL leaf), kept
     * for the Settings UI. The file itself is stored under the generic [WakeModelStore.CUSTOM_NAME],
     * so this is the only record of what the user actually loaded. Null if never imported, or if the
     * active model predates this field (imported before it existed).
     */
    var customLabel: String?
        get() = prefs.getString(KEY_CUSTOM_LABEL, null)
        set(v) = prefs.edit().putString(KEY_CUSTOM_LABEL, v).apply()

    var threshold: Float
        get() = prefs.getFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD)
        set(v) = prefs.edit().putFloat(KEY_THRESHOLD, v).apply()

    /**
     * Consecutive 80 ms steps that must score ≥ [threshold] before a wake fires. >1 rejects
     * single-frame spikes (TV/background transients) at a small latency cost (Phase 7 tuning).
     */
    var triggerFrames: Int
        get() = prefs.getInt(KEY_TRIGGER_FRAMES, DEFAULT_TRIGGER_FRAMES)
        set(v) = prefs.edit().putInt(KEY_TRIGGER_FRAMES, v).apply()

    /**
     * After a turn closes, suppress (and reset) wake detection for this long so trailing
     * conversation/background audio can't immediately re-trigger a new wake — the false-wake loop.
     */
    var refractoryMs: Long
        get() = prefs.getLong(KEY_REFRACTORY_MS, DEFAULT_REFRACTORY_MS)
        set(v) = prefs.edit().putLong(KEY_REFRACTORY_MS, v).apply()

    /**
     * Use on-device Silero VAD to drive end-of-turn instead of a blind hot-mic window: after the
     * assistant replies, the turn closes on local trailing silence rather than waiting the full
     * follow-up window, and background noise is gated off the wire so it can't keep the turn alive.
     */
    var vadEnabled: Boolean
        get() = prefs.getBoolean(KEY_VAD_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_VAD_ENABLED, v).apply()

    /** Silero speech-probability threshold (0..1) above which a 32 ms window counts as speech. */
    var vadThreshold: Float
        get() = prefs.getFloat(KEY_VAD_THRESHOLD, DEFAULT_VAD_THRESHOLD)
        set(v) = prefs.edit().putFloat(KEY_VAD_THRESHOLD, v).apply()

    /**
     * Speech "hangover": after the last speech window, keep treating the stream as speech for this
     * long. Kept ≥ the server's own endpoint silence (~700 ms) so the server still endpoints the
     * utterance normally on the trailing audio before the wire gate closes.
     */
    var vadHangoverMs: Long
        get() = prefs.getLong(KEY_VAD_HANGOVER_MS, DEFAULT_VAD_HANGOVER_MS)
        set(v) = prefs.edit().putLong(KEY_VAD_HANGOVER_MS, v).apply()

    /**
     * After a reply, close the wake turn once the user has been locally silent (per VAD) this long.
     * Replaces the fixed [com.homelab.voiceassistant.realtime.ConversationController] follow-up
     * window when VAD is on — a live follow-up keeps pushing it out, so this is trailing silence.
     */
    var followupGraceMs: Long
        get() = prefs.getLong(KEY_FOLLOWUP_GRACE_MS, DEFAULT_FOLLOWUP_GRACE_MS)
        set(v) = prefs.edit().putLong(KEY_FOLLOWUP_GRACE_MS, v).apply()

    companion object {
        const val MODE_BUILTIN = "builtin"
        const val MODE_CUSTOM = "custom"
        const val DEFAULT_BUILTIN = "hey_jarvis_v0.1"
        const val DEFAULT_THRESHOLD = 0.5f
        const val DEFAULT_TRIGGER_FRAMES = 2
        const val DEFAULT_REFRACTORY_MS = 1500L
        const val DEFAULT_VAD_THRESHOLD = 0.35f
        const val DEFAULT_VAD_HANGOVER_MS = 1000L
        const val DEFAULT_FOLLOWUP_GRACE_MS = 4000L
        private const val PREFS = "wake_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_MODE = "mode"
        private const val KEY_BUILTIN = "builtin"
        private const val KEY_CUSTOM = "custom"
        private const val KEY_CUSTOM_LABEL = "custom_label"
        private const val KEY_THRESHOLD = "threshold"
        private const val KEY_TRIGGER_FRAMES = "trigger_frames"
        private const val KEY_REFRACTORY_MS = "refractory_ms"
        private const val KEY_VAD_ENABLED = "vad_enabled"
        private const val KEY_VAD_THRESHOLD = "vad_threshold"
        private const val KEY_VAD_HANGOVER_MS = "vad_hangover_ms"
        private const val KEY_FOLLOWUP_GRACE_MS = "followup_grace_ms"
    }
}
