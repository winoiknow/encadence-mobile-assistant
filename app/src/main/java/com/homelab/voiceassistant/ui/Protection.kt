package com.homelab.voiceassistant.ui

import android.content.Context
import com.homelab.voiceassistant.config.ServerConfig
import com.homelab.voiceassistant.config.ToolsServerConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.DeviceChannel
import com.homelab.voiceassistant.tools.ToolsLink

/** How well a connection is protected, weakest first. */
enum class Protection(val color: Int, val label: String) {
    NONE(0xFFFF6B6B.toInt(), "Not encrypted"),
    OFFLINE(0xFFAAB6CC.toInt(), "Tools offline"),
    ENCRYPTED(0xFFFFD166.toInt(), "Encrypted"),
    VERIFIED(0xFF3DDC97.toInt(), "Encrypted · Phone verified"),
    ;

    /** What the badge in the full view shows: the weaker of the two connections, and both in words. */
    class Summary(val overall: Protection, val detail: String)

    companion object {
        /** The server confirmed this phone's certificate on the current conversation's connection. */
        @Volatile var voiceVerified = false
            set(value) { field = value; TurnUi.linkChanged() }

        fun summary(context: Context): Summary {
            val voice = voice(ServerConfig(context).host, voiceVerified)
            val tools = when {
                !WebhookConfig(context).enabled -> null
                !ToolsServerConfig(context).useServer -> NONE
                else -> tools(ToolsLink.state, ToolsLink.clientVerified)
            }
            return Summary(weakest(voice, tools), "Conversation: ${describe(voice)}\n\nPhone actions: ${describeTools(tools)}")
        }

        internal fun voice(host: String, verified: Boolean) = when {
            !host.trim().startsWith("wss://", ignoreCase = true) -> NONE
            verified -> VERIFIED
            else -> ENCRYPTED
        }

        internal fun tools(state: DeviceChannel.State, verified: Boolean) = when {
            state != DeviceChannel.State.CONNECTED -> OFFLINE
            verified -> VERIFIED
            else -> ENCRYPTED
        }

        internal fun weakest(voice: Protection, tools: Protection?) = minOf(voice, tools ?: voice)

        private fun describe(p: Protection) = when (p) {
            NONE -> "not encrypted. Others on the network could listen in."
            OFFLINE -> "not connected."
            ENCRYPTED -> "encrypted. The server proved its identity; this phone signs in with a token."
            VERIFIED -> "encrypted. The server and this phone both proved their identity with certificates."
        }

        private fun describeTools(p: Protection?) = when (p) {
            null -> "turned off."
            NONE -> "webhook, not encrypted by the app. Only your VPN protects it, if you use one."
            OFFLINE -> "not connected to the tools server right now."
            else -> describe(p)
        }
    }
}
