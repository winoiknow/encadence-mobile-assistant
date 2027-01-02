package com.homelab.voiceassistant.realtime

import android.util.Base64
import android.util.Log
import com.homelab.voiceassistant.tools.ClientTls
import com.homelab.voiceassistant.tools.PhoneIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * WebSocket client to the speech2speech server, speaking the OpenAI-Realtime GA event
 * protocol. We own both ends, so the client is deliberately tolerant: it logs every
 * event type on the first session to pin the server's exact dialect, and matches audio
 * deltas by suffix rather than an exact name (GA renamed these to `response.output_audio.*`).
 *
 * Phase 2 handles audio in/out only. Function-calling events arrive in Phase 4.
 */
class RealtimeClient(
    private val host: String,   // wss://HOST:PORT/v1/realtime
    private val model: String,
    private val token: String,
    private val callbacks: Callbacks,
    /** This phone's certificate, for servers that ask for one. */
    private val identity: PhoneIdentity? = null,
    private val maxReconnects: Int = MAX_RECONNECTS,
) {
    interface Callbacks {
        fun onConnected()
        /** The server confirmed it checked this phone's certificate. Comes before [onSessionReady]. */
        fun onVerified()
        /** The server won't have this phone, and trying again won't help. [onClosed] follows. */
        fun onRefused(reason: Refusal)
        /** Server accepted and configured the session (session.created/updated) — safe to capture. */
        fun onSessionReady()
        fun onAudioDelta(pcm24: ByteArray)
        /** Final transcript of what the user said (input_audio_transcription.completed). */
        fun onUserTranscript(text: String)
        /** Text of the spoken reply: a streamed piece, or a complete sentence/transcript when [done]. */
        fun onAssistantTranscript(text: String, done: Boolean)
        fun onSpeechStarted()
        /** The model began a new response (response.created) — e.g. a tool-driven follow-up. */
        fun onResponseStarted()
        /** The model finished a response (response.done). */
        fun onResponseDone()
        /** Our response.create was refused because the server is still busy with another response. */
        fun onBusy()
        fun onError(message: String)
        fun onClosed()
    }

    enum class Refusal { KEY, MODEL, CERTIFICATE }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS) // keep the socket warm
        .build()
    private var ws: WebSocket? = null
    @Volatile private var loggedFirstSession = false

    // Reconnect/backoff (Phase 5): a transient socket failure mid-turn is retried with bounded
    // exponential backoff instead of killing the turn. A deliberate close() or a clean server
    // close is terminal. The server makes a fresh session on reconnect, so onSessionReady fires
    // again and the controller re-injects context — in-flight audio across the gap is lost.
    private val reconnect = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "rt-reconnect").apply { isDaemon = true }
    }
    @Volatile private var closedByClient = false
    @Volatile private var attempts = 0
    /** The server's proxy refused the certificate outright, so go on without it. */
    @Volatile private var withoutCertificate = false

    fun connect() {
        closedByClient = false
        // Not on the caller's thread: reading the certificate's key takes a moment.
        reconnect.execute(::open)
    }

    private fun certificate(): ClientTls? =
        if (withoutCertificate || !host.trim().startsWith("wss://", ignoreCase = true)) null
        else runCatching { identity?.tls() }
            .onFailure { Log.w(TAG, "can't use the certificate: ${it.javaClass.simpleName}") }.getOrNull()

    private fun open() {
        val url = if (model.isBlank()) host else "$host?model=$model"
        val req = Request.Builder()
            .url(url)
            .apply { if (token.isNotBlank()) addHeader("Authorization", "Bearer $token") }
            .build()
        Log.i(TAG, "connecting to $url" + if (attempts > 0) " (retry $attempts/$maxReconnects)" else "")
        val tls = certificate()
        val http = if (tls == null) client else client.newBuilder().sslSocketFactory(tls.sockets, tls.trust).build()
        synchronized(this) {
            if (closedByClient) return
            ws = http.newWebSocket(req, Listener(withCertificate = tls != null))
        }
    }

    /** Schedule a backoff reconnect, or give up (terminal onError) past the cap. */
    private fun scheduleReconnect(cause: String) {
        if (closedByClient) { callbacks.onClosed(); return }
        if (attempts >= maxReconnects) {
            Log.e(TAG, "giving up after $attempts reconnect attempts ($cause)")
            callbacks.onError("connection lost: $cause")
            callbacks.onClosed()
            return
        }
        val delayMs = (BASE_BACKOFF_MS shl attempts).coerceAtMost(MAX_BACKOFF_MS)
        attempts++
        Log.w(TAG, "socket lost ($cause) — reconnecting in ${delayMs}ms")
        runCatching {
            reconnect.schedule({ if (!closedByClient) open() }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Advertise our wire audio format so the server resamples correctly. The s2s server defaults an
     * unspecified input rate to its 16 kHz pipeline rate — but we send 24 kHz PCM, so without this
     * the server misreads our audio at 16 kHz (a ~1.5x pitch/speed shift that wrecks STT/VAD and
     * collapses speaker-ID scores). Declaring `audio/pcm @ [sampleRate]` makes the server resample
     * [sampleRate]->16 kHz. Mirrors the Linux agent's non-native path; the server deep-merges this
     * partial update, so the server-owned persona/voice/tools and turn_detection are preserved.
     * Sent once right after connect, before any audio. The server ACKs with `session.updated`.
     */
    fun sendSessionUpdate(sampleRate: Int = 24_000) {
        val session = buildJsonObject {
            put("type", "realtime")
            putJsonObject("audio") {
                putJsonObject("input") {
                    putJsonObject("format") { put("type", "audio/pcm"); put("rate", sampleRate) }
                }
                putJsonObject("output") {
                    putJsonObject("format") { put("type", "audio/pcm"); put("rate", sampleRate) }
                }
            }
        }
        val msg = buildJsonObject {
            put("type", "session.update")
            put("session", session)
        }
        ws?.send(json.encodeToString(JsonObject.serializer(), msg))
        Log.i(TAG, "sent session.update (audio format pcm@${sampleRate}Hz)")
    }

    /** Append a base64 PCM16 (24 kHz) frame. With server_vad no manual commit is needed. */
    fun sendAudioAppend(base64Pcm: String) {
        ws?.send("""{"type":"input_audio_buffer.append","audio":"$base64Pcm"}""")
    }

    /**
     * Inject the user's standing "need-to-know" context as a system message at the start of the
     * turn, via conversation.item.create. We can't use session.update (the server owns and rejects
     * it), but a conversation item layers per-user context on top of the server-side persona.
     * Sent before any audio so the model has it for the first reply. Tolerant: if the server
     * ignores or rejects the role/event, the turn still proceeds.
     */
    fun sendUserContext(text: String) = sendMessage("system", text)

    /** A message the user typed. Unlike speech, it isn't answered until [requestResponse]. */
    fun sendUserText(text: String) = sendMessage("user", text)

    fun requestResponse() { ws?.send("""{"type":"response.create"}""") }

    /** Stop the response being generated; the server confirms with response.done. */
    fun cancelResponse() { ws?.send("""{"type":"response.cancel"}""") }

    private fun sendMessage(role: String, text: String) {
        if (text.isBlank()) return
        val msg = buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "message")
                put("role", role)
                putJsonArray("content") {
                    add(buildJsonObject {
                        put("type", "input_text")
                        put("text", text)
                    })
                }
            }
        }
        ws?.send(json.encodeToString(JsonObject.serializer(), msg))
        Log.i(TAG, "sent conversation.item.create ($role, ${text.length} chars)")
    }

    fun close() = synchronized(this) {
        closedByClient = true
        runCatching { reconnect.shutdownNow() }
        ws?.close(1000, "client closing")
        ws = null
    }

    private inner class Listener(private val withCertificate: Boolean) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "socket open")
            callbacks.onConnected()
        }

        override fun onMessage(webSocket: WebSocket, text: String) = handleEvent(text)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            // Transient drop (network blip, server restart): retry with backoff rather than
            // ending the turn. scheduleReconnect surfaces onError only once retries are exhausted.
            Log.e(TAG, "socket failure: ${t.message}")
            // nginx answers 400 when it doesn't accept a certificate, for example an expired one.
            if (withCertificate && response?.code == 400) withoutCertificate = true
            scheduleReconnect(t.message ?: "socket failure")
        }

        /** The server hangs up. Without an answer OkHttp never calls [onClosed]. */
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            // A clean close (server ended the session, or our own close()) is terminal — only
            // failures reconnect.
            Log.i(TAG, "socket closed: $code $reason")
            when (code) {
                4001 -> callbacks.onRefused(Refusal.KEY)
                4003 -> callbacks.onRefused(Refusal.CERTIFICATE)
                4004 -> callbacks.onRefused(Refusal.MODEL)
            }
            callbacks.onClosed()
        }
    }

    private fun handleEvent(text: String) {
        val type = runCatching {
            json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.content
        }.getOrNull() ?: return

        // Pin the dialect: log the full first session's event types.
        if (!loggedFirstSession) Log.i(TAG, "event: $type")

        when {
            type == "session.created" || type == "session.updated" -> {
                Log.i(TAG, "<= $type")
                loggedFirstSession = true // dialect pinned; stop per-event INFO logging
                attempts = 0              // healthy session — reset the backoff ladder
                callbacks.onSessionReady()
            }
            type == "s2s.security" -> {
                val verified = runCatching {
                    json.parseToJsonElement(text).jsonObject["client_certificate"]?.jsonPrimitive?.content == "true"
                }.getOrDefault(false)
                Log.i(TAG, "<= $type, certificate checked: $verified")
                if (verified) callbacks.onVerified()
            }
            type.endsWith("audio.delta") -> {
                val b64 = runCatching {
                    json.parseToJsonElement(text).jsonObject["delta"]?.jsonPrimitive?.content
                }.getOrNull()
                if (b64 != null) callbacks.onAudioDelta(Base64.decode(b64, Base64.NO_WRAP))
            }
            // GA: response.output_audio_transcript.*; matched by suffix like the audio deltas.
            type.endsWith("audio_transcript.delta") || type.endsWith("audio_transcript.done") -> {
                val done = type.endsWith(".done")
                val piece = runCatching {
                    json.parseToJsonElement(text).jsonObject[if (done) "transcript" else "delta"]?.jsonPrimitive?.content
                }.getOrNull()
                if (piece != null) callbacks.onAssistantTranscript(piece, done)
            }
            type == "conversation.item.input_audio_transcription.completed" -> {
                val transcript = runCatching {
                    json.parseToJsonElement(text).jsonObject["transcript"]?.jsonPrimitive?.content
                }.getOrNull()
                if (!transcript.isNullOrBlank()) callbacks.onUserTranscript(transcript)
            }
            type == "input_audio_buffer.speech_started" -> callbacks.onSpeechStarted()
            type == "response.created" -> {
                Log.d(TAG, "<= response.created")
                callbacks.onResponseStarted()
            }
            type == "response.done" -> {
                Log.d(TAG, "<= response.done")
                callbacks.onResponseDone()
            }
            type == "error" -> {
                val code = runCatching {
                    json.parseToJsonElement(text).jsonObject["error"]?.jsonObject?.get("type")?.jsonPrimitive?.content
                }.getOrNull().orEmpty()
                when {
                    // Races between typing and the server's own responses; neither is fatal.
                    code == "conversation_already_has_active_response" -> { Log.w(TAG, "<= busy"); callbacks.onBusy() }
                    cancelPending(code, text) -> Log.w(TAG, "<= nothing to cancel")
                    else -> { Log.e(TAG, "<= error: $text"); callbacks.onError(text) }
                }
            }
            else -> Log.d(TAG, "<= $type")
        }
    }

    /** The response finished just before our cancel reached the server. */
    private fun cancelPending(code: String, text: String) =
        code.contains("cancel") || text.contains("no active response", ignoreCase = true)

    private companion object {
        const val TAG = "RealtimeClient"
        const val MAX_RECONNECTS = 5
        const val BASE_BACKOFF_MS = 500L
        const val MAX_BACKOFF_MS = 8_000L
    }
}
