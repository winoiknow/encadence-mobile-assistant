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
        Log.i(TAG, "VoiceInteractionService ready (selected as Digital assistant)")
        // Permitted-starter context for the mic FGS (Android 14+). Start wake listening only if
        // the user has it enabled (the toggle lets them stop the CPU/battery cost entirely).
        if (WakeConfig(this).enabled) WakeWordService.start(this)
        if (WebhookConfig(this).enabled) WebhookService.start(this)
    }

    companion object {
        private const val TAG = "AssistantVIS"
    }
}
