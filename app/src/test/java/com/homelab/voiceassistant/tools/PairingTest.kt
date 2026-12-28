package com.homelab.voiceassistant.tools

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    @Test fun `reads the server's QR text`() {
        assertEquals(
            Pairing.Invite("https://tools.example.com:8443", "ABCD-EFGH-JKMN"),
            Pairing.parseInvite("voiceassistant://pair?server=https%3A%2F%2Ftools.example.com%3A8443&code=ABCD-EFGH-JKMN"),
        )
    }

    @Test fun `refuses other or unsafe QR text`() {
        for (bad in listOf(
            "", "hello", "https://example.com", "voiceassistant://pair", "voiceassistant://pair?code=A",
            "voiceassistant://pair?server=http%3A%2F%2Ftools.example.com&code=A",
            "voiceassistant://pair?server=https%3A%2F%2Fgood.com%40evil.com&code=A",
            "voiceassistant://pair?server=%ZZ&code=A", "voiceassistant://other?server=https%3A%2F%2Fa.com&code=A",
        )) assertNull(bad, Pairing.parseInvite(bad))
    }

    @Test fun `tidies typed addresses`() {
        assertEquals("https://tools.example.com", Pairing.serverAddress(" Tools.Example.com/ "))
        for (bad in listOf("", "http://a.com", "https://a.com/x", "https://a.com?x=1", "wss://a.com")) assertNull(bad, Pairing.serverAddress(bad))
    }

    @Test fun `pairs, and explains failures`() {
        MockWebServer().use { web ->
            val url = web.url("/").toString().trimEnd('/')
            web.enqueue(MockResponse().setBody("""{"device_id":"d1","name":"Pixel","token":"t"}"""))
            assertEquals(Pairing.Paired(url, "d1", "Pixel", "t"), Pairing.pair(url, " abcd "))
            assertEquals("""{"code":"abcd"}""", web.takeRequest().body.readUtf8())
            for ((response, words) in listOf(
                MockResponse().setResponseCode(403) to "expired",
                MockResponse().setResponseCode(429) to "Too many",
                MockResponse().setResponseCode(302).setHeader("Location", "https://evil.example") to "302",
                MockResponse().setBody("<html>") to "doesn't look like",
            )) {
                web.enqueue(response)
                val e = assertThrows(Pairing.PairingException::class.java) { Pairing.pair(url, "x") }
                assertTrue(e.message, words in e.message!!)
            }
        }
    }
}
