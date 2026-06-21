package com.homelab.voiceassistant.wake

import android.os.SystemClock

/**
 * Single source of truth for who owns the microphone. The realtime turn raises the exclusive
 * flag while it runs; the wake-word capture loop polls it and releases the mic, so wake-word
 * and realtime capture never run on the mic simultaneously (DECISIONS.md / source §6).
 *
 * Also carries the post-turn **refractory** deadline: for a short window after a turn closes the
 * wake loop suppresses (and resets) detection so trailing conversation/background audio can't
 * immediately re-trigger a wake — the false-wake loop (Phase 7).
 */
object MicArbiter {
    @Volatile
    var realtimeActive: Boolean = false
        private set

    /** Until this `elapsedRealtime()`, wake detection is suppressed after a just-ended turn. */
    @Volatile
    var refractoryUntilMs: Long = 0L
        private set

    /** Called by the realtime path (ConversationController) when a turn starts. */
    fun beginExclusive() { realtimeActive = true }

    /** Called when the turn ends; the wake loop may reacquire the mic after [refractoryMs] settle. */
    fun endExclusive(refractoryMs: Long = 0L) {
        realtimeActive = false
        refractoryUntilMs = SystemClock.elapsedRealtime() + refractoryMs.coerceAtLeast(0L)
    }

    fun inRefractory(): Boolean = SystemClock.elapsedRealtime() < refractoryUntilMs
}
