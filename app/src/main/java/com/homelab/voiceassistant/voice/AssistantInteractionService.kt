package com.homelab.voiceassistant.voice

import android.service.voice.VoiceInteractionService
import android.util.Log
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.WebhookService
import com.homelab.voiceassistant.wake.WakeWordService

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
        ready = true
        current = this
        Log.i(TAG, "VoiceInteractionService ready (selected as Digital assistant)")
        // Permitted-starter context for the mic FGS (Android 14+). Start wake listening only if
        // the user has it enabled (the toggle lets them stop the CPU/battery cost entirely).
        if (WakeConfig(this).enabled) WakeWordService.start(this)
        if (WebhookConfig(this).enabled) WebhookService.start(this)
    }

    override fun onShutdown() {
        ready = false
        current = null
        super.onShutdown()
    }

    companion object {
        private const val TAG = "AssistantVIS"

        /** Whether Android has started us as the assistant. The setting alone doesn't say that. */
        @Volatile var ready = false
            private set

        /** Needed to ask Android what is on the screen. */
        @Volatile internal var current: VoiceInteractionService? = null
            private set
    }
}
