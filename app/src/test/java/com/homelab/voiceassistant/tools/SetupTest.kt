package com.homelab.voiceassistant.tools

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupTest {
    private fun answer(url: String = "wss://voice.example.com/v1/realtime", models: String = """["home","tutor"]""",
                       tools: String = """{"server":"https://tools.example.com","code":"PAIR"}""") =
        MockResponse().setResponseCode(201).setBody(
            """{"name":"Pixel","tools":$tools,"realtime":{"url":"$url","key":"secret-key","models":$models}}""")

    @Test fun `setup and pairing codes are told apart`() {
        val text = "server=https%3A%2F%2Fhome.example.com&code=ABCD-EFGH-JKMN"
        val invite = Pairing.Invite("https://home.example.com", "ABCD-EFGH-JKMN")
        assertEquals(invite, Pairing.parseSetup("voiceassistant://setup?$text"))
        assertNull(Pairing.parseInvite("voiceassistant://setup?$text"))
        assertNull(Pairing.parseSetup("voiceassistant://pair?$text"))
        assertNull(Pairing.parseSetup("voiceassistant://setup?server=http%3A%2F%2Fhome.example.com&code=A"))
    }

    @Test fun `gets everything with one code`() {
        MockWebServer().use { web ->
            val url = web.url("/").toString().trimEnd('/')
            web.enqueue(answer())
            val got = Setup.redeem(url, " abcd ")
            assertEquals(Setup.Settings("Pixel", "wss://voice.example.com/v1/realtime", "secret-key", listOf("home", "tutor"),
                Pairing.Invite("https://tools.example.com", "PAIR")), got)
            assertFalse("secret-key" in got.toString())
            val sent = web.takeRequest()
            assertEquals("/api/setup", sent.path)
            assertEquals("console", sent.getHeader("X-Encadence"))
            assertEquals("""{"code":"abcd"}""", sent.body.readUtf8())
            web.enqueue(answer(tools = "null"))
            assertNull(Setup.redeem(url, "x").tools)
        }
    }

    @Test fun `refuses unsafe answers and explains failures`() {
        MockWebServer().use { web ->
            val url = web.url("/").toString().trimEnd('/')
            for ((response, words) in listOf(
                answer(url = "ws://voice.example.com/v1/realtime") to "doesn't look like",
                answer(url = "wss://good.com@evil.com/v1") to "doesn't look like",
                answer(models = "[]") to "doesn't look like",
                answer(tools = """{"server":"http://tools.example.com","code":"P"}""") to "doesn't look like",
                MockResponse().setResponseCode(201).setBody("<html>") to "doesn't look like",
                MockResponse().setResponseCode(403) to "expired",
                MockResponse().setResponseCode(429) to "Too many",
                MockResponse().setResponseCode(502).setBody("""{"error":{"code":"x","message":"Phone actions can't be reached."}}""") to "Phone actions can't",
                MockResponse().setResponseCode(502).setBody("<html>") to "502",
                MockResponse().setResponseCode(302).setHeader("Location", "https://evil.example") to "302",
            )) {
                web.enqueue(response)
                val e = assertThrows(Pairing.PairingException::class.java) { Setup.redeem(url, "x") }
                assertTrue("$words / ${e.message}", words in e.message!!)
            }
            assertEquals(10, web.requestCount)
        }
    }
}
