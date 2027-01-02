package com.homelab.voiceassistant.config

import android.content.Context
import java.security.SecureRandom

/**
 * On-device config for the device-tools webhook server (Phase 4). The bearer [token] secures the
 * webhooks Hermes POSTs to the phone; it's generated once on first access and shown in Settings so
 * the user can paste it into the Hermes skill. See DEVICE_TOOLS.md.
 */
class WebhookConfig(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    var port: Int
        get() = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        set(v) = prefs.edit().putInt(KEY_PORT, v).apply()

    /**
     * Cancel-window (ms) shown before a destructive device action (place_call / send_sms) actually
     * runs, so the user can abort by hand — lets the agent dial immediately without a verbal
     * confirmation. 0 disables the window (dial with no gate).
     */
    var confirmDestructiveMs: Long
        get() = prefs.getLong(KEY_CONFIRM_MS, DEFAULT_CONFIRM_MS)
        set(v) = prefs.edit().putLong(KEY_CONFIRM_MS, v).apply()

    /**
     * Deterministic on-device intent shortcut: when the user clearly says "call X" / "text X
     * saying Y" and X resolves to exactly one contact, the device fires the action itself instead of
     * waiting on the agent to emit the webhook (which has proven unreliable). The cancel-window still
     * applies, and a dedupe guard stops the agent double-firing. On by default.
     */
    var deterministicIntents: Boolean
        get() = prefs.getBoolean(KEY_DETERMINISTIC, true)
        set(v) = prefs.edit().putBoolean(KEY_DETERMINISTIC, v).apply()

    /** Whether the assistant may read the text on the screen when asked. Off until the user turns it on. */
    var readScreen: Boolean
        get() = prefs.getBoolean(KEY_READ_SCREEN, false)
        set(v) = prefs.edit().putBoolean(KEY_READ_SCREEN, v).apply()

    /** The apps the assistant may scroll, tap and type in, by package name. None until the user chooses them. */
    var controlApps: Set<String>
        get() = prefs.getStringSet(KEY_CONTROL_APPS, null).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet(KEY_CONTROL_APPS, v).apply()

    /** Whether pictures of those apps may go to the user's server, where a small model does whole tasks (autopilot). Off until turned on. */
    var sendPictures: Boolean
        get() = prefs.getBoolean(KEY_SEND_PICTURES, false)
        set(v) = prefs.edit().putBoolean(KEY_SEND_PICTURES, v).apply()

    /** Bearer token; generated and persisted on first read. */
    val token: String
        get() = prefs.getString(KEY_TOKEN, null) ?: generateToken().also {
            prefs.edit().putString(KEY_TOKEN, it).apply()
        }

    fun regenerateToken(): String =
        generateToken().also { prefs.edit().putString(KEY_TOKEN, it).apply() }

    private fun generateToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val DEFAULT_PORT = 8767
        const val DEFAULT_CONFIRM_MS = 3000L
        private const val PREFS = "webhook_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_PORT = "port"
        private const val KEY_TOKEN = "token"
        private const val KEY_CONFIRM_MS = "confirm_destructive_ms"
        private const val KEY_DETERMINISTIC = "deterministic_intents"
        private const val KEY_READ_SCREEN = "read_screen"
        private const val KEY_SEND_PICTURES = "send_pictures"
        private const val KEY_CONTROL_APPS = "control_apps"
    }
}
