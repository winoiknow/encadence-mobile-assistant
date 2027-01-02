package com.homelab.voiceassistant.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenYesTest {
    private var time = 1_000L
    private val yes = SpokenYes { time }
    private val text = "I'll be late for the barbecue, about 5:30."

    private fun read(aloud: String = "To Stephen: “I’ll be late for the barbecue, about 5:30.” Shall I send it?") {
        yes.forget(); yes.ask("chat", text); yes.assistantSaid(aloud); yes.replyPlayed()
    }
    private fun answer(after: Long, words: String) { time += after; yes.speechStarted(); time += 1_500; yes.heard(words) }

    @Test fun `a yes counts once, for the same message`() {
        read(); answer(2_000, "Yes, send it.")
        assertTrue(yes.take("chat")); assertFalse(yes.take("chat"))
        read(); answer(1_000, "Yes.")
        assertFalse(yes.take("another chat")); assertFalse(yes.take("chat"))
    }

    @Test fun `too late, silent or used too late is no`() {
        read(); answer(4_000, "Yes."); assertFalse(yes.take("chat"))
        read(); time += 2_000; assertFalse(yes.take("chat"))
        read(); answer(1_000, "Yes."); time += 31_000; assertFalse(yes.take("chat"))
    }

    @Test fun `it takes a yes, after the message was read aloud`() {
        read(); answer(500, "No, wait."); assertFalse(yes.take("chat"))
        read("Your message to Stephen is ready. Shall I send it?"); answer(500, "Yes."); assertFalse(yes.take("chat"))
        yes.forget(); yes.ask("chat", text); answer(500, "Yes."); assertFalse(yes.take("chat"))
        answer(500, "Yes."); assertFalse(yes.take("chat"))
    }

    @Test fun `a no can't be followed by a yes to something else`() {
        read(); answer(500, "No."); answer(500, "Yes."); assertFalse(yes.take("chat"))
    }

    @Test fun `a yes while it's still talking counts once the message is out`() {
        yes.ask("chat", text); yes.assistantSaid("To Stephen: I'll be late for the barbecue, about 5:30. Shall I send it?")
        answer(0, "Yeah go ahead"); assertTrue(yes.take("chat"))
    }

    @Test fun `a noise doesn't buy more time`() {
        read(); time += 1_000; yes.speechStarted(); time += 5_000; yes.speechStarted(); yes.heard("Yes."); assertFalse(yes.take("chat"))
        yes.forget(); yes.ask("chat", text); yes.assistantSaid(text); yes.speechStarted(); time += 2_000; yes.replyPlayed()
        time += 20_000; yes.speechStarted(); yes.heard("Yes."); assertFalse(yes.take("chat"))
    }

    @Test fun `after a question the message can be read again, without pressing Send first`() {
        read(); answer(500, "What's that?"); assertFalse(yes.take("chat"))
        yes.assistantSaid("To Stephen: I'll be late for the barbecue, about 5:30. Send it?"); yes.replyPlayed()
        answer(1_000, "Yes."); assertTrue(yes.take("chat"))
    }

    @Test fun `pressing Send twice before reading is one question`() {
        yes.ask("chat", text); yes.assistantSaid(text); yes.ask("chat", text); yes.replyPlayed(); answer(500, "Yes."); assertTrue(yes.take("chat"))
    }

    @Test fun `silence is noticed after three seconds, but not while someone answers`() {
        read(); time += 2_500; assertFalse(yes.unanswered()); time += 1_500; assertTrue(yes.unanswered()); assertFalse(yes.unanswered(maybe = true)); assertTrue(yes.pending)
        read(); time += 2_000; yes.speechStarted(); time += 4_000; assertFalse(yes.unanswered()); yes.heard("Yes."); assertFalse(yes.unanswered())
        read(); answer(500, "No."); time += 9_000; assertFalse(yes.unanswered())
        read("It's ready. Send it?"); time += 9_000; assertFalse(yes.unanswered())
    }

    @Test fun `a typed yes has no hurry`() {
        read(); time += 20_000; yes.typed("yes"); assertTrue(yes.take("chat"))
    }

    @Test fun `only a plain yes`() {
        listOf("Yes", "[ERIC]Yes.", "[GUEST 1] Send it", "Yeah, go ahead.", "Yes please, Skylar.", "Send it.", "Okay, send it to him.", "Go for it!", "That’s right", "Sounds good, thank you").forEach { assertEquals(it, true, SpokenYes.isYes(it)) }
        listOf("", "No", "Yes but change the time", "Don't send it", "Yes, no, wait", "Send it to Mom instead", "Thank you", "Please", "What?", "Okay, cancel").forEach { assertEquals(it, false, SpokenYes.isYes(it)) }
    }
}
