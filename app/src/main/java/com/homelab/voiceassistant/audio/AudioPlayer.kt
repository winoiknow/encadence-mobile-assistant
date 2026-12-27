package com.homelab.voiceassistant.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.ConcurrentLinkedDeque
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
    /** Total PCM16 frames handed to playback since start/flush; compared to the playout head. */
    @Volatile private var enqueuedFrames = 0L
    /** Loudness of each short slice of queued audio, keyed by the frame at which that slice ends. */
    private val levels = ConcurrentLinkedDeque<Pair<Long, Float>>()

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
        enqueuedFrames = 0L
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
        if (running) {
            val start = enqueuedFrames
            enqueuedFrames += pcm.size / 2 // PCM16 mono: 2 bytes per frame
            val slice = rate / 40 * 2 // 25 ms
            for (from in pcm.indices step slice) {
                val to = minOf(from + slice, pcm.size)
                levels.add(start + to / 2 to PcmUtil.rms(pcm.copyOfRange(from, to)))
            }
            queue.offer(pcm)
        }
    }

    /** RMS loudness of the audio coming out of the speaker right now (0 when nothing is playing). */
    fun levelNow(): Float {
        val head = runCatching { track?.playbackHeadPosition?.toLong() }.getOrNull() ?: return 0f
        while (true) {
            val first = levels.peekFirst() ?: return 0f
            if (first.first > head) return first.second
            levels.pollFirst()
        }
    }

    /**
     * True once everything written has actually played out (queue empty and the playout head has
     * reached every enqueued frame). Lets callers anchor end-of-turn logic to when the assistant
     * stops being *audible*, not to when the last bytes merely arrived from the server.
     */
    fun isDrained(): Boolean {
        if (!running) return true
        if (queue.isNotEmpty()) return false
        val head = track?.playbackHeadPosition?.toLong() ?: return true
        return head >= enqueuedFrames
    }

    /** Barge-in: discard everything pending so the user can interrupt immediately. */
    fun flush() {
        queue.clear()
        levels.clear()
        track?.let {
            it.pause()
            it.flush() // resets the playback head position to 0
            it.play()
        }
        enqueuedFrames = 0L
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
