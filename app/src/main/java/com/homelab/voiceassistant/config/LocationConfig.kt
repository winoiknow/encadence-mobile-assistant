package com.homelab.voiceassistant.config

import android.content.Context

/**
 * On-device config for the optional "share my location with the assistant" feature (v0.9). When
 * [enabled] (default off) and the location permission is granted, the controller injects the user's
 * current position into the session context at turn start, so the agent can resolve "near me" /
 * nearby-place / recommendation requests. Nothing is sent unless explicitly turned on.
 *
 * [precise] controls fidelity: off (default) rounds the coordinates to ~1 km before injection for
 * privacy; on injects full precision. See DeviceLocation / ConversationController.buildTurnContext.
 */
class LocationConfig(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Master opt-in. Off by default — location is only shared when the user turns this on. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    /** Precise (full) coordinates vs. coarse (~1 km rounded). Default coarse. */
    var precise: Boolean
        get() = prefs.getBoolean(KEY_PRECISE, false)
        set(v) = prefs.edit().putBoolean(KEY_PRECISE, v).apply()

    companion object {
        private const val PREFS = "location_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_PRECISE = "precise"
    }
}
