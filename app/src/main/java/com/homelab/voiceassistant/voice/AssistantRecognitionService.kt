package com.homelab.voiceassistant.voice

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Minimal RecognitionService. Required for the app to be selectable as the assistant,
 * but intentionally a no-op: speech-to-text happens server-side in the s2s pipeline,
 * so this app does not implement on-device recognition. Any caller that binds it and
 * asks for recognition gets an immediate error.
 */
class AssistantRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        listener?.error(SpeechRecognizer.ERROR_CLIENT)
    }

    override fun onCancel(listener: Callback?) {}

    override fun onStopListening(listener: Callback?) {}
}
