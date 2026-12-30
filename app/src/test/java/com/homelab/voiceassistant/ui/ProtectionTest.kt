package com.homelab.voiceassistant.ui

import com.homelab.voiceassistant.tools.DeviceChannel.State
import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectionTest {
    @Test fun `green needs both connections verified`() {
        assertEquals(Protection.ENCRYPTED, Protection.weakest(Protection.ENCRYPTED, Protection.VERIFIED))
        assertEquals(Protection.VERIFIED, Protection.weakest(Protection.VERIFIED, Protection.VERIFIED))
    }

    @Test fun `the weaker connection shows`() {
        assertEquals(Protection.NONE, Protection.weakest(Protection.ENCRYPTED, Protection.NONE))
        assertEquals(Protection.OFFLINE, Protection.weakest(Protection.ENCRYPTED, Protection.OFFLINE))
        assertEquals(Protection.ENCRYPTED, Protection.weakest(Protection.ENCRYPTED, null))
    }

    @Test fun `each connection is judged on what is known`() {
        assertEquals(Protection.ENCRYPTED, Protection.voice("wss://host/v1", false))
        assertEquals(Protection.VERIFIED, Protection.voice("wss://host/v1", true))
        assertEquals(Protection.NONE, Protection.voice("ws://host/v1", true))
        assertEquals(Protection.OFFLINE, Protection.tools(State.CONNECTING, true))
        assertEquals(Protection.ENCRYPTED, Protection.tools(State.CONNECTED, false))
        assertEquals(Protection.VERIFIED, Protection.tools(State.CONNECTED, true))
    }
}
