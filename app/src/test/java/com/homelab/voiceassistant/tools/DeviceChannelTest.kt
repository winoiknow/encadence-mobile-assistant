package com.homelab.voiceassistant.tools

import com.homelab.voiceassistant.tools.DeviceChannel.State
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The channel against a scripted server, over real sockets. */
class DeviceChannelTest {
    private val web = MockWebServer()
    private val states = LinkedBlockingQueue<State>()
    private val clock = AtomicLong(1_000_000)
    private val runs = AtomicInteger()
    private var tool: (String, JsonObject) -> JsonObject = { _, _ -> buildJsonObject { put("ok", true) } }
    private val channel by lazy {
        DeviceChannel(
            web.url("/").toString().trimEnd('/'), "secret", "test", "Test Phone", listOf("show_map"),
            runTool = { t, a -> runs.incrementAndGet(); tool(t, a) },
            onState = { s, _ -> states.add(s) },
            log = {}, clock = clock::get, firstRetryMs = 20, replyTimeoutMs = 300,
        )
    }

    /** One accepted connection, as the server sees it. */
    private inner class Peer(val answers: Boolean = true) : WebSocketListener() {
        val messages = LinkedBlockingQueue<JsonObject>()
        lateinit var ws: WebSocket
        private val open = CountDownLatch(1)

        init { web.enqueue(MockResponse().withWebSocketUpgrade(this)) }

        override fun onOpen(webSocket: WebSocket, response: Response) { ws = webSocket; open.countDown() }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
        override fun onMessage(webSocket: WebSocket, text: String) {
            val m = Json.parseToJsonElement(text).jsonObject
            when (m.str("type")) {
                "hello" -> webSocket.send("""{"type":"ready","clock_ms":5000,"tools":["show_map"],"security":{"client_verified":false}}""")
                "conversation.start" -> if (answers) webSocket.send("""{"type":"conversation.ready","code":"${m.str("code")}"}""")
            }
            messages.add(m)
        }

        fun next(type: String): JsonObject {
            while (true) {
                val m = messages.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("no $type")
                if (m.str("type") == type) return m
            }
        }

        fun call(id: String, clockMs: Long = 5000) {
            open.await(5, TimeUnit.SECONDS)
            ws.send("""{"type":"tool.call","id":"$id","tool":"show_map","args":{"query":"park"},"clock_ms":$clockMs,"start_within_ms":10000}""")
        }
    }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content
    private fun awaitState(s: State) {
        while (true) if ((states.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("never $s")) == s) return
    }

    @After fun tearDown() { channel.stop(); runCatching { web.shutdown() } }

    @Test fun `signs in, says hello and runs a call`() {
        val peer = Peer()
        channel.start()
        assertEquals("Bearer secret", web.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("Authorization"))
        val hello = peer.next("hello")
        assertTrue("show_map" in hello["tools"].toString())
        assertEquals("Test Phone", hello.str("model"))
        awaitState(State.CONNECTED)
        tool = { t, a -> buildJsonObject { put("ok", true); put("saw", "$t ${a.str("query")}") } }
        peer.call("1")
        val r = peer.next("tool.result")
        assertEquals("1", r.str("id"))
        assertEquals("show_map park", r["result"]!!.jsonObject.str("saw"))
    }

    @Test fun `a repeated call runs once and gets the same answer`() {
        val peer = Peer()
        channel.start(); awaitState(State.CONNECTED)
        repeat(2) { peer.call("1"); peer.next("tool.result") }
        assertEquals(1, runs.get())
    }

    @Test fun `a call held up on the way is refused`() {
        val peer = Peer()
        channel.start(); awaitState(State.CONNECTED)
        clock.addAndGet(30_000)
        peer.call("late", clockMs = 5000)
        assertTrue("too late" in peer.next("tool.result")["result"].toString())
        peer.call("prompt", clockMs = 35_000)
        assertTrue("true" in peer.next("tool.result")["result"].toString())
        assertEquals(1, runs.get())
    }

    @Test fun `a crashing tool still answers`() {
        val peer = Peer()
        tool = { _, _ -> error("boom") }
        channel.start(); awaitState(State.CONNECTED)
        peer.call("1")
        assertTrue("boom" in peer.next("tool.result")["result"].toString())
    }

    @Test fun `reconnects, reopens the conversation and delivers the result`() {
        val first = Peer(); val second = Peer()
        val release = CountDownLatch(1)
        tool = { _, _ -> release.await(5, TimeUnit.SECONDS); buildJsonObject { put("ok", true) } }
        channel.start(); awaitState(State.CONNECTED)
        val code = channel.startConversation()
        first.next("conversation.start")
        first.call("1")
        while (runs.get() == 0) Thread.sleep(5)
        channel.networkChanged()
        assertEquals(code, second.next("conversation.start").str("code"))
        release.countDown()
        assertEquals("1", second.next("tool.result").str("id"))
        assertEquals(1, runs.get())
    }

    @Test fun `a result finished while offline is sent after reconnecting`() {
        val first = Peer()
        val release = CountDownLatch(1); val finished = CountDownLatch(1)
        tool = { _, _ -> release.await(5, TimeUnit.SECONDS); finished.countDown(); buildJsonObject { put("ok", true) } }
        channel.start(); awaitState(State.CONNECTED)
        first.call("1")
        while (runs.get() == 0) Thread.sleep(5)
        web.enqueue(MockResponse().setResponseCode(502))
        val second = Peer()
        first.ws.close(1012, "restarting")
        release.countDown(); finished.await(5, TimeUnit.SECONDS)
        assertEquals("1", second.next("tool.result").str("id"))
    }

    @Test fun `a dead connection is replaced when a conversation starts`() {
        Peer(answers = false); val second = Peer()
        channel.start(); awaitState(State.CONNECTED)
        val code = channel.startConversation()
        assertEquals(code, second.next("conversation.start").str("code"))
    }

    @Test fun `ending a conversation tells the server and isn't repeated later`() {
        val first = Peer(); val second = Peer()
        channel.start(); awaitState(State.CONNECTED)
        val code = channel.startConversation()
        channel.endConversation()
        assertEquals(code, first.next("conversation.end").str("code"))
        channel.networkChanged()
        second.next("hello")
        assertNull(second.messages.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test fun `names the phone model once`() {
        assertEquals("Google Pixel 8 Pro", phoneModel("Google", "Pixel 8 Pro"))
        assertEquals("Samsung SM-S928U", phoneModel("samsung", "SM-S928U"))
        assertEquals("motorola edge 50", phoneModel("motorola", "motorola edge 50"))
    }

    @Test fun `stops when the phone was removed`() {
        web.enqueue(MockResponse().setResponseCode(401))
        channel.start()
        awaitState(State.REMOVED)
        channel.networkChanged(); channel.startConversation()
        Thread.sleep(200)
        assertEquals(1, web.requestCount)
    }

    private fun stopsOnClose(code: Int, state: State) {
        val peer = Peer()
        channel.start(); awaitState(State.CONNECTED)
        peer.next("hello")
        peer.ws.close(code, "x")
        awaitState(state)
        Thread.sleep(200)
        assertEquals(1, web.requestCount)
    }

    @Test fun `stops when removed while connected`() = stopsOnClose(4401, State.REMOVED)
    @Test fun `stops when replaced`() = stopsOnClose(4000, State.REPLACED)

    @Test fun `codes match the server's format and vary`() {
        val codes = List(200) { DeviceChannel.newCode() }
        assertTrue(codes.all { Regex("[a-z]{3,10}-[a-z]{3,10}-[0-9]{4}").matches(it) })
        assertNotEquals(1, codes.toSet().size)
    }
}
