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
}
