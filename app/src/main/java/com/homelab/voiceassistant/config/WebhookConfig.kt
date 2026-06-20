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
        private const val PREFS = "webhook_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_PORT = "port"
        private const val KEY_TOKEN = "token"
    }
}
