package com.homelab.voiceassistant.config

import android.content.Context
import com.homelab.voiceassistant.tools.Pairing

/**
 * How Hermes reaches this phone's tools: the original webhook server on the phone (the default), or a
 * device tools server the phone connects out to. Whether tools are on at all is [WebhookConfig.enabled].
 */
class ToolsServerConfig(private val context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("tools_server", Context.MODE_PRIVATE)

    var useServer: Boolean
        get() = prefs.getBoolean("use_server", false)
        set(v) = prefs.edit().putBoolean("use_server", v).apply()

    val server: String? get() = prefs.getString("server", null)
    val name: String? get() = prefs.getString("name", null)
    val token: String? get() = prefs.getString("token", null)?.let(SecretBox::open)

    fun save(p: Pairing.Paired) {
        PhoneCertificate(context).forget()
        prefs.edit().putString("server", p.server).putString("name", p.name).putString("token", SecretBox.seal(p.token)).apply()
    }

    fun forget() {
        prefs.edit().remove("name").remove("token").apply()
        PhoneCertificate(context).forget()
    }
}
