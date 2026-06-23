package com.homelab.voiceassistant.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.SystemClock
import android.util.Log
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * On-device voice-activity detection with the official Silero VAD v5 ONNX model. Streams 16 kHz
 * mono PCM16 in via [accept], runs the model on fixed 512-sample (32 ms) windows, and exposes a
 * debounced [speechActive] flag plus [lastSpeechAtMs] for end-of-turn logic.
 *
 * The model interface (v5): inputs `input` [1, 512] float (audio normalised to ±1), `state`
 * [2, 1, 128] float (carried across calls), `sr` int64 scalar (16000); outputs `output` [1, 1]
 * speech probability and `stateN` [2, 1, 128] (the next state).
 *
 * Cost is tiny — one ~0.5 ms inference per 32 ms window (~30/s), single-threaded with spinning
 * disabled like the wake models, and it only runs during an active turn (when the heavier wake
 * chain is idle), so it is a net-negative load while a turn is live.
 */
class SileroVad(
    env: OrtEnvironment,
    modelBytes: ByteArray,
    /** Speech-probability threshold; tuned via [com.homelab.voiceassistant.config.WakeConfig]. */
    @Volatile var threshold: Float = 0.5f,
    /** Keep [speechActive] true for this long after the last speech window (trailing-silence tail). */
    @Volatile var hangoverMs: Long = 800L,
) {
    private val sessionOpts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
        addConfigEntry("session.intra_op.allow_spinning", "0")
        addConfigEntry("session.inter_op.allow_spinning", "0")
    }
    private val session: OrtSession = env.createSession(modelBytes, sessionOpts)
    private val ortEnv = env

    // Recurrent state carried across windows; reset between turns.
    private val state = FloatArray(2 * 1 * 128)
    private val srTensor: OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(SAMPLE_RATE)), longArrayOf())

    // Silero v5 (16 kHz) consumes 512 new samples per step but expects the previous step's last
    // [CONTEXT] (64) samples prepended, so the real model input is [1, 576]. Without the context
    // the model returns ~0 for everything. [context] holds that tail across calls.
    private val context = FloatArray(CONTEXT)
    private val modelInput = FloatArray(CONTEXT + WINDOW)

    // 512-sample window accumulator (frames arrive as ~640-sample 16 kHz chunks).
    private val window = FloatArray(WINDOW)
    private var windowLen = 0

    @Volatile var speechActive = false
        private set
    @Volatile var lastSpeechAtMs = 0L
        private set
    @Volatile var lastProb = 0f
        private set

    init {
        // Validate (and pre-warm) the full inference path now: a wrong tensor interface throws here
        // so the caller can fall back to the blind follow-up window rather than silently mis-gating.
        window.fill(0f)
        infer()
        reset()
    }

    /** Feed 16 kHz mono PCM16; runs inference once per full 512-sample window. */
    fun accept(samples: ShortArray, len: Int) {
        var i = 0
        while (i < len) {
            val take = minOf(WINDOW - windowLen, len - i)
            for (k in 0 until take) window[windowLen + k] = samples[i + k] / 32768f
            windowLen += take
            i += take
            if (windowLen == WINDOW) {
                runWindow()
                windowLen = 0
            }
        }
    }

    private fun runWindow() {
        val prob = runCatching { infer() }.getOrElse {
            Log.w(TAG, "VAD inference failed: ${it.message}")
            return
        }
        lastProb = prob
        val now = SystemClock.elapsedRealtime()
        val was = speechActive
        if (prob >= threshold) {
            lastSpeechAtMs = now
            speechActive = true
        } else if (speechActive && now - lastSpeechAtMs >= hangoverMs) {
            speechActive = false
        }
        // Low-rate edge logs (a few per turn) — useful for tuning, cheap enough to keep.
        if (!was && speechActive) Log.i(TAG, "speech START p=%.2f".format(prob))
        else if (was && !speechActive) Log.i(TAG, "speech END")
    }

    private fun infer(): Float {
        // [context(64) | window(512)] -> model input [1, 576]; then carry this step's tail forward.
        System.arraycopy(context, 0, modelInput, 0, CONTEXT)
        System.arraycopy(window, 0, modelInput, CONTEXT, WINDOW)
        System.arraycopy(window, WINDOW - CONTEXT, context, 0, CONTEXT)
        val input = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(modelInput), longArrayOf(1, modelInput.size.toLong()))
        val stateTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(state), longArrayOf(2, 1, 128))
        input.use { inp ->
            stateTensor.use { st ->
                session.run(mapOf("input" to inp, "state" to st, "sr" to srTensor)).use { res ->
                    val prob = (res.get("output").get() as OnnxTensor).floatBuffer.get(0)
                    // Feed the new recurrent state back in for the next window.
                    (res.get("stateN").get() as OnnxTensor).floatBuffer.get(state)
                    return prob
                }
            }
        }
    }

    /** Clear recurrent state and debounce between turns. */
    fun reset() {
        state.fill(0f)
        context.fill(0f)
        windowLen = 0
        speechActive = false
        lastSpeechAtMs = 0L
        lastProb = 0f
    }

    fun close() {
        runCatching { srTensor.close() }
        runCatching { session.close() }
        runCatching { sessionOpts.close() }
    }

    private companion object {
        const val TAG = "SileroVad"
        const val SAMPLE_RATE = 16_000L
        const val WINDOW = 512 // new samples consumed per inference (32 ms @ 16 kHz)
        const val CONTEXT = 64 // previous-step tail prepended to the window (Silero v5: input is 576)
    }
}
