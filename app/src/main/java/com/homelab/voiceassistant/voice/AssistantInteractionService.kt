package com.homelab.voiceassistant.voice

import android.service.voice.VoiceInteractionService
import android.util.Log

/**
 * Entry point the system binds when this app is the default Digital assistant.
 * Declared in the manifest with the BIND_VOICE_INTERACTION guard and the
 * `android.voice_interaction` meta-data (res/xml/interaction_service.xml).
 *
 * On the assist trigger the system routes through [AssistantSessionService] ->
 * [AssistantSession]. [onReady] is also the permitted-starter context from which the
 * wake-word microphone foreground service will be launched in Phase 3.
 */
class AssistantInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        Log.i(TAG, "VoiceInteractionService ready (selected as Digital assistant)")
        // Phase 3: start the wake-word mic FGS from here (permitted starter).
    }

    companion object {
        private const val TAG = "AssistantVIS"
    }
}
