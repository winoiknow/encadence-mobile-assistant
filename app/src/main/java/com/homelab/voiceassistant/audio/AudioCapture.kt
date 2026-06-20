package com.homelab.voiceassistant.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Captures mic audio at 48 kHz mono PCM16 (the Pixel/Android native rate), downsamples
 * to [outRate] via [AudioResampler], and delivers little-endian PCM16 frames through
 * [onPcm]. The caller must hold RECORD_AUDIO before [start].
 */
class AudioCapture(
    private val captureRate: Int = 48_000,
    private val outRate: Int = 24_000,
    private val onPcm: (ByteArray) -> Unit,
) {
    private val factor = captureRate / outRate
    private val resampler = AudioResampler(factor)
    @Volatile private var running = false
    private var job: Job? = null

    @SuppressLint("MissingPermission") // permission checked by caller (ConversationController)
    fun start(scope: CoroutineScope) {
        if (running) return
        running = true
        job = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                captureRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            // VOICE_COMMUNICATION engages the platform's full-duplex voice path (echo reference
            // = the voice-comm playback), so the assistant's own audio is cancelled before it
            // reaches the server's VAD — the fix for phantom barge-in / turns not auto-closing.
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                captureRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, captureRate / 5 * 2), // ~200 ms buffer
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                rec.release()
                running = false
                return@launch
            }
            val effects = enableVoiceEffects(rec.audioSessionId)
            val frame = ShortArray(captureRate / 25) // ~40 ms frames
            try {
                rec.startRecording()
                Log.i(TAG, "capture started: ${captureRate}Hz -> ${outRate}Hz (factor $factor)")
                while (running && isActive) {
                    val n = rec.read(frame, 0, frame.size)
                    if (n > 0) onPcm(PcmUtil.shortsToLeBytes(resampler.process(frame, n)))
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
                effects.forEach { runCatching { it.release() } }
                Log.i(TAG, "capture stopped")
            }
        }
    }

    /** Attach platform voice DSP (AEC/NS/AGC) to the capture session; returns them for release. */
    private fun enableVoiceEffects(sessionId: Int): List<AudioEffect> {
        val effects = mutableListOf<AudioEffect>()
        if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(sessionId)?.let { it.enabled = true; effects += it }
            Log.i(TAG, "AcousticEchoCanceler enabled")
        } else {
            Log.w(TAG, "AcousticEchoCanceler not available on this device")
        }
        if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(sessionId)?.let { it.enabled = true; effects += it }
        }
        if (AutomaticGainControl.isAvailable()) {
            AutomaticGainControl.create(sessionId)?.let { it.enabled = true; effects += it }
        }
        return effects
    }

    fun stop() {
        running = false
        job?.cancel()
        job = null
    }

    private companion object { const val TAG = "AudioCapture" }
}
