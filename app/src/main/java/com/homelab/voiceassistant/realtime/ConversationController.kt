package com.homelab.voiceassistant.realtime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.BuildConfig
import com.homelab.voiceassistant.audio.AudioCapture
import com.homelab.voiceassistant.audio.AudioPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Why a turn was started — useful for logging and, later, UI/behavior differences. */
enum class TurnReason { ASSIST_GESTURE, WAKE_WORD }

/**
 * Single entry point for a conversation turn. Both triggers — the assist gesture
 * ([com.homelab.voiceassistant.voice.AssistantSession]) and the wake word (Phase 3) —
 * funnel through here.
 *
 * Phase 2: opens [RealtimeClient], configures the session, streams the mic (48->24 kHz)
 * via [AudioCapture], and plays the model's 24 kHz audio via [AudioPlayer]. With
 * server-side VAD the conversation is continuous until [endTurn].
 */
object ConversationController {
    private const val TAG = "ConversationController"

    private const val INSTRUCTIONS =
        "You are an on-device phone assistant. Keep replies brief and conversational. " +
            "Confirm destructive actions verbally before performing them."
    private const val VOICE = "" // blank = let the server use its default voice

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var client: RealtimeClient? = null
    private var capture: AudioCapture? = null
    private var player: AudioPlayer? = null
    @Volatile private var active = false

    fun startTurn(context: Context, reason: TurnReason) {
        if (active) {
            Log.i(TAG, "startTurn($reason) ignored — turn already active")
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO not granted — cannot start turn (in-app request lands in Phase 6)")
            return
        }
        if (BuildConfig.S2S_HOST.isBlank()) {
            Log.w(TAG, "S2S_HOST not configured (set s2s.host in local.properties)")
            return
        }

        Log.i(TAG, "startTurn(reason=$reason)")
        active = true

        val pl = AudioPlayer().also { it.start() }
        player = pl

        val callbacks = object : RealtimeClient.Callbacks {
            override fun onConnected() {
                client?.sendSessionUpdate(INSTRUCTIONS, VOICE)
                val cap = AudioCapture(onPcm = { bytes ->
                    client?.sendAudioAppend(Base64.encodeToString(bytes, Base64.NO_WRAP))
                })
                capture = cap
                cap.start(scope)
            }

            override fun onAudioDelta(pcm24: ByteArray) = pl.write(pcm24)

            override fun onSpeechStarted() = pl.flush() // barge-in

            override fun onError(message: String) {
                Log.e(TAG, "realtime error: $message")
            }

            override fun onClosed() {
                Log.i(TAG, "realtime closed")
            }
        }

        client = RealtimeClient(
            host = BuildConfig.S2S_HOST,
            model = BuildConfig.S2S_MODEL,
            token = BuildConfig.S2S_TOKEN,
            callbacks = callbacks,
        ).also { it.connect() }
    }

    fun endTurn() {
        if (!active) return
        Log.i(TAG, "endTurn")
        active = false
        capture?.stop(); capture = null
        client?.close(); client = null
        player?.stop(); player = null
    }
}
