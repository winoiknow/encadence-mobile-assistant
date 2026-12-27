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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Captures mic audio at 48 kHz mono PCM16 (the Pixel/Android native rate), downsamples
 * to [outRate] via [AudioResampler], and delivers little-endian PCM16 frames through
 * [onPcm]. The caller must hold RECORD_AUDIO before [start].
 *
 * **Pre-roll / gap buffering (Phase 7):** capture starts immediately at turn start, but until
 * [goLive] is called the frames are held in a bounded ring buffer instead of being sent. This
 * covers the socket-connect gap after a wake — words spoken right after "Hey Jarvis, …" are
 * buffered and flushed in order once the session is ready, so opening words aren't clipped.
 */
class AudioCapture(
    private val captureRate: Int = 48_000,
    private val outRate: Int = 24_000,
    private val maxPreRollMs: Int = 6_000,
    private val onPcm: (ByteArray) -> Unit,
    /**
     * Optional 16 kHz mono PCM16 tap off the same (AEC'd) mic stream, delivered live every frame
     * regardless of pre-roll gating — used by the on-device VAD. Null disables the tap.
     */
    private val onPcm16k: ((ShortArray, Int) -> Unit)? = null,
    /**
     * Platform voice DSP toggles. AcousticEchoCanceler is **always** enabled (it cancels the
     * assistant's own playback before it reaches the server VAD — the barge-in fix). NoiseSuppressor
     * and AutomaticGainControl default **off**: both warp the spectral envelope / energy dynamics
     * that the server's speaker-ID embedder keys on, dropping verification scores (AGC and NS were
     * measured tanking cosine scores to ~0.1–0.2 vs ~0.5+ on a raw-mic reference). Flip these to
     * `true` to A/B the old all-effects-on behavior.
     */
    private val enableNoiseSuppressor: Boolean = false,
    private val enableAutomaticGainControl: Boolean = false,
) {
    private val factor = captureRate / outRate
    private val resampler = AudioResampler(factor)
    // Parallel 48->16 kHz decimator for the VAD tap (factor 3); only built when a tap is wired.
    private val resampler16 = if (onPcm16k != null) AudioResampler(captureRate / 16_000) else null
    @Volatile private var running = false
    private var job: Job? = null

    // Pre-roll ring buffer: frames captured before the socket is ready, capped by bytes.
    private val preRoll = ArrayDeque<ByteArray>()
    private var preRollBytes = 0
    private val maxPreRollBytes = outRate * 2 * maxPreRollMs / 1000
    @Volatile private var goLiveRequested = false
    private var live = false

    /** Flush the buffered pre-roll to [onPcm] (in order) and stream live from here on. */
    fun goLive() { goLiveRequested = true }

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
            // Retry init briefly: at turn start the wake-word loop is still releasing the mic, so
            // the first AudioRecord may fail to initialize until the handoff completes.
            var rec: AudioRecord? = null
            var attempts = 0
            while (running && isActive) {
                val candidate = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    captureRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, captureRate / 5 * 2), // ~200 ms buffer
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) { rec = candidate; break }
                candidate.release()
                if (++attempts > MAX_INIT_ATTEMPTS) {
                    Log.e(TAG, "AudioRecord failed to initialize after $attempts attempts")
                    running = false
                    return@launch
                }
                delay(50) // give the wake-word loop a moment to release the mic
            }
            val record = rec ?: run { running = false; return@launch }
            val effects = enableVoiceEffects(record.audioSessionId)
            val frame = ShortArray(captureRate / 25) // ~40 ms frames
            try {
                record.startRecording()
                Log.i(TAG, "capture started: ${captureRate}Hz -> ${outRate}Hz (buffering pre-roll)")
                while (running && isActive) {
                    val n = record.read(frame, 0, frame.size)
                    if (n <= 0) continue
                    // VAD tap: live 16 kHz, before pre-roll gating, so the detector tracks the
                    // current mic state even during the socket-connect buffering window.
                    resampler16?.let { r -> val s = r.process(frame, n); onPcm16k?.invoke(s, s.size) }
                    val bytes = PcmUtil.shortsToLeBytes(resampler.process(frame, n))
                    if (goLiveRequested && !live) {
                        val held = preRollBytes
                        while (preRoll.isNotEmpty()) onPcm(preRoll.removeFirst())
                        preRollBytes = 0
                        live = true
                        Log.i(TAG, "going live — flushed ${held} bytes of pre-roll")
                    }
                    if (live) {
                        onPcm(bytes)
                    } else {
                        preRoll.addLast(bytes)
                        preRollBytes += bytes.size
                        while (preRollBytes > maxPreRollBytes && preRoll.isNotEmpty()) {
                            preRollBytes -= preRoll.removeFirst().size // drop oldest past the cap
                        }
                    }
                }
            } finally {
                runCatching { record.stop() }
                record.release()
                effects.forEach { runCatching { it.release() } }
                Log.i(TAG, "capture stopped")
            }
        }
    }

    /**
     * Attach platform voice DSP to the capture session; returns them for release. AEC is always on;
     * NS/AGC are gated by [enableNoiseSuppressor]/[enableAutomaticGainControl] (off by default —
     * they degrade speaker-ID; see the constructor KDoc).
     */
    private fun enableVoiceEffects(sessionId: Int): List<AudioEffect> {
        val effects = mutableListOf<AudioEffect>()
        if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(sessionId)?.let { it.enabled = true; effects += it }
            Log.i(TAG, "AcousticEchoCanceler enabled")
        } else {
            Log.w(TAG, "AcousticEchoCanceler not available on this device")
        }
        if (enableNoiseSuppressor && NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(sessionId)?.let { it.enabled = true; effects += it }
            Log.i(TAG, "NoiseSuppressor enabled")
        }
        if (enableAutomaticGainControl && AutomaticGainControl.isAvailable()) {
            AutomaticGainControl.create(sessionId)?.let { it.enabled = true; effects += it }
            Log.i(TAG, "AutomaticGainControl enabled")
        }
        Log.i(TAG, "voice effects: AEC=on NS=$enableNoiseSuppressor AGC=$enableAutomaticGainControl")
        return effects
    }

    fun stop() {
        running = false
        job?.cancel()
        job = null
    }

    private companion object {
        const val TAG = "AudioCapture"
        const val MAX_INIT_ATTEMPTS = 12 // ~600 ms of retries while the wake loop releases the mic
    }
}
