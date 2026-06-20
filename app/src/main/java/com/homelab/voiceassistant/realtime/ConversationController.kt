package com.homelab.voiceassistant.realtime

import android.util.Log

/** Why a turn was started — useful for logging and, later, UI/behavior differences. */
enum class TurnReason { ASSIST_GESTURE, WAKE_WORD }

/**
 * Single entry point for starting a conversation turn. Both triggers — the assist
 * gesture (Phase 1, via [com.homelab.voiceassistant.voice.AssistantSession]) and the
 * wake word (Phase 3) — funnel through here.
 *
 * Phase 1 stub: it only logs. Phase 2 wires this to open the RealtimeClient socket,
 * stream the mic, and play back the model's audio.
 */
object ConversationController {
    private const val TAG = "ConversationController"

    fun startTurn(reason: TurnReason) {
        Log.i(TAG, "startTurn(reason=$reason) — Phase 1 stub (no socket yet)")
        // Phase 2: connect RealtimeClient, capture+send audio, play responses.
    }
}
