package com.homelab.voiceassistant.realtime

import android.os.Handler
import android.os.Looper
import com.homelab.voiceassistant.tools.PhoneIdentity
import okhttp3.Request

/**
 * Connects like a conversation does and hangs up as soon as the server is ready. So "connected" means that the
 * address, the token, the model and this phone's certificate all work. Nothing is said or recorded.
 */
class ServerCheck(host: String, model: String, token: String, identity: PhoneIdentity?, private val onResult: (Result) -> Unit) {
    enum class Result { CONNECTED, UNREACHABLE, FULL, KEY, MODEL, CERTIFICATE }

    private val main = Handler(Looper.getMainLooper())
    private val tooLong = Runnable { finish(Result.UNREACHABLE) }
    private val valid = runCatching { Request.Builder().url(host) }.isSuccess
    private var finished = false
    private val client = RealtimeClient(host, model, token, Answers(), identity, maxReconnects = 1)

    /** Call this and [cancel] on the main thread; the result arrives there too. */
    fun start() {
        if (!valid) { main.post { finish(Result.UNREACHABLE) }; return }
        main.postDelayed(tooLong, LIMIT_MS)
        client.connect()
    }

    fun cancel() { finished = true; main.removeCallbacks(tooLong); client.close() }

    private fun finish(result: Result) {
        if (finished) return
        cancel()
        onResult(result)
    }

    private inner class Answers : RealtimeClient.Callbacks {
        @Volatile private var full = false
        override fun onSessionReady() = done(Result.CONNECTED)
        override fun onRefused(reason: RealtimeClient.Refusal) = done(
            when (reason) {
                RealtimeClient.Refusal.KEY -> Result.KEY
                RealtimeClient.Refusal.MODEL -> Result.MODEL
                RealtimeClient.Refusal.CERTIFICATE -> Result.CERTIFICATE
            },
        )
        override fun onError(message: String) { if ("session_limit_reached" in message) full = true }
        override fun onClosed() = done(if (full) Result.FULL else Result.UNREACHABLE)
        private fun done(result: Result) { main.post { finish(result) } }

        override fun onConnected() {}
        override fun onVerified() {}
        override fun onAudioDelta(pcm24: ByteArray) {}
        override fun onUserTranscript(text: String) {}
        override fun onAssistantTranscript(text: String, done: Boolean) {}
        override fun onSpeechStarted() {}
        override fun onResponseStarted() {}
        override fun onResponseDone() {}
        override fun onBusy() {}
    }

    private companion object { const val LIMIT_MS = 12_000L }
}
