package com.homelab.voiceassistant.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlRulesTest {
    @Test fun `money, passwords, codes and the phone's own controls are off limits`() {
        listOf("com.android.settings" to "Settings", "com.google.android.permissioncontroller" to "Permission controller",
            "com.android.packageinstaller" to "Package installer", "com.homelab.voiceassistant" to "enCadence",
            "com.x8bit.bitwarden" to "Bitwarden", "com.beemdevelopment.aegis" to "Aegis", "com.chase.sig.android" to "Chase",
            "com.kunzisoft.keepass.libre" to "KeePassDX", "proton.android.pass" to "Proton Pass", "org.example" to "Ente Auth",
            "com.example.mybank" to "My money", "com.paypal.android.p2pmobile" to "PayPal", "com.example" to "First National Bank",
        ).forEach { (name, label) -> assertTrue(label, ControlRules.blocked(name, label)) }
    }

    @Test fun `everyday apps can be chosen`() {
        listOf("com.fsck.k9" to "K-9 Mail", "org.mozilla.firefox" to "Firefox", "com.android.contacts" to "Contacts",
            "org.thoughtcrime.securesms" to "Signal", "com.nextcloud.client" to "Nextcloud", "com.android.calculator2" to "Calculator",
        ).forEach { (name, label) -> assertFalse(label, ControlRules.blocked(name, label)) }
    }

    @Test fun `it asks before anything final or unknown`() {
        listOf("Send", "SEND SMS", "Place order", "Buy now", "Delete", "Move to trash", "Log out", "Check out", "", "⋮").forEach { assertTrue(it, ControlRules.needsYes(it)) }
        listOf("Search", "Reply", "Inbox", "Next", "Sender details", "Back", "New contact", "Save").forEach { assertFalse(it, ControlRules.needsYes(it)) }
    }

    @Test fun `the closest name wins`() {
        val labels = listOf("Save", "Save recipe", "Saved pages", "Jane Doe Mobile", "Wi-Fi")
        assertEquals(listOf(0), ControlRules.find("save", labels))
        assertEquals(listOf(1), ControlRules.find("Save recipe.", labels))
        assertEquals(listOf(3), ControlRules.find("mobile", labels))
        assertEquals(listOf(4), ControlRules.find("wi fi", labels))
        assertEquals(emptyList<Int>(), ControlRules.find("sav", labels))
        assertEquals(listOf(0, 2), ControlRules.find("Edit", listOf("Edit", "Share", "edit")))
    }

    @Test fun `a name works the way the assistant was told it`() {
        val long = "Sponsored Ovation Bistro and Bar, Winter Haven 4.7 stars (4,949) Restaurant with a wheelchair accessible entrance"
        val labels = listOf("First name", "Mobile", "Home", long, "Airplane mode (off)", "Lights (on)", "Lights")
        assertEquals(listOf(0), ControlRules.find(ControlRules.named("First name", field = true), labels))
        assertEquals(listOf(1), ControlRules.find(ControlRules.named("Mobile", on = true), labels))
        assertEquals(listOf(2), ControlRules.find(ControlRules.named("Home", on = false), labels))
        assertEquals(listOf(3), ControlRules.find(ControlRules.named(long), labels))
        assertEquals(listOf(4), ControlRules.find("Airplane mode (off)", labels))
        assertEquals(listOf(5), ControlRules.find("Lights (on)", labels))
        assertEquals(emptyList<Int>(), ControlRules.find("(text field)", labels))
    }

    @Test fun `a spoken yes is only for sending a message`() {
        listOf("Send", "Send message", "SMS Send", "SEND SMS", "Send now").forEach { assertTrue(it, ControlRules.sendsMessage(it)) }
        listOf("Send money", "Send $20", "Send and delete", "Delete", "Place order", "Call", "Send invitation to all", "").forEach { assertFalse(it, ControlRules.sendsMessage(it)) }
    }

    @Test fun `emptying a search field isn't deleting`() {
        listOf("Clear search field", "Clear text", "clear the search box", "Clear query").forEach { assertFalse(it, ControlRules.needsYes(it)) }
        listOf("Clear", "Clear all", "Clear search history", "Clear text messages", "Clear search", "Delete text").forEach { assertTrue(it, ControlRules.needsYes(it)) }
    }
}
