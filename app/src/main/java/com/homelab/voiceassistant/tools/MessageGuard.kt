package com.homelab.voiceassistant.tools

/**
 * Stops the agent texting people things the user never said. Told only "text Mom", a model sometimes
 * writes a message itself, whatever its instructions say. So a text, or an answer to one, must share words with what the user
 * said in this conversation. If it doesn't, it is refused once, and accepted after the user has spoken
 * again: by then the agent has asked for the message, or read out its own.
 */
class MessageGuard(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val said = HashSet<String>()
    private var utterances = 0
    private var refusedAt: Int? = null
    private var lastHeard: Long? = null

    /** A new conversation: forget the last one. */
    @Synchronized fun reset() { said.clear(); utterances = 0; refusedAt = null; lastHeard = null }

    /** The user said or typed [text]. */
    @Synchronized fun heard(text: String) {
        said += words(text.replace(SPEAKER_TAG, ""))
        utterances++
        lastHeard = clock()
    }

    /** Whether [body] may be sent to [recipient] (the name used, as spoken or as in contacts). */
    @Synchronized fun allows(recipient: String, body: String): Boolean {
        // Nobody is talking to the phone, so there is nothing to compare with (e.g. a webhook call
        // from a chat elsewhere).
        val heardAt = lastHeard ?: return true
        if (clock() - heardAt > RECENT_MS) return true
        val answered = refusedAt?.let { utterances > it } ?: false
        if (answered || matches(recipient, body)) { refusedAt = null; return true }
        refusedAt = utterances
        return false
    }

    private fun matches(recipient: String, body: String): Boolean {
        val all = words(body)
        val names = words(recipient)
        val telling = all.filter { w -> w !in FILLER && names.none { same(it, w) } }
        if (telling.isEmpty()) return all.isNotEmpty() && said.containsAll(all)
        val shared = telling.count { w -> said.any { it !in FILLER && same(it, w) } }
        return shared >= telling.size * MIN_SHARED
    }

    /** Equal, or forms of one word ("pick" and "picking", "Claus" and "Clause"). */
    private fun same(a: String, b: String) =
        a == b || (minOf(a.length, b.length) >= 4 && (a.startsWith(b) || b.startsWith(a)))

    private fun words(s: String): Set<String> =
        s.lowercase().replace("\u2019", "'").split(NOT_WORD).map { it.trim('\'') }.filter { it.isNotEmpty() }.toSet()

    companion object {
        /** Shared by the conversation, which reports what was said, and the tools, which check it. */
        val shared = MessageGuard()

        const val REFUSAL = "not sent: the user didn't say this. Ask them what the message should say, or read " +
            "them this one and ask if it's right. Call this tool again only after they answer."

        private const val MIN_SHARED = 0.34
        private const val RECENT_MS = 120_000L
        private val SPEAKER_TAG = Regex("""^\s*\[[^\]]*]""")
        private val NOT_WORD = Regex("""[^\p{L}\p{N}']+""")

        /** Words that carry no message: grammar, and the words used to ask for a text. */
        private val FILLER = (
            "a an the and or but if so to of in on at for from with by as is are was were be been am do does did " +
                "i i'm i'll i'd i've me my you you're your he he's him his she she's her we we're us our they " +
                "they're them their it it's its this that that's there here have has had will would can could " +
                "should just not no hi hey hello please thanks thank want need like let let's get got give " +
                "text texts message messages send sending sent tell say saying sms reply replying answer respond skylar"
            ).split(" ").toSet()
    }
}
