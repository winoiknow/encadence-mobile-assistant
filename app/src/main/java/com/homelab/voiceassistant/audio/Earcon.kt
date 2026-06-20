package com.homelab.voiceassistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.Log

/**
 * Short audible cues ("earcons"). The acknowledge chime plays when the mic goes hot after a
 * wake/assist trigger, so the user knows the assistant is listening.
 *
 * Routed through the VOICE_COMMUNICATION usage so the capture-side AcousticEchoCanceler
 * (Phase 5) removes the chime from the mic stream — the user hears it, the server's VAD doesn't.
 */
object Earcon {
    private const val TAG = "Earcon"
    private const val ASSET = "acknowledge.wav"

    private var pool: SoundPool? = null
    private var soundId = 0
    private var ready = false
    private var pendingPlay = false

    /** Preload the chime so it's ready by the time a turn starts. Safe to call repeatedly. */
    fun ensureLoaded(context: Context) {
        if (pool != null) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val sp = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attrs).build()
        sp.setOnLoadCompleteListener { _, _, status ->
            ready = status == 0
            if (!ready) Log.w(TAG, "failed to load $ASSET (status=$status)")
            if (ready && pendingPlay) { pendingPlay = false; sp.play(soundId, 1f, 1f, 1, 0, 1f) }
        }
        soundId = context.applicationContext.assets.openFd(ASSET).use { sp.load(it, 1) }
        pool = sp
    }

    /** Play the acknowledge chime once (loads first if needed; plays on load if not yet ready). */
    fun playAcknowledge(context: Context) {
        ensureLoaded(context)
        val sp = pool ?: return
        if (ready) sp.play(soundId, 1f, 1f, 1, 0, 1f) else pendingPlay = true
    }
}
