package com.homelab.voiceassistant.tools

import com.homelab.voiceassistant.tools.ScreenText.Area
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTextTest {
    private val screen = ScreenText(1000, 2000)

    @Test fun whatCanBeSeenIsKeptApartFromTheRest() {
        screen.add("Title", Area(0, 100, 1000, 200))
        screen.add("Half off the bottom", Area(0, 1950, 1000, 2100))
        screen.add("Further down", Area(0, 2500, 1000, 2600))
        screen.add("Scrolled past", Area(0, -300, 1000, -200))
        screen.add("Next tab", Area(1000, 100, 2000, 200))
        screen.add("No place given", null)
        assertEquals("Title\nHalf off the bottom\nNo place given", screen.visible)
        assertEquals("Further down\nScrolled past", screen.more)
    }

    @Test fun aListThatIsPartOfTheScreenHidesItsRest() {
        screen.add("Under the button bar", Area(0, 1800, 1000, 1900), Area(0, 200, 1000, 1700))
        assertEquals("", screen.visible)
        assertEquals("Under the button bar", screen.more)
    }

    @Test fun tidiesUp() {
        screen.add("  Two\n  lines ", null)
        screen.add("Two lines", null)
        screen.add("•", null)
        screen.add(" (on)", null)
        assertEquals("Two lines\n(on)", screen.visible)
    }

    @Test fun signInCodesAreHidden() {
        for (code in listOf("123 456", "123456", "1234 5678", "Your code is 482913")) screen.add(code, null)
        for (fine in listOf("2027", "555-0100", "Order 123456", "12:30")) screen.add(fine, null)
        assertEquals(List(4) { ScreenText.HIDDEN } + listOf("2027", "555-0100", "Order 123456", "12:30"), screen.visible.split("\n"))
    }

    @Test fun longPagesAreCut() {
        repeat(1000) { screen.add("Line number $it", null) }
        assertTrue(screen.visible.length <= 4001 && screen.visible.endsWith("…"))
    }

    @Test fun addressesLoseTheirParameters() {
        assertEquals("example.org/bread", ScreenText.address("https://example.org/bread/?key=secret#part"))
        assertEquals("example.org", ScreenText.address("https://user:pw@example.org/"))
        assertEquals("example.org:8080/a", ScreenText.address("http://example.org:8080/a"))
        assertEquals(null, ScreenText.address("file:///sdcard/a"))
        assertEquals(null, ScreenText.address("not a url"))
    }
}
