package com.homelab.voiceassistant.tools

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestsTest {
    private val apps = listOf("Signal", "Nextcloud", "Nextcloud Talk", "Home Assistant", "Clock", "Calendar", "Camera", "Organic Maps", "Settings", "Files", "Proton Mail", "X")
    private fun match(said: String) = Requests.matchNames(said, apps).map { apps[it] }

    @Test fun `apps are found as people say them`() {
        assertEquals(listOf("Signal"), match("signal"))
        assertEquals(listOf("Signal"), match("the Signal app".removePrefix("the ")))
        assertEquals(listOf("Nextcloud"), match("next cloud")) // the exact one, not also Talk
        assertEquals(listOf("Nextcloud Talk"), match("nextcloud talk"))
        assertEquals(listOf("Organic Maps"), match("maps"))
        assertEquals(listOf("Proton Mail"), match("mail"))
        assertEquals(listOf("Signal"), match("signel"))
        assertEquals(listOf("X"), match("x"))
        assertEquals(listOf("Clock"), match("clonk"))
    }

    @Test fun `an unclear or unknown app isn't guessed`() {
        assertEquals(listOf("Calendar", "Camera"), match("ca"))
        assertEquals(emptyList<String>(), match("banking"))
        assertEquals(emptyList<String>(), match("  ?"))
    }

    @Test fun `times and days`() {
        assertEquals(LocalTime.of(7, 30), Requests.time("7:30"))
        for (bad in listOf("24:00", "7pm", "7", "")) assertNull(bad, Requests.time(bad))
        assertEquals(listOf(Calendar.MONDAY, Calendar.SUNDAY), Requests.days(listOf("mon", "Sunday", "mon")))
        assertNull(Requests.days(listOf("mon", "someday")))
        assertEquals(LocalDate.of(2027, 1, 31), Requests.date("2027-01-31"))
        assertNull(Requests.date("2027-02-30"))
        assertNull(Requests.date("2027-01-31T10:00"))
        assertEquals(LocalDateTime.of(2027, 1, 31, 15, 0), Requests.dateTime("2027-01-31 15:00"))
        assertEquals("2027-01-31T15:00 Sun", Requests.stamp(LocalDateTime.of(2027, 1, 31, 15, 0)))
        assertEquals("1 h 5 min", Requests.length(3900))
        assertEquals("1 min 30 s", Requests.length(90))
    }

    @Test fun `volumes`() {
        assertEquals(0, Requests.volumeLevel(0, 0, 25))
        assertEquals(1, Requests.volumeLevel(1, 0, 25)) // more than nothing can be heard
        assertEquals(10, Requests.volumeLevel(40, 0, 25))
        assertEquals(25, Requests.volumeLevel(100, 0, 25))
        assertEquals(1, Requests.volumeLevel(0, 1, 7)) // the voice can't be silenced
        assertEquals(6, Requests.volumeStep(5, true, 1, 7))
        assertEquals(7, Requests.volumeStep(7, true, 1, 7))
        assertEquals(2, Requests.volumeStep(5, false, 0, 25))
        assertEquals(0, Requests.volumeStep(1, false, 0, 25))
    }

    @Test fun `an answer stays with its conversation`() {
        val mom = Requests.notificationId("0|chat|1", "Mom")
        assertTrue(mom.matches(Regex("[0-9a-f]{12}")))
        assertEquals(mom, Requests.notificationId("0|chat|1", "Mom"))
        assertNotEquals(mom, Requests.notificationId("0|chat|1", "Boss"))
        assertNotEquals(mom, Requests.notificationId("0|chat|2", "Mom"))
    }

    @Test fun `sign-in codes are recognized, ordinary messages aren't`() {
        for (code in listOf("Your verification code is 482913", "G-482913 is your Google verification code", "123 456 is your login code", "Use PIN 4821."))
            assertTrue(code, Requests.hasSignInCode(code))
        for (plain in listOf("Dinner at 7?", "Meet me in 2027", "Your order of $1200.50 shipped", "Can you review my code later?", "The gate code party is at 10:30"))
            assertFalse(plain, Requests.hasSignInCode(plain))
    }
}
