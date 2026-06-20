package com.homelab.voiceassistant.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fixed integer-factor downsampler (decimator) with a windowed-sinc anti-alias FIR.
 *
 * Per DECISIONS.md decision 2: capture is 48 kHz and both downstream targets are exact
 * integer ratios — 48->24 kHz uses [factor] 2 (send path), 48->16 kHz uses [factor] 3
 * (wake path, Phase 3). The filter state carries across [process] calls so streaming
 * buffers stitch together without boundary artifacts.
 *
 * Operates on signed 16-bit PCM mono samples.
 */
class AudioResampler(private val factor: Int, numTaps: Int = 32) {
    init { require(factor >= 2) { "factor must be >= 2" } }

    private val taps: FloatArray = designLowpass(numTaps, 0.5f / factor)
    private val history = FloatArray(taps.size) // circular buffer of recent input samples
    private var histPos = 0
    private var phase = 0 // input-sample counter mod factor; emit one output per [factor]

    /** Decimate [len] samples of [input]; returns the produced (shorter) output array. */
    fun process(input: ShortArray, len: Int): ShortArray {
        val out = ShortArray(len / factor + 1)
        var outIdx = 0
        for (i in 0 until len) {
            history[histPos] = input[i].toFloat()
            histPos = (histPos + 1) % history.size
            if (++phase == factor) {
                phase = 0
                var acc = 0f
                var idx = (histPos - 1 + history.size) % history.size
                for (t in taps.indices) {
                    acc += taps[t] * history[idx]
                    idx = (idx - 1 + history.size) % history.size
                }
                out[outIdx++] = acc.toInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return if (outIdx == out.size) out else out.copyOf(outIdx)
    }

    private companion object {
        /** Windowed-sinc low-pass; [cutoff] in cycles/sample (0..0.5), Hamming window, DC-normalized. */
        fun designLowpass(numTaps: Int, cutoff: Float): FloatArray {
            val taps = FloatArray(numTaps)
            val m = numTaps - 1
            var sum = 0f
            for (n in 0 until numTaps) {
                val k = n - m / 2.0
                val sinc = if (k == 0.0) 2.0 * cutoff else sin(2.0 * PI * cutoff * k) / (PI * k)
                val window = 0.54 - 0.46 * cos(2.0 * PI * n / m) // Hamming
                val v = (sinc * window).toFloat()
                taps[n] = v
                sum += v
            }
            for (n in 0 until numTaps) taps[n] /= sum // unity DC gain
            return taps
        }
    }
}
