package com.homelab.voiceassistant.wake

/**
 * Single source of truth for who owns the microphone. The realtime turn raises the exclusive
 * flag while it runs; the wake-word capture loop polls it and releases the mic, so wake-word
 * and realtime capture never run on the mic simultaneously (DECISIONS.md / source §6).
 */
object MicArbiter {
    @Volatile
    var realtimeActive: Boolean = false
        private set

    /** Called by the realtime path (ConversationController) when a turn starts. */
    fun beginExclusive() { realtimeActive = true }

    /** Called when the turn ends; the wake loop may reacquire the mic. */
    fun endExclusive() { realtimeActive = false }
}
