package com.homelab.voiceassistant.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The phone's connection to the device tools server: opened from here, so it works behind CGNAT without
 * a VPN, and kept open so the server can send tool calls down it. Follows PROTOCOL.md in the
 * Device-Tools-Server project.
 *
 * Free of Android classes so it can be tested on a PC. All state is guarded by this object's lock; tools
 * run outside it, because they block while the user can still cancel.
 */
class DeviceChannel(
    private val serverUrl: String,
    private val token: String,
    private val appVersion: String,
    /** For example "Google Pixel 8 Pro", so an admin can tell which phone this is. */
    private val model: String,
    private val tools: List<String>,
    private val runTool: (String, JsonObject) -> JsonObject,
    private val onState: (State, clientVerified: Boolean) -> Unit,
    private val log: (String) -> Unit,
    /** Milliseconds, still counting while the phone sleeps. */
    private val clock: () -> Long,
    /** Null if this phone can't have a certificate. */
    private val identity: PhoneIdentity? = null,
    private val firstRetryMs: Long = 1_000,
    private val replyTimeoutMs: Long = 5_000,
) {
    enum class State {
        CONNECTING, CONNECTED, STOPPED,
        /** The server no longer accepts this phone; it has to be paired again. */
        REMOVED,
        /** Another connection took over with this phone's credentials. */
        REPLACED,
        /** This phone's certificate is missing, expired or not the right one. Keeps trying, as an admin can reset it. */
        CERTIFICATE_REFUSED,
    }

    private class Done(val result: JsonObject, val at: Long)

    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS) // keeps the NAT mapping alive
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "tools-timer").apply { isDaemon = true } }
    private val workers = Executors.newCachedThreadPool { Thread(it, "tools-worker").apply { isDaemon = true } }

    private var state = State.STOPPED
    private var socket: WebSocket? = null
    private var retry: ScheduledFuture<*>? = null
    private var failures = 0
    /** Getting a certificate; one at a time. */
    private var requesting = false
    /** The proxy refused the certificate outright, so find out what the server says without it. */
    private var withoutCertificate = false
    private var wantsCertificate = false
    private var justInstalled = false
    /** There's a new certificate, but a conversation was using the connection. */
    private var reconnectAfterwards = false
    /** Server clock and our clock when "ready" arrived, to work out how old a call is. */
    private var serverClock = 0L
    private var ourClock = 0L
    private var conversation: String? = null
    private var conversationConfirmed = false
    /** Calls by id: null while running, then the result. Guards against running one twice. */
    private val calls = LinkedHashMap<String, Done?>()

    @Synchronized fun start() { if (state == State.STOPPED) open() }

    @Synchronized fun stop() {
        drop(1000)
        set(State.STOPPED)
        timer.shutdownNow()
        workers.shutdown()
    }

    /** The phone moved to another network, or came back online. */
    @Synchronized fun networkChanged() {
        if (state == State.CONNECTED || trying()) { failures = 0; open() }
    }

    /** Begin a conversation; returns the code Hermes needs to reach this phone. */
    @Synchronized fun startConversation(): String {
        val code = newCode()
        conversation = code
        announceConversation()
        // Waiting out a retry delay would leave this conversation without tools, so try now.
        if (retry != null) networkChanged()
        return code
    }

    @Synchronized fun endConversation() {
        val code = conversation ?: return
        conversation = null
        if (state == State.CONNECTED) send { put("type", "conversation.end"); put("code", code) }
        if (reconnectAfterwards && state == State.CONNECTED) open()
    }

    private fun announceConversation() {
        val code = conversation ?: return
        conversationConfirmed = false
        if (state != State.CONNECTED) return // sent once connected
        send { put("type", "conversation.start"); put("code", code) }
        // The connection may have died unnoticed while the phone slept. No answer means it did.
        val asked = socket
        later(replyTimeoutMs) {
            if (socket === asked && conversation == code && !conversationConfirmed) {
                log("no answer from the server; reconnecting")
                open()
            }
        }
    }

    // --- connection (all with the lock held) --------------------------------------------------------

    private fun trying() = state == State.CONNECTING || state == State.CERTIFICATE_REFUSED

    private fun request(path: String) = Request.Builder().url("$serverUrl$path").header("Authorization", "Bearer $token")

    private fun open() {
        drop(1001)
        reconnectAfterwards = false
        if (state != State.CERTIFICATE_REFUSED) set(State.CONNECTING) // don't hide that until it's solved
        val tls = if (withoutCertificate) null else certificate()
        val ws = client(tls).newWebSocket(request("/device").build(), Listener(withCertificate = tls != null))
        socket = ws
        later(CONNECT_LIMIT_MS) { if (socket === ws && trying()) retryLater("no answer") }
    }

    /** Let go of the current socket; its later callbacks are ignored. */
    private fun drop(code: Int) {
        retry?.cancel(false); retry = null
        val old = socket ?: return
        socket = null
        if (state == State.CONNECTED) old.close(code, null) else old.cancel()
    }

    private fun certificate(): ClientTls? = runCatching { identity?.tls() }
        .onFailure { log("can't use the certificate: ${it.javaClass.simpleName}") }.getOrNull()

    private fun client(tls: ClientTls?) = if (tls == null) http else http.newBuilder().sslSocketFactory(tls.sockets, tls.trust).build()

    private fun retryLater(why: String, meanwhile: State = State.CONNECTING) {
        drop(1001)
        set(meanwhile)
        val wait = (firstRetryMs shl failures.coerceAtMost(6)).coerceAtMost(MAX_RETRY_MS)
        failures++
        val jittered = wait / 2 + (Math.random() * wait / 2).toLong()
        log("disconnected ($why); retrying in $jittered ms")
        retry = later(jittered) { retry = null; if (socket == null && trying()) open() }
    }

    private fun giveUp(final: State) {
        drop(1000)
        log("stopped: $final")
        set(final)
    }

    private fun set(new: State, verified: Boolean = false) {
        if (new == state && new != State.CONNECTED) return
        state = new
        onState(new, verified)
    }

    private fun later(ms: Long, action: () -> Unit): ScheduledFuture<*>? = runCatching {
        timer.schedule({ synchronized(this) { action() } }, ms, TimeUnit.MILLISECONDS)
    }.getOrNull() // null once stopped

    private fun send(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        socket?.send(buildJsonObject(build).toString())
    }

    private inner class Listener(private val withCertificate: Boolean) : WebSocketListener() {
        private fun ifCurrent(ws: WebSocket, action: () -> Unit) =
            synchronized(this@DeviceChannel) { if (ws === socket) action() }

        override fun onOpen(webSocket: WebSocket, response: Response) = ifCurrent(webSocket) {
            send {
                put("type", "hello"); put("app_version", appVersion); put("model", model)
                putJsonArray("tools") { tools.forEach { add(it) } }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) = ifCurrent(webSocket) {
            runCatching { receive(Json.parseToJsonElement(text).jsonObject) }
                .onFailure { log("ignored a bad message: ${it.javaClass.simpleName}") }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            ifCurrent(webSocket) {
                when (code) {
                    4401 -> giveUp(State.REMOVED)
                    4000 -> giveUp(State.REPLACED)
                    else -> retryLater("closed $code")
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = ifCurrent(webSocket) {
            when {
                response == null -> retryLater(t.javaClass.simpleName)
                response.code == 401 -> giveUp(State.REMOVED)
                response.code == 400 && withCertificate -> {
                    withoutCertificate = true
                    retryLater("certificate not accepted", State.CERTIFICATE_REFUSED)
                }
                response.code == 403 -> refused(runCatching { response.peekBody(MAX_ANSWER).string() }.getOrDefault(""))
                else -> retryLater("HTTP ${response.code}")
            }
        }
    }

    // --- the phone's certificate --------------------------------------------------------------------

    private fun refused(answer: String) {
        withoutCertificate = false
        when {
            "certificate_required" in answer && identity != null -> {
                requestCertificate()
                retryLater("a certificate is needed first")
            }
            "certificate_" in answer -> retryLater("the server expects another certificate", State.CERTIFICATE_REFUSED)
            else -> retryLater("HTTP 403")
        }
    }

    /** Get a first certificate, or the next one while the current one still works. */
    private fun requestCertificate() {
        val identity = identity ?: return
        if (requesting) return
        requesting = true
        val client = client(if (withoutCertificate) null else certificate())
        workers.execute {
            val outcome = runCatching {
                val body = buildJsonObject { put("csr", identity.newRequest()) }.toString().toRequestBody("application/json".toMediaType())
                client.newBuilder().callTimeout(30, TimeUnit.SECONDS).followRedirects(false).build()
                    .newCall(request("/certificate").post(body).build()).execute().use { r ->
                        check(r.code == 200) { "HTTP ${r.code}" }
                        Json.parseToJsonElement(r.body!!.string()).jsonObject.getValue("certificate").jsonPrimitive.content
                    }
            }
            synchronized(this) {
                requesting = false
                if (state == State.STOPPED || state == State.REMOVED) return@execute // perhaps unpaired meanwhile
                outcome.mapCatching(identity::install).onSuccess {
                    log("got a certificate")
                    withoutCertificate = false
                    justInstalled = true
                    failures = 0
                    if (state == State.CONNECTED && conversation != null) reconnectAfterwards = true
                    else if (state == State.CONNECTED || trying()) open()
                }.onFailure {
                    log("no certificate: ${it.message ?: it.javaClass.simpleName}")
                    askLater()
                }
            }
        }
    }

    private fun askLater() {
        later(ASK_AGAIN_MS) { if (state == State.CONNECTED && wantsCertificate) requestCertificate() }
    }

    // --- messages (with the lock held) --------------------------------------------------------------

    private fun receive(m: JsonObject) {
        when (m.text("type")) {
            "ready" -> {
                failures = 0
                serverClock = m.long("clock_ms") ?: 0
                ourClock = clock()
                val security = m["security"] as? JsonObject
                val verified = security.isTrue("client_verified")
                log(if (verified) "connected, verified by certificate" else "connected")
                set(State.CONNECTED, verified)
                announceConversation()
                // Any of these may have been lost with the old connection; the server ignores repeats.
                calls.forEach { (id, done) -> if (done != null && clock() - done.at < RESEND_MS) sendResult(id, done.result) }
                wantsCertificate = security.isTrue("request_certificate")
                if (wantsCertificate) {
                    // Still unverified with a brand-new one: the proxy isn't passing it on. Another won't help.
                    if (justInstalled) askLater() else requestCertificate()
                }
                justInstalled = false
            }
            "conversation.ready" -> if (m.text("code") == conversation) conversationConfirmed = true
            "conversation.refused" -> { conversationConfirmed = true; log("session code refused: ${m.text("error")}") }
            "tool.call" -> toolCall(m)
        }
    }

    private fun toolCall(m: JsonObject) {
        val id = m.text("id") ?: return
        val tool = m.text("tool") ?: return
        if (id in calls) { calls[id]?.let { sendResult(id, it.result) }; return }
        calls[id] = null
        while (calls.size > MAX_REMEMBERED) calls.remove(calls.keys.first())

        val age = (clock() - ourClock) - ((m.long("clock_ms") ?: serverClock) - serverClock)
        val limit = m.long("start_within_ms") ?: DEFAULT_START_WITHIN_MS
        if (age > limit) {
            log("$tool arrived $age ms late; not run")
            finish(id, error("this request reached the phone too late, so it was not done"))
            return
        }
        log("tool call: $tool")
        val args = m["args"] as? JsonObject ?: JsonObject(emptyMap())
        workers.execute {
            val result = runCatching { runTool(tool, args) }
                .getOrElse { error(it.message ?: "tool failed") }
            synchronized(this) { finish(id, result) }
        }
    }

    private fun finish(id: String, result: JsonObject) {
        calls[id] = Done(result, clock())
        sendResult(id, result) // if this doesn't get through, it is sent again on reconnecting
    }

    private fun sendResult(id: String, result: JsonObject) {
        if (state == State.CONNECTED) send { put("type", "tool.result"); put("id", id); put("result", result) }
    }

    private fun error(message: String) = buildJsonObject { put("ok", false); put("error", message) }
    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject?.isTrue(key: String) = (this?.get(key) as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonObject.long(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull

    companion object {
        private const val MAX_RETRY_MS = 60_000L
        private const val CONNECT_LIMIT_MS = 20_000L
        private const val RESEND_MS = 45_000L
        private const val DEFAULT_START_WITHIN_MS = 10_000L
        private const val MAX_REMEMBERED = 100
        private const val MAX_ANSWER = 4096L
        private const val ASK_AGAIN_MS = 3_600_000L

        private val random = SecureRandom()
        private val WORDS = ("amber apple aspen basil birch bison brook cedar cherry cliff clover cobalt comet copper coral " +
            "crane daisy delta eagle ember fable falcon fern finch forest garnet ginger grove harbor hazel heron indigo " +
            "island ivory jasper juniper lagoon lantern lemon lilac lunar maple marble meadow mint nectar ocean olive " +
            "onyx orchid otter pearl pebble pine plum quartz raven river saffron sage sparrow summit thistle willow").split(" ")

        fun newCode(): String {
            fun word() = WORDS[random.nextInt(WORDS.size)]
            return "%s-%s-%04d".format(java.util.Locale.ROOT, word(), word(), random.nextInt(10_000))
        }
    }
}

/** "Google Pixel 8 Pro"; some makers already start the model with their name. */
fun phoneModel(maker: String, model: String): String =
    if (model.startsWith(maker, ignoreCase = true)) model else "${maker.replaceFirstChar { it.uppercase() }} $model"
