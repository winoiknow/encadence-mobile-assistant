package com.homelab.voiceassistant.realtime

import com.homelab.voiceassistant.tools.ClientTls
import com.homelab.voiceassistant.tools.PhoneIdentity
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The conversation's connection presents the phone's certificate, over real TLS. */
class RealtimeCertificateTest {
    private val ca = HeldCertificate.Builder().certificateAuthority(0).commonName("ca").build()
    private val web = MockWebServer()
    private val events = LinkedBlockingQueue<String>()
    private val seen = CopyOnWriteArrayList<String>()
    @Volatile private var proxyRefuses = false
    @Volatile private var closeWith = 0

    private val identity = object : PhoneIdentity {
        override fun tls(): ClientTls {
            val cert = HeldCertificate.Builder().signedBy(ca).commonName("phone").build()
            val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build().trustManager
            return ClientTls(cert.keyPair.private, listOf(cert.certificate), trust)
        }
        override fun newRequest() = throw AssertionError()
        override fun install(chainPem: String) = throw AssertionError()
    }

    private val callbacks = object : RealtimeClient.Callbacks {
        override fun onConnected() { events += "connected" }
        override fun onVerified() { events += "verified" }
        override fun onRefused(reason: RealtimeClient.Refusal) { events += "refused $reason" }
        override fun onSessionReady() { events += "ready" }
        override fun onAudioDelta(pcm24: ByteArray) {}
        override fun onUserTranscript(text: String) {}
        override fun onAssistantTranscript(text: String, done: Boolean) {}
        override fun onSpeechStarted() {}
        override fun onResponseStarted() {}
        override fun onResponseDone() {}
        override fun onBusy() {}
        override fun onError(message: String) { events += "error" }
        override fun onClosed() { events += "closed" }
    }
    private var client: RealtimeClient? = null

    private fun serve(tls: Boolean) {
        if (tls) {
            val own = HeldCertificate.Builder().signedBy(ca).addSubjectAlternativeName("localhost").build()
            web.useHttps(HandshakeCertificates.Builder().heldCertificate(own).addTrustedCertificate(ca.certificate).build().sslSocketFactory(), false)
            web.requestClientAuth()
        }
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val shown = request.handshake?.peerPrincipal?.name?.substringAfter("CN=")?.substringBefore(",")
                seen += "$shown"
                if (proxyRefuses) return MockResponse().setResponseCode(400)
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (closeWith != 0) { webSocket.close(closeWith, "no"); return }
                        if (shown != null) webSocket.send("""{"type":"s2s.security","client_certificate":true}""")
                        webSocket.send("""{"type":"session.created"}""")
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                })
            }
        }
    }

    private fun connect(scheme: String) {
        client = RealtimeClient("$scheme://localhost:${web.port}/v1/realtime", "skylar", "token", callbacks, identity).also { it.connect() }
    }

    private fun next() = events.poll(5, TimeUnit.SECONDS)

    @After fun tearDown() { client?.close(); runCatching { web.shutdown() } }

    @Test fun `presents the certificate and hears that it was checked`() {
        serve(tls = true); connect("wss")
        assertEquals(listOf("connected", "verified", "ready"), List(3) { next() })
        assertEquals(listOf("phone"), seen)
    }

    @Test fun `an unencrypted connection has no certificate`() {
        serve(tls = false); connect("ws")
        assertEquals(listOf("connected", "ready"), List(2) { next() })
        assertEquals(listOf("null"), seen)
    }

    @Test fun `says why the server refused`() {
        serve(tls = true); closeWith = 4003; connect("wss")
        assertEquals(listOf("connected", "refused CERTIFICATE", "closed"), List(3) { next() })
        assertNull(events.poll(1, TimeUnit.SECONDS)) // and doesn't keep trying
    }

    @Test fun `a certificate the proxy refuses is left out next time`() {
        serve(tls = true); proxyRefuses = true; connect("wss")
        // Without its trust settings the next try can't reach the test server, which shows it went without.
        Thread.sleep(1500)
        assertEquals(listOf("phone"), seen)
    }
}
