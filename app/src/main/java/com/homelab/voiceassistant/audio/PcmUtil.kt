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
}
