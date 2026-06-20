package com.homelab.voiceassistant.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                captureRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, captureRate / 5 * 2), // ~200 ms buffer
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                rec.release()
                running = false
                return@launch
            }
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
                Log.i(TAG, "capture stopped")
            }
        }
    }

    fun stop() {
        running = false
        job?.cancel()
        job = null
    }

    private companion object { const val TAG = "AudioCapture" }
}
