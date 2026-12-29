package com.homelab.voiceassistant.tools

import com.homelab.voiceassistant.tools.DeviceChannel.State
import kotlinx.serialization.json.buildJsonObject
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Getting and using a certificate, over real TLS connections that ask for one. */
class PhoneIdentityTest {
    private val ca = HeldCertificate.Builder().certificateAuthority(0).commonName("ca").build()
    private val web = MockWebServer()
    private val states = LinkedBlockingQueue<Pair<State, Boolean>>()
    /** "path: common name of the certificate presented", in order. */
    private val seen = CopyOnWriteArrayList<String>()
    private val logs = CopyOnWriteArrayList<String>()

    /** What the server does. It's written like the real one: see certificates.py there. */
    @Volatile private var expected: String? = null
    @Volatile private var issued = 0
    @Volatile private var required = false
    @Volatile private var issuing = 200
    @Volatile private var proxyRefuses: String? = null
    @Volatile private var renew = false
    @Volatile private var passedOn = true
    @Volatile private var live: WebSocket? = null

    private val identity = object : PhoneIdentity {
        @Volatile var name: String? = null
        @Volatile var held: ClientTls? = null
        override fun tls() = held
        override fun newRequest() = "request"
        override fun install(chainPem: String) = use(chainPem)
        fun use(n: String) {
            val cert = HeldCertificate.Builder().signedBy(ca).commonName(n).build()
            val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build().trustManager
            held = ClientTls(cert.keyPair.private, listOf(cert.certificate), trust); name = n
        }
    }

    init {
        val own = HeldCertificate.Builder().signedBy(ca).addSubjectAlternativeName("localhost").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(own).addTrustedCertificate(ca.certificate).build()
        web.useHttps(tls.sslSocketFactory(), false)
        web.requestClientAuth()
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val shown = request.handshake!!.peerPrincipal?.name?.substringAfter("CN=")?.substringBefore(",")
                seen += "${request.path}: $shown"
                if (shown != null && shown == proxyRefuses) return MockResponse().setResponseCode(400)
                if (expected != null && shown != expected && shown != "cert-$issued") return refuse("certificate_mismatch")
                if (request.path == "/certificate") {
                    if (issuing != 200) return MockResponse().setResponseCode(issuing)
                    issued++; renew = false
                    return MockResponse().setBody("""{"certificate":"cert-$issued","expires_at":1}""")
                }
                val verified = passedOn && shown != null && (shown == expected || shown == "cert-$issued")
                if (required && !verified) return refuse("certificate_required")
                if (verified) expected = shown
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { live = webSocket }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if ("hello" in text) webSocket.send("""{"type":"ready","clock_ms":1,"security":{"mtls":"optional","client_verified":$verified,"request_certificate":${!verified || renew}}}""")
                    }
                })
            }
            private fun refuse(why: String) = MockResponse().setResponseCode(403).setBody("""{"error":"$why"}""")
        }
    }

    private val channel by lazy {
        // Before it has a certificate the channel uses the phone's own trust, which can't include the test CA.
        DeviceChannel("https://localhost:${web.port}", "secret", "test", "Test", emptyList(),
            runTool = { _, _ -> buildJsonObject { } }, onState = { s, v -> states.add(s to v) }, log = logs::add, clock = { 0 },
            identity = identity, firstRetryMs = 20)
    }

    private fun await(state: State, verified: Boolean = false) {
        while (true) if ((states.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("never $state $verified; saw $seen, log $logs")) == state to verified) return
    }

    @After fun tearDown() { channel.stop(); runCatching { web.shutdown() } }

    @Test fun `presents its certificate`() {
        identity.use("mine"); expected = "mine"
        channel.start(); await(State.CONNECTED, verified = true)
        assertEquals(listOf("/device: mine"), seen)
    }

    @Test fun `renews with the old certificate, then uses the new one`() {
        identity.use("mine"); expected = "mine"; renew = true
        channel.start(); await(State.CONNECTED, true); await(State.CONNECTED, true)
        assertEquals(listOf("/device: mine", "/certificate: mine", "/device: cert-1"), seen)
    }

    @Test fun `gets one when the server requires it`() {
        identity.use("stale"); required = true
        channel.start(); await(State.CONNECTED, true)
        assertEquals("cert-1", identity.name)
        assertEquals(1, issued)
    }

    @Test fun `doesn't cut off a conversation to use a new certificate`() {
        identity.use("mine"); expected = "mine"; renew = true
        channel.startConversation()
        channel.start(); await(State.CONNECTED, true)
        while (identity.name != "cert-1") Thread.sleep(5)
        Thread.sleep(200)
        assertEquals(2, seen.size)
        channel.endConversation()
        await(State.CONNECTED, true)
        assertEquals("/device: cert-1", seen.last())
    }

    @Test fun `asks only once if the proxy doesn't pass certificates on`() {
        identity.use("stale"); passedOn = false
        channel.start(); await(State.CONNECTED); await(State.CONNECTED)
        Thread.sleep(300)
        assertEquals(1, issued)
    }

    @Test fun `stays connected when no certificate can be issued`() {
        identity.use("mine"); expected = "mine"; renew = true; issuing = 503
        channel.start(); await(State.CONNECTED, true)
        while (seen.size < 2) Thread.sleep(5)
        Thread.sleep(200)
        assertEquals(listOf("/device: mine", "/certificate: mine"), seen)
        assertEquals("mine", identity.name)
    }

    @Test fun `says so when refused, and recovers after an admin's reset`() {
        identity.use("wrong"); expected = "mine"
        channel.start(); await(State.CERTIFICATE_REFUSED)
        Thread.sleep(100)
        assertTrue(seen.size > 1)
        expected = null // reset
        await(State.CONNECTED, verified = false); await(State.CONNECTED, verified = true)
        assertEquals("cert-1", identity.name)
    }

    @Test fun `a certificate the proxy refuses is left out next time`() {
        identity.use("bad"); proxyRefuses = "bad"
        channel.start(); await(State.CERTIFICATE_REFUSED)
        // Without its trust settings the next try can't reach the test server, which shows it went without.
        Thread.sleep(300)
        assertEquals(1, seen.count { it.endsWith(": bad") })
    }

    @Test fun `makes a request other software accepts`() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val pem = CertificateRequest.pem(pair.public) { d -> Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(d); sign() } }
        assertTrue(pem.startsWith("-----BEGIN CERTIFICATE REQUEST-----\n") && pem.lines().all { it.length <= 64 })
        System.getProperty("csr.out")?.let { File(it).writeText(pem) }
        val csr = java.util.Base64.getMimeDecoder().decode(pem.lines().filter { !it.startsWith("-") }.joinToString(""))
        assertEquals(csr.size, (csr[1].toInt() and 0xFF).let { if (it < 0x80) it + 2 else (csr[2].toInt() and 0xFF) + 3 })
    }
}
