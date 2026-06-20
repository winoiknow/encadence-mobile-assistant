package com.homelab.voiceassistant.config

import android.content.Context
import com.homelab.voiceassistant.BuildConfig

/**
 * Runtime source of truth for the speech2speech connection: host, model, and auth token.
 *
 * These are **per-user data entered on-device** (see Settings in [com.homelab.voiceassistant.MainActivity]),
 * persisted in app preferences — never baked into the APK. `BuildConfig.S2S_*` (from a
 * developer's `local.properties`) only supplies first-run defaults so a dev build can talk to a
 * server without re-typing; on a clean user install those are blank and the user fills them in.
 *
 * Token-at-rest encryption (EncryptedSharedPreferences or equivalent) is a Phase 5 hardening item.
 */
class ServerConfig(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var host: String
        get() = prefs.getString(KEY_HOST, null) ?: BuildConfig.S2S_HOST
        set(v) = prefs.edit().putString(KEY_HOST, v.trim()).apply()

    var model: String
        get() = prefs.getString(KEY_MODEL, null) ?: BuildConfig.S2S_MODEL
        set(v) = prefs.edit().putString(KEY_MODEL, v.trim()).apply()

    var token: String
        get() = prefs.getString(KEY_TOKEN, null) ?: BuildConfig.S2S_TOKEN
        set(v) = prefs.edit().putString(KEY_TOKEN, v.trim()).apply()

    /** True once a host is set (on-device or via the dev default) — enough to attempt a turn. */
    val isConfigured: Boolean get() = host.isNotBlank()

    private companion object {
        const val PREFS = "server_config"
        const val KEY_HOST = "s2s_host"
        const val KEY_MODEL = "s2s_model"
        const val KEY_TOKEN = "s2s_token"
    }
}
