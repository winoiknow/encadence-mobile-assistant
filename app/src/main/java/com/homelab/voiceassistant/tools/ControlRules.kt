package com.homelab.voiceassistant.tools

/** What the assistant may do inside other apps, and what it must ask about first. The part that needs no phone. */
internal object ControlRules {
    /** Whether an app stays off limits whatever the user chose: money, passwords, sign-in codes and the phone's own controls. */
    fun blocked(packageName: String, label: String): Boolean =
        packageName in SYSTEM || SYSTEM_PARTS.any { packageName.endsWith(it) } || PRIVATE.containsMatchIn(label) ||
            PRIVATE_PARTS.any { it in packageName.lowercase() }

    /** Whether tapping something called [label] could send, buy, delete or agree to something. Without a name there's no telling. */
    fun needsYes(label: String): Boolean = label.none { it.isLetterOrDigit() } || (FINAL.containsMatchIn(label) && !EMPTIES_FIELD.matches(label.trim()))

    /** Whether [label] is a button that sends a message. For that a spoken yes will do. */
    fun sendsMessage(label: String): Boolean = SENDS.matches(words(label))

    /**
     * Which of [labels] is meant by [said]: every one that fits equally well. Unlike app names these are read from
     * the screen, so there's no guessing at the spelling. What [named] adds to a name may be left in.
     */
    fun find(said: String, labels: List<String>): List<Int> {
        val q = words(said)
        if (q.isEmpty()) return emptyList()
        fun pick(test: (String) -> Boolean) = labels.indices.filter { test(words(labels[it])) }
        return pick { it == q }
            .ifEmpty { if (said.trimEnd().endsWith(CUT)) pick { it.startsWith(q) } else emptyList() }
            .ifEmpty { pick { it.startsWith("$q ") } }
            .ifEmpty { pick { " $q " in " $it " } }
            .ifEmpty { said.replace(KIND, "").let { if (it != said) find(it, labels) else emptyList() } }
    }

    /** What the assistant is told about something called [label]: its name, cut if it's long, and what it is. */
    fun named(label: String, field: Boolean = false, on: Boolean? = null): String =
        shorten(label) + when { field -> " (text field)"; on == true -> " (on)"; on == false -> " (off)"; else -> "" }

    fun shorten(label: String) = if (label.length <= MAX_SHOWN) label else label.take(MAX_SHOWN).trimEnd() + CUT

    private fun words(s: String) = s.lowercase().split(NOT_WORD).filter { it.isNotEmpty() }.joinToString(" ")

    private const val MAX_SHOWN = 80
    private const val CUT = "…"
    private val KIND = Regex("""\s*\((text field|on|off)\)\s*$""", RegexOption.IGNORE_CASE)
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val SYSTEM = setOf("com.android.settings", "com.android.systemui", "com.homelab.voiceassistant")
    private val SYSTEM_PARTS = listOf(".permissioncontroller", ".packageinstaller")
    private val PRIVATE = Regex(
        """(?i)\b(settings|bank\w*|credit union|wallet|pay|paypal|venmo|zelle|cash app|finance|invest\w*|trading|crypto|bitcoin|coinbase|""" +
            """robinhood|schwab|fidelity|vanguard|chase|citi|usaa|wells fargo|capital one|navy federal|american express|""" +
            """password\w*|\w*pass(wd)?|keepass\w*|bitwarden|vaultwarden|1password|vault|\w*auth\w*|aegis|otp|2fa|yubi\w*)\b""",
    )
    private val SENDS = Regex("""(sms |mms |text )?send( now| message| sms| mms| text| email| mail| reply)?""")
    private val PRIVATE_PARTS = listOf("bank", "wallet", "password", "keepass", "bitwarden", "authenticator", "twofactor", "aegis", "otp.")
    private val FINAL = Regex(
        """(?i)\b(send|post|publish|submit|pay|buy|purchase|order|check ?out|subscribe|unsubscribe|donate|transfer|withdraw|bid|book|reserve|""" +
            """delete|remove|erase|clear|discard|empty|trash|reset|uninstall|install|confirm|accept|agree|allow|approve|authorize|grant|""" +
            """call|dial|block|report|log ?out|sign ?out|spam)\b""",
    )

    /** The cross in a search field. It takes back what was typed there, nothing more. */
    private val EMPTIES_FIELD = Regex("""(?i)clear( the)?( search| query| text| input)?( field| box| bar| query| text| input)""")
}
