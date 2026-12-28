package com.homelab.voiceassistant.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageGuardTest {
    private var now = 0L
    private val guard = MessageGuard { now }
    private val santa = "Santa Claus Santa Clause"

    private fun after(vararg said: String) { guard.reset(); said.forEach(guard::heard) }

    @Test fun refusesMadeUpMessages() {
        // The three the agent really sent.
        after("[ERIC]I want to send Santa Claus a text.")
        assertFalse(guard.allows(santa, "Ho ho ho! This is Eric's voice assistant. What's on your wish list this year?"))
        after("[ERIC]Send Santa Claus a text.")
        assertFalse(guard.allows(santa, "Merry Christmas! Please bring me good tidings this holiday season."))
        after("[ERIC]Text Zebediah Quill for me, please.")
        assertFalse(guard.allows("Zebediah Quill", "Hey, it's Eric — can you give me a call when you get a chance?"))
        // Using their name, or the words of the request, doesn't make it the user's message.
        after("[ERIC]Send Santa Claus a text message.")
        assertFalse(guard.allows(santa, "Hi Santa Claus, Eric asked me to send you this message."))
    }

    @Test fun allowsTheUsersOwnWords() {
        after("[ERIC]Text Mom that I'm on my way.")
        assertTrue(guard.allows("Mom", "I'm on my way."))
        after("[ERIC]Tell Dad I'm running ten minutes late.")
        assertTrue(guard.allows("Dad", "Eric is running 10 minutes late."))
        after("[ERIC]Ask Kim if she's picking up the kids")
        assertTrue(guard.allows("Kim", "Can you pick up the kids?"))
        after("[ERIC]Text Kim yes.")
        assertTrue(guard.allows("Kim", "Yes"))
        after("[ERIC]Tell her I'm here")
        assertTrue(guard.allows("Kim", "I\u2019m here"))
    }

    @Test fun usesEverythingSaidInThisConversationOnly() {
        after("[ERIC]Send Mom a text.", "[ERIC]Dinner is at six.")
        assertTrue(guard.allows("Mom", "Dinner is at six."))
        after("[ERIC]Send Mom a text.")
        assertFalse(guard.allows("Mom", "Dinner is at six."))
    }

    @Test fun acceptsItOnceTheUserHasAnswered() {
        after("[ERIC]Text Mom something nice.")
        val poem = "Roses are red, violets are blue"
        assertFalse(guard.allows("Mom", poem))
        assertFalse("trying again isn't an answer", guard.allows("Mom", poem))
        guard.heard("[ERIC]Yes, go ahead.")
        assertTrue(guard.allows("Mom", poem))
        assertFalse("one answer, one message", guard.allows("Dad", poem))
    }

    @Test fun staysOutOfTheWayWhenNobodyIsTalking() {
        guard.reset()
        assertTrue(guard.allows("Mom", "Dinner is at six."))
        guard.heard("What's the weather?")
        now += 121_000
        assertTrue(guard.allows("Mom", "Dinner is at six."))
    }
}
