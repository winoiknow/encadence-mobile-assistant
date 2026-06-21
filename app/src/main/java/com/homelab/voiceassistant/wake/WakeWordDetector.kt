package com.homelab.voiceassistant.wake

/**
 * A wake-word detector that consumes a stream of 16 kHz mono PCM16 audio and fires when the
 * keyword is heard. Kept as an interface so the engine (openWakeWord here) and the active model
 * can change without touching the mic arbiter / service (DECISIONS.md decision 1).
 */
interface WakeWordDetector {
    /** Feed [len] samples of 16 kHz mono PCM16. May fire [onWake] synchronously on detection. */
    fun accept(samples: ShortArray, len: Int)

    /** Drop all streaming state (buffers, running counts). Used at the post-turn settle window. */
    fun reset()

    /** Release native resources. */
    fun close()
}
