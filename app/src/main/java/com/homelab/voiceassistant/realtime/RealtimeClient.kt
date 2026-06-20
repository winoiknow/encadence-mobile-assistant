package com.homelab.voiceassistant.realtime

import android.util.Base64
import android.util.Log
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
) {
    interface Callbacks {
        fun onConnected()
        /** Server accepted and configured the session (session.created/updated) — safe to capture. */
        fun onSessionReady()
        fun onAudioDelta(pcm24: ByteArray)
        fun onSpeechStarted()
        /** The model began a new response (response.created) — e.g. a tool-driven follow-up. */
        fun onResponseStarted()
        /** The model finished a response (response.done). */
        fun onResponseDone()
        fun onError(message: String)
        fun onClosed()
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS) // keep the socket warm
        .build()
    private var ws: WebSocket? = null
    @Volatile private var loggedFirstSession = false

    fun connect() {
        val url = if (model.isBlank()) host else "$host?model=$model"
        val req = Request.Builder()
            .url(url)
            .apply { if (token.isNotBlank()) addHeader("Authorization", "Bearer $token") }
            .build()
        Log.i(TAG, "connecting to $url")
        ws = client.newWebSocket(req, listener)
    }

    /** Configure the session: PCM16 in/out, server-side VAD turn detection. */
    fun sendSessionUpdate(instructions: String, voice: String) {
        val session = buildJsonObject {
            put("type", "realtime")
            put("instructions", instructions)
            putJsonObject("audio") {
                putJsonObject("input") {
                    put("format", "pcm16")
                    putJsonObject("turn_detection") { put("type", "server_vad") }
                }
                putJsonObject("output") {
                    put("format", "pcm16")
                    if (voice.isNotBlank()) put("voice", voice)
                }
            }
            putJsonArray("tools") { } // populated in Phase 4
            put("tool_choice", "auto")
        }
        val msg = buildJsonObject {
            put("type", "session.update")
            put("session", session)
        }
        ws?.send(json.encodeToString(JsonObject.serializer(), msg))
        Log.i(TAG, "sent session.update")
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
    fun sendUserContext(text: String) {
        if (text.isBlank()) return
        val msg = buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "message")
                put("role", "system")
                putJsonArray("content") {
                    add(buildJsonObject {
                        put("type", "input_text")
                        put("text", text)
                    })
                }
            }
        }
        ws?.send(json.encodeToString(JsonObject.serializer(), msg))
        Log.i(TAG, "sent conversation.item.create (user context, ${text.length} chars)")
    }

    fun close() {
        ws?.close(1000, "client closing")
        ws = null
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "socket open")
            callbacks.onConnected()
        }

        override fun onMessage(webSocket: WebSocket, text: String) = handleEvent(text)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.e(TAG, "socket failure: ${t.message}")
            callbacks.onError(t.message ?: "socket failure")
            callbacks.onClosed()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "socket closed: $code $reason")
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
                callbacks.onSessionReady()
            }
            type.endsWith("audio.delta") -> {
                val b64 = runCatching {
                    json.parseToJsonElement(text).jsonObject["delta"]?.jsonPrimitive?.content
                }.getOrNull()
                if (b64 != null) callbacks.onAudioDelta(Base64.decode(b64, Base64.NO_WRAP))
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
                Log.e(TAG, "<= error: $text")
                callbacks.onError(text)
            }
            else -> Log.d(TAG, "<= $type")
        }
    }

    private companion object { const val TAG = "RealtimeClient" }
}
