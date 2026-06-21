package com.homelab.voiceassistant.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import java.nio.FloatBuffer

/**
 * openWakeWord inference on the ONNX runtime, reimplemented for streaming 16 kHz audio.
 *
 * Pipeline (cadence: one 1280-sample / 80 ms step at a time):
 *   raw 16 kHz PCM16  -> melspectrogram.onnx ([1, samples] -> [1, frames, 32], then mel/10 + 2)
 *                     -> embedding_model.onnx (76-frame window, stride 8 -> 96-d embedding)
 *                     -> classifier ([1, 16, 96] -> score in 0..1); fire when score >= threshold.
 *
 * Model I/O shapes are queried at load so a custom classifier with a different frame count still
 * works. The melspectrogram model expects raw int16-range float audio (NOT normalized to ±1).
 */
class OpenWakeWordDetector(
    env: OrtEnvironment,
    melModel: ByteArray,
    embeddingModel: ByteArray,
    classifierModel: ByteArray,
    private val threshold: Float,
    /** Consecutive steps ≥ threshold required to fire (debounce against single-frame spikes). */
    private val triggerFrames: Int = 1,
    private val onWake: () -> Unit,
) : WakeWordDetector {

    // Single-threaded with spinning disabled: the always-on detector runs inference ~12x/sec,
    // and onnxruntime's default thread pool spin-waits between runs, which pegs CPU/battery.
    // One thread + no spinning lets the cores sleep between steps (the models are tiny).
    private val sessionOpts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
        addConfigEntry("session.intra_op.allow_spinning", "0")
        addConfigEntry("session.inter_op.allow_spinning", "0")
    }
    private val melSession: OrtSession = env.createSession(melModel, sessionOpts)
    private val embSession: OrtSession = env.createSession(embeddingModel, sessionOpts)
    private val clsSession: OrtSession = env.createSession(classifierModel, sessionOpts)
    private val ortEnv = env

    private val melInputName = melSession.inputNames.first()
    private val embInputName = embSession.inputNames.first()
    private val clsInputName = clsSession.inputNames.first()

    /** Frames of embeddings the classifier consumes (e.g. 16), read from its input shape. */
    private val classifierFrames: Int = run {
        val shape = (clsSession.inputInfo[clsInputName]!!.info as ai.onnxruntime.TensorInfo).shape
        // shape is like [-1, 16, 96]; the frame dim is the one that isn't the 96-d embedding.
        val dims = shape.map { it.toInt() }
        when {
            dims.size == 3 && dims[2] == EMBED_DIM -> dims[1]
            dims.size == 3 && dims[1] == EMBED_DIM -> dims[2]
            else -> DEFAULT_FRAMES
        }.let { if (it <= 0) DEFAULT_FRAMES else it }
    }

    // Streaming state
    private val carrySamples = ShortArray(STEP) // partial step accumulator
    private var carryLen = 0
    private val context = FloatArray(MEL_CONTEXT) // last 480 samples (float) for mel continuity
    private var contextFilled = false
    private val melBuffer = ArrayDeque<FloatArray>() // each entry is 32 mel bins
    private val embBuffer = ArrayDeque<FloatArray>() // each entry is 96-d embedding

    init {
        Log.i(TAG, "loaded: classifier expects $classifierFrames embedding frames " +
            "(mel='$melInputName', emb='$embInputName', cls='$clsInputName')")
    }

    override fun accept(samples: ShortArray, len: Int) {
        var i = 0
        while (i < len) {
            val take = minOf(STEP - carryLen, len - i)
            System.arraycopy(samples, i, carrySamples, carryLen, take)
            carryLen += take
            i += take
            if (carryLen == STEP) {
                step(carrySamples)
                carryLen = 0
            }
        }
    }

    /** Process exactly one 1280-sample step. */
    private fun step(step: ShortArray) {
        // 1) melspectrogram on [context(480) + step(1280)] = 1760 samples -> ~8 frames.
        val n = MEL_CONTEXT + STEP
        val audio = FloatArray(n)
        if (contextFilled) System.arraycopy(context, 0, audio, 0, MEL_CONTEXT)
        for (k in 0 until STEP) audio[MEL_CONTEXT + k] = step[k].toFloat()
        // save trailing 480 samples as next context
        for (k in 0 until MEL_CONTEXT) context[k] = step[STEP - MEL_CONTEXT + k].toFloat()
        contextFilled = true

        val newMel = runMel(audio) // list of FloatArray(32)
        for (frame in newMel) melBuffer.addLast(frame)
        while (melBuffer.size > MEL_BUFFER_MAX) melBuffer.removeFirst()

        // 2) generate embeddings for any complete new 76-frame windows at stride 8.
        // We emit one embedding per step once warmed (8 new mel frames == one stride).
        while (melBuffer.size >= EMB_WINDOW &&
            (melFramesSinceLastEmb >= EMB_STRIDE || embBuffer.isEmpty())
        ) {
            val emb = runEmbedding(melBuffer)
            embBuffer.addLast(emb)
            melFramesSinceLastEmb = 0
            while (embBuffer.size > FEATURE_BUFFER_MAX) embBuffer.removeFirst()
        }
        melFramesSinceLastEmb += newMel.size

        // 3) classify on the last [classifierFrames] embeddings.
        if (embBuffer.size >= classifierFrames) {
            val score = runClassifier()
            if (score > 0.1f) Log.i(TAG, "score=%.3f".format(score)) // diagnostic (Phase 7 tuning)
            if (score >= threshold) {
                aboveCount++
                if (aboveCount >= triggerFrames) {
                    Log.i(TAG, "WAKE (score=%.3f >= %.2f, %d/%d frames)"
                        .format(score, threshold, aboveCount, triggerFrames))
                    reset()
                    onWake()
                }
            } else {
                aboveCount = 0 // streak broken — debounce resets
            }
        }
    }

    private var melFramesSinceLastEmb = 0
    private var aboveCount = 0

    private fun runMel(audio: FloatArray): List<FloatArray> {
        val tensor = OnnxTensor.createTensor(
            ortEnv, FloatBuffer.wrap(audio), longArrayOf(1, audio.size.toLong()),
        )
        tensor.use {
            melSession.run(mapOf(melInputName to it)).use { res ->
                // Output may be [1, frames, 32] (3D) or [1, 1, frames, 32] (4D); descend to frames.
                val frames = toFrames(res[0].value)
                return frames.map { f ->
                    FloatArray(MEL_BINS) { b -> f[b] / 10f + 2f } // mel transform
                }
            }
        }
    }

    private fun runEmbedding(mel: ArrayDeque<FloatArray>): FloatArray {
        // last 76 frames -> [1, 76, 32, 1]
        val flat = FloatArray(EMB_WINDOW * MEL_BINS)
        val start = mel.size - EMB_WINDOW
        var idx = 0
        var f = 0
        for (frame in mel) {
            if (f++ < start) continue
            System.arraycopy(frame, 0, flat, idx, MEL_BINS)
            idx += MEL_BINS
        }
        val tensor = OnnxTensor.createTensor(
            ortEnv, FloatBuffer.wrap(flat), longArrayOf(1, EMB_WINDOW.toLong(), MEL_BINS.toLong(), 1),
        )
        tensor.use {
            embSession.run(mapOf(embInputName to it)).use { res ->
                return flatten96(res[0].value)
            }
        }
    }

    private fun runClassifier(): Float {
        val flat = FloatArray(classifierFrames * EMBED_DIM)
        val start = embBuffer.size - classifierFrames
        var idx = 0
        var f = 0
        for (emb in embBuffer) {
            if (f++ < start) continue
            System.arraycopy(emb, 0, flat, idx, EMBED_DIM)
            idx += EMBED_DIM
        }
        val tensor = OnnxTensor.createTensor(
            ortEnv, FloatBuffer.wrap(flat),
            longArrayOf(1, classifierFrames.toLong(), EMBED_DIM.toLong()),
        )
        tensor.use {
            clsSession.run(mapOf(clsInputName to it)).use { res ->
                return firstScalar(res[0].value)
            }
        }
    }

    /** Descend nested arrays (size-1 leading dims) to the [frames][32] mel matrix. */
    private fun toFrames(value: Any?): Array<FloatArray> {
        var cur: Any? = value
        while (cur is Array<*>) {
            val first = cur.firstOrNull()
            if (first is FloatArray) {
                @Suppress("UNCHECKED_CAST")
                return cur as Array<FloatArray>
            }
            cur = first
        }
        return emptyArray()
    }

    /** Embedding output may be [1,96] or [1,1,1,96]; flatten to 96 floats. */
    private fun flatten96(value: Any?): FloatArray {
        val out = FloatArray(EMBED_DIM)
        val flat = ArrayList<Float>(EMBED_DIM)
        fun walk(o: Any?) {
            when (o) {
                is FloatArray -> o.forEach { flat.add(it) }
                is Array<*> -> o.forEach { walk(it) }
            }
        }
        walk(value)
        for (k in 0 until EMBED_DIM) out[k] = flat[k]
        return out
    }

    /** Classifier output is [1,1] (or similar); return the first scalar. */
    private fun firstScalar(value: Any?): Float {
        var o: Any? = value
        while (o is Array<*>) o = o[0]
        return when (o) {
            is FloatArray -> o[0]
            is Float -> o
            else -> 0f
        }
    }

    override fun reset() {
        melBuffer.clear()
        embBuffer.clear()
        melFramesSinceLastEmb = 0
        contextFilled = false
        carryLen = 0
        aboveCount = 0
    }

    override fun close() {
        runCatching { melSession.close() }
        runCatching { embSession.close() }
        runCatching { clsSession.close() }
        runCatching { sessionOpts.close() }
    }

    private companion object {
        const val TAG = "OpenWakeWord"
        const val STEP = 1280          // samples per streaming step (80 ms @ 16 kHz)
        const val MEL_CONTEXT = 480    // 160*3 lookback for mel continuity
        const val MEL_BINS = 32
        const val EMB_WINDOW = 76      // mel frames per embedding
        const val EMB_STRIDE = 8       // mel frames between embeddings
        const val EMBED_DIM = 96
        const val DEFAULT_FRAMES = 16  // classifier frames fallback
        const val MEL_BUFFER_MAX = 10 * 100
        const val FEATURE_BUFFER_MAX = 120
    }
}
