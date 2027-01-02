package com.homelab.voiceassistant.tools

import com.homelab.voiceassistant.tools.ScreenText.Area
import kotlin.math.roundToInt

/** The parts of reading text from a picture that need neither a phone nor a model. */
internal object TextFinder {
    private const val MIN_SCORE = 0.2f       // for a point to belong to text
    private const val MIN_BOX_SCORE = 0.4f   // for the whole box
    private const val GROW = 1.4f            // the model marks the middle of a line; this gets its edges back
    private const val MIN_SIDE = 3
    private const val MIN_CONFIDENCE = 0.8f  // icons that were taken for letters score lower

    /** The boxes around lines of text in a map of scores, scaled by [sx] and [sy] to the picture's own size. */
    fun boxes(scores: FloatArray, width: Int, height: Int, sx: Float, sy: Float): List<Area> {
        val seen = BooleanArray(scores.size)
        val queue = IntArray(scores.size)
        val out = ArrayList<Area>()
        for (start in scores.indices) {
            if (seen[start] || scores[start] <= MIN_SCORE) continue
            var head = 0; var tail = 0; var sum = 0f
            var left = width; var right = 0; var top = height; var bottom = 0
            queue[tail++] = start; seen[start] = true
            while (head < tail) {
                val at = queue[head++]
                val x = at % width; val y = at / width
                sum += scores[at]
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
                fun visit(next: Int) { if (!seen[next] && scores[next] > MIN_SCORE) { seen[next] = true; queue[tail++] = next } }
                if (x > 0) visit(at - 1)
                if (x < width - 1) visit(at + 1)
                if (y > 0) visit(at - width)
                if (y < height - 1) visit(at + width)
            }
            val w = right - left + 1; val h = bottom - top + 1
            if (w < MIN_SIDE || h < MIN_SIDE || sum / tail < MIN_BOX_SCORE) continue
            val grow = w * h * GROW / (2 * (w + h))
            out.add(Area(((left - grow) * sx).roundToInt(), ((top - grow) * sy).roundToInt(),
                ((right + 1 + grow) * sx).roundToInt(), ((bottom + 1 + grow) * sy).roundToInt()))
        }
        return out
    }

    /**
     * The text in the model's output: for each step the scores of all characters, the first of which means "none".
     * A character that lasts several steps counts once. Empty if the model wasn't sure.
     */
    fun text(steps: Array<FloatArray>, characters: List<String>): String {
        val out = StringBuilder()
        var sure = 0f; var count = 0; var last = 0
        for (scores in steps) {
            var best = 0
            for (i in scores.indices) if (scores[i] > scores[best]) best = i
            if (best != 0 && best != last) { out.append(characters.getOrElse(best - 1) { " " }); sure += scores[best]; count++ }
            last = best
        }
        val icon = count == 1 && Character.isIdeographic(out.codePointAt(0)) // a plus sign looks like 十
        return if (count > 0 && !icon && sure / count >= MIN_CONFIDENCE) out.toString().trim() else ""
    }

    /** Top to bottom, and left to right for pieces on the same line, which are joined into one. */
    fun inOrder(pieces: List<Pair<Area, String>>): List<String> {
        val rows = ArrayList<MutableList<Pair<Area, String>>>()
        for (p in pieces.sortedBy { it.first.top + it.first.bottom }) {
            val middle = (p.first.top + p.first.bottom) / 2
            val row = rows.lastOrNull()?.takeIf { r -> r.all { middle in it.first.top..it.first.bottom } }
            if (row != null) row.add(p) else rows.add(mutableListOf(p))
        }
        return rows.map { r -> r.sortedBy { it.first.left }.joinToString("  ") { it.second } }
    }

    /**
     * Whether the picture says clearly more than what the app shared, so that the app left something out. Compared
     * by words, as the two never match exactly.
     */
    fun saysMore(picture: String, shared: String): Boolean {
        val seen = words(picture)
        if (seen.size < 3) return shared.isBlank() && seen.isNotEmpty()
        val known = words(shared).toSet()
        return seen.count { it in known } < seen.size * 0.6f
    }

    private fun words(s: String) = s.lowercase().split(NOT_WORD).filter { it.length > 1 }
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
}
