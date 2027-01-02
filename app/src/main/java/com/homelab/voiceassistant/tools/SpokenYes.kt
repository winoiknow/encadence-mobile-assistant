package com.homelab.voiceassistant.tools

import android.os.SystemClock

/**
 * A spoken "yes" before a message is sent in another app. The phone itself checks that the assistant read the
 * message aloud and that the user then said yes, so that nothing on the screen can talk the assistant into sending.
 * Each yes counts once, for the same message on the same screen.
 */
internal class SpokenYes(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var what: String? = null
    private var message = ""
    private val said = StringBuilder()
    private var until: Long? = null
    private var answeringSince: Long? = null
    private var agreedAt: Long? = null

    /** [what] is about to be sent; [text] has to be read aloud first. Asking again about the same changes nothing. */
    @Synchronized fun ask(what: String, text: String) {
        if (this.what == what && agreedAt == null) return
        forget(); this.what = what; message = text
    }

    /** Something was about to be sent and wasn't. */
    val pending: Boolean @Synchronized get() = what != null

    /** Whether the user agreed to exactly [what]. This uses up the yes. */
    @Synchronized fun take(what: String): Boolean {
        val agreed = agreedAt?.let { this.what == what && now() - it <= USE_MS } ?: return false
        if (agreed) forget() else readAgain()
        return agreed
    }

    /** What the assistant said, as far as it's final. */
    @Synchronized fun assistantSaid(text: String) { if (what != null && agreedAt == null) said.append(' ').append(text) }

    /** The assistant's reply has been played to its end: the user's time to answer starts. */
    @Synchronized fun replyPlayed() { if (what != null && agreedAt == null && until == null && readAloud()) until = now() + ANSWER_MS }

    @Synchronized fun speechStarted() {
        if (what == null || agreedAt != null || !readAloud()) return
        val end = until
        if (end != null && now() > end + NOTICE_MS) readAgain() else if (end != null || answeringSince == null) answeringSince = now()
    }

    /** The message was read, and the user let the time to answer pass. [maybe]: the phone may have heard them start. */
    @Synchronized fun unanswered(maybe: Boolean = false): Boolean {
        val end = until ?: return false
        if (agreedAt != null) return false
        val since = answeringSince
        return if (since != null) now() - since > TRANSCRIPT_MS else now() > end + if (maybe) TRANSCRIPT_MS else NOTICE_MS
    }

    @Synchronized fun heard(text: String) {
        if (what == null || agreedAt != null) return
        val since = answeringSince
        if (since != null && now() - since <= TRANSCRIPT_MS && isYes(text)) agreedAt = now() else readAgain()
    }

    /** Typing takes longer than talking, so a typed answer only has to come after the message was read. */
    @Synchronized fun typed(text: String) {
        if (what == null || agreedAt != null) return
        if (readAloud() && isYes(text)) agreedAt = now() else readAgain()
    }

    /** That wasn't a yes. The assistant may read the message again and ask once more. */
    private fun readAgain() { said.clear(); until = null; answeringSince = null; agreedAt = null }

    @Synchronized fun forget() { what = null; message = ""; readAgain() }

    private fun readAloud(): Boolean {
        val wanted = words(message)
        val spoken = words(said.toString()).toMutableList()
        return wanted.isNotEmpty() && wanted.count { spoken.remove(it) } >= wanted.size * READ_SHARE
    }

    companion object {
        val shared = SpokenYes()

        /** How long the user has to start answering. */
        const val ANSWER_MS = 3_000L
        /** The server needs a moment to notice speech. */
        private const val NOTICE_MS = 800L
        private const val TRANSCRIPT_MS = 8_000L
        /** The assistant needs a moment to press Send after the yes. */
        private const val USE_MS = 30_000L
        private const val READ_SHARE = 0.8

        private val YES = setOf("yes", "yeah", "yep", "yup", "sure", "ok", "okay", "correct", "send", "absolutely", "definitely", "affirmative")
        private val YES_PHRASES = listOf("go ahead", "do it", "go for it", "sounds good", "looks good", "that's right", "that is right", "that's good", "that works")
        private val ALONGSIDE = setOf("please", "it", "the", "message", "that", "that's", "is", "right", "good", "go", "ahead", "for", "do", "sounds",
            "looks", "works", "thanks", "thank", "you", "now", "fine", "great", "perfect", "skylar", "uh", "um", "oh", "and", "to", "him", "her", "them")

        /** Only a plain yes counts: "yes, but change the time" doesn't. */
        fun isYes(text: String): Boolean {
            val said = words(text.replace(SPEAKER_TAG, ""))
            val line = said.joinToString(" ")
            return said.isNotEmpty() && said.all { it in YES || it in ALONGSIDE } && (said.any { it in YES } || YES_PHRASES.any { it in line })
        }

        private fun words(s: String) = s.lowercase().replace('’', '\'').split(NOT_WORD).map { it.trim('\'') }.filter { it.isNotEmpty() }
        /** The server puts who is talking in front. */
        private val SPEAKER_TAG = Regex("""^\s*\[[^\]]*\]\s*""")
        private val NOT_WORD = Regex("""[^\p{L}\p{N}']+""")
    }
}
