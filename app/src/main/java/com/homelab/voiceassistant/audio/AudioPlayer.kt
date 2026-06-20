package com.homelab.voiceassistant.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Streams the assistant's 24 kHz PCM16 audio to the speaker. Incoming deltas are queued
 * and written by a dedicated thread, so the WebSocket reader is never blocked by the
 * (blocking) AudioTrack write. [flush] drops queued + buffered audio for barge-in.
 */
class AudioPlayer(private val rate: Int = 24_000) {
    private var track: AudioTrack? = null
    private val queue = LinkedBlockingQueue<ByteArray>()
    private var thread: Thread? = null
    @Volatile private var running = false

    fun start() {
        if (running) return
        val minBuf = AudioTrack.getMinBufferSize(
            rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        track = AudioTrack.Builder()
            .setAudioAttributes(
                // VOICE_COMMUNICATION so this playback is the platform AEC's far-end reference,
                // letting the capture-side AcousticEchoCanceler subtract the assistant's own audio.
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, rate)) // ~0.5 s headroom
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track?.play()
        running = true
        thread = Thread({ drain() }, "audio-player").apply { start() }
    }

    private fun drain() {
        while (running) {
            val buf = queue.poll(20, TimeUnit.MILLISECONDS) ?: continue
            track?.write(buf, 0, buf.size)
        }
    }

    fun write(pcm: ByteArray) {
        if (running) queue.offer(pcm)
    }

    /** Barge-in: discard everything pending so the user can interrupt immediately. */
    fun flush() {
        queue.clear()
        track?.let {
            it.pause()
            it.flush()
            it.play()
        }
        Log.i(TAG, "playback flushed (barge-in)")
    }

    fun stop() {
        running = false
        thread?.join(200)
        thread = null
        queue.clear()
        track?.let {
            runCatching { it.stop() }
            it.release()
        }
        track = null
    }

    private companion object { const val TAG = "AudioPlayer" }
}
