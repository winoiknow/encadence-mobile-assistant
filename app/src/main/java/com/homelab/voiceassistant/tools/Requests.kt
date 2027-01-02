package com.homelab.voiceassistant.tools

import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/** Understanding what the assistant asked for: the parts of the tools that need no phone. */
internal object Requests {
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm EEE", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd EEE", Locale.ENGLISH)
    private val DAYS = mapOf(
        "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY, "wed" to Calendar.WEDNESDAY, "thu" to Calendar.THURSDAY,
        "fri" to Calendar.FRIDAY, "sat" to Calendar.SATURDAY, "sun" to Calendar.SUNDAY,
    )

    /** With the weekday, so that a model which mixed up its dates can notice. */
    fun stamp(t: LocalDateTime): String = STAMP.format(t)
    fun stamp(d: LocalDate): String = DAY.format(d)

    fun time(s: String): LocalTime? = runCatching {
        val (h, m) = s.trim().split(":").map { it.toInt() }
        LocalTime.of(h, m)
    }.getOrNull()

    fun date(s: String): LocalDate? = runCatching { LocalDate.parse(s.trim()) }.getOrNull()

    fun dateTime(s: String): LocalDateTime? = runCatching { LocalDateTime.parse(s.trim().replace(' ', 'T')) }.getOrNull()

    /** As the clock app wants them, or null if one isn't a day. */
    fun days(names: List<String>): List<Int>? = names.map { DAYS[it.lowercase().take(3)] ?: return null }.distinct()

    /** "1 h 5 min", "90 s" as "1 min 30 s". */
    fun length(seconds: Int): String = listOf(seconds / 3600 to "h", seconds % 3600 / 60 to "min", seconds % 60 to "s")
        .filter { it.first > 0 }.joinToString(" ") { "${it.first} ${it.second}" }

    /** The level for [percent]. Anything above zero can be heard. */
    fun volumeLevel(percent: Int, min: Int, max: Int): Int {
        val level = (max * percent.coerceIn(0, 100) / 100f).roundToInt()
        return level.coerceIn(if (percent > 0) maxOf(min, 1) else min, max)
    }

    /** About a tenth louder or quieter, whatever the number of steps the phone has. */
    fun volumeStep(level: Int, up: Boolean, min: Int, max: Int): Int {
        val step = (max / 10f).roundToInt().coerceAtLeast(1)
        return (if (up) level + step else level - step).coerceIn(min, max)
    }

    /**
     * Which of [names] someone means by [said]: the positions of the best matches, several if it isn't
     * clear. Speech recognition splits and misspells names ("next cloud", "signel").
     */
    fun matchNames(said: String, names: List<String>): List<Int> {
        val q = squash(said.lowercase().trim().removeSuffix(" app"))
        if (q.isEmpty()) return emptyList()
        fun pick(test: (String) -> Boolean) = names.indices.filter { test(names[it]) }
        return pick { squash(it) == q }
            .ifEmpty { pick { squash(it).startsWith(q) } }
            .ifEmpty { pick { name -> name.split(NOT_WORD).any { squash(it) == q } } }
            .ifEmpty { if (q.length < 3) emptyList() else pick { q in squash(it) } }
            .ifEmpty { if (q.length < 5) emptyList() else pick { levenshtein(squash(it), q) <= if (q.length < 8) 1 else 2 } }
    }

    private fun squash(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Names one conversation in one notification. It changes when the notification is about someone else, as
     * some apps reuse theirs, so an answer can't go to the wrong person.
     */
    fun notificationId(key: String, title: String): String =
        MessageDigest.getInstance("SHA-256").digest("$key\n$title".toByteArray())
            .take(6).joinToString("") { "%02x".format(it) }

    /** Whether [text] looks like it holds a code for signing in. Newer Android hides most of these by itself. */
    fun hasSignInCode(text: String): Boolean = CODE_WORD.containsMatchIn(text) && CODE.containsMatchIn(text)

    fun levenshtein(a: String, b: String): Int {
        val m = a.length; val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[n]
    }

    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val CODE_WORD = Regex("""(?i)\b(code|otp|passcode|pin|2fa|verif\w*|one[- ]time|log ?in|sign ?in)\b""")
    private val CODE = Regex("""(?<![\d.,:/$€£])(\d{4,8}|\d{3}[- ]\d{3}|[A-Z]-\d{4,8})(?![\d:/]|[.,]\d)""")
}
