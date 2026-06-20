package com.homelab.voiceassistant.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PCM16 little-endian conversions for the wire format the s2s server expects. */
object PcmUtil {
    fun shortsToLeBytes(samples: ShortArray, len: Int = samples.size): ByteArray {
        val bb = ByteBuffer.allocate(len * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until len) bb.putShort(samples[i])
        return bb.array()
    }

    /**
     * Normalized RMS loudness (0..1) of a little-endian PCM16 buffer — drives the turn
     * visualization's bar heights. Cheap enough to run on every audio frame.
     */
    fun rms(pcm16le: ByteArray): Float {
        val n = pcm16le.size / 2
        if (n == 0) return 0f
        var sum = 0.0
        var i = 0
        while (i < n * 2) {
            val s = (pcm16le[i].toInt() and 0xFF) or (pcm16le[i + 1].toInt() shl 8)
            sum += (s.toDouble() * s.toDouble())
            i += 2
        }
        return (Math.sqrt(sum / n) / 32768.0).toFloat()
    }
}
