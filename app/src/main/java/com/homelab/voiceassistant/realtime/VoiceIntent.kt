package com.homelab.voiceassistant.realtime

/**
 * A device action recognized directly from the user's transcript, so the phone can act without
 * relying on the cloud agent to emit the webhook (which has proven unreliable at tool emission).
 * Deliberately narrow: only fully-specified, one-shot commands. Anything that needs follow-up
 * dialog (e.g. "send a text to Mom" with no body) is left to the agent, which is better at it and
 * shouldn't be fought by a parallel device-side conversation.
 */
sealed interface VoiceIntent {
    data class Call(val name: String) : VoiceIntent
    data class Sms(val name: String, val body: String) : VoiceIntent
}

object VoiceIntentParser {

    /** Parse a transcript into a one-shot device intent, or null if it isn't clearly one. */
    fun parse(transcript: String): VoiceIntent? {
        val t = transcript.trim().trim('.', '!', '?', ',', ' ').trim()
        if (t.isEmpty()) return null

        // SMS with an inline body, e.g. "text Mom saying I'm on my way",
        // "send a message to Dad that I'll be late", "message Alex: running behind".
        for (re in SMS_PATTERNS) {
            val m = re.find(t) ?: continue
            val name = m.groupValues[1].cleanName()
            val body = m.groupValues[2].trim()
            if (name.isNotEmpty() && body.isNotEmpty()) return VoiceIntent.Sms(name, body)
        }

        // Calls, e.g. "call Mom", "phone Dr. Lee", "dial Mom's mobile".
        CALL_PATTERN.find(t)?.let { m ->
            val name = m.groupValues[1].cleanName()
            if (name.isNotEmpty()) return VoiceIntent.Call(name)
        }
        return null
    }

    /** Trim filler the user/STT may append to a spoken name ("call mom please", "for me"). */
    private fun String.cleanName(): String =
        trim().trim('.', '!', '?', ',').trim()
            .replace(Regex("\\s+(please|now|for me|right now)$", RegexOption.IGNORE_CASE), "")
            .trim()

    private const val SAY = "(?:saying|that says|that say|that|to say|:)"

    // First match wins; all are case-insensitive and require an explicit body separator so the body
    // can't be swallowed into the name. Non-greedy name capture stops at the separator.
    private val SMS_PATTERNS = listOf(
        // "(send a) text/message/sms (message) to NAME saying BODY"
        Regex("^(?:please\\s+)?(?:send\\s+)?(?:a\\s+|an\\s+)?(?:text|sms|message)(?:\\s+message)?\\s+to\\s+(.+?)\\s+$SAY\\s+(.+)$", RegexOption.IGNORE_CASE),
        // "text/message NAME saying BODY"
        Regex("^(?:please\\s+)?(?:text|message)\\s+(.+?)\\s+$SAY\\s+(.+)$", RegexOption.IGNORE_CASE),
        // "send/text NAME a text/message saying BODY"
        Regex("^(?:please\\s+)?(?:send|text)\\s+(.+?)\\s+(?:a\\s+|an\\s+)?(?:text|sms|message)\\s+$SAY\\s+(.+)$", RegexOption.IGNORE_CASE),
    )

    private val CALL_PATTERN =
        Regex("^(?:please\\s+)?(?:call|phone|dial|ring)\\s+(.+)$", RegexOption.IGNORE_CASE)
}
