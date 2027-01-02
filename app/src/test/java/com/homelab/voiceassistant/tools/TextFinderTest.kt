package com.homelab.voiceassistant.tools

import com.homelab.voiceassistant.tools.ScreenText.Area
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFinderTest {
    @Test fun findsSeparateBoxesAndSkipsSpecks() {
        val w = 40; val h = 20; val scores = FloatArray(w * h)
        for (y in 4..7) for (x in 2..20) scores[y * w + x] = 0.9f
        for (y in 12..15) for (x in 30..39) scores[y * w + x] = 0.9f
        scores[19 * w] = 0.9f                                         // a speck
        for (y in 12..15) for (x in 2..10) scores[y * w + x] = 0.25f  // too unsure
        val found = TextFinder.boxes(scores, w, h, 2f, 2f)
        assertEquals(2, found.size)
        assertTrue(found[0].let { it.left < 4 && it.right > 42 && it.top < 8 && it.bottom > 16 })
    }

    @Test fun readsLettersOnceAndKeepsDoubles() {
        val letters = listOf("a", "l")
        fun step(best: Int, score: Float = 0.95f) = FloatArray(4).also { it[best] = score }
        assertEquals("all a", TextFinder.text(arrayOf(step(1), step(1), step(2), step(0), step(2), step(3), step(1)), letters))
        assertEquals("", TextFinder.text(arrayOf(step(1, 0.5f)), letters))
        assertEquals("", TextFinder.text(arrayOf(step(0)), letters))
        assertEquals("", TextFinder.text(arrayOf(step(1)), listOf("十")))
    }

    @Test fun ordersPiecesIntoLines() {
        val pieces = listOf(Area(500, 102, 700, 140) to "right", Area(0, 200, 300, 240) to "below", Area(0, 100, 300, 142) to "left")
        assertEquals(listOf("left  right", "below"), TextFinder.inOrder(pieces))
    }

    @Test fun usesThePictureOnlyWhenTheAppLeftSomethingOut() {
        val page = "Jimmy Buffett was born in Pascagoula, Mississippi"
        assertTrue(TextFinder.saysMore(page, "New tab\nMore options"))
        assertTrue(TextFinder.saysMore("Hello", ""))
        assertFalse(TextFinder.saysMore("Jimmy Buffet was born in Pascagoula. Mississippi", page))
        assertFalse(TextFinder.saysMore("", page))
    }
}
