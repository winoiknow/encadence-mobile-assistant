package com.homelab.voiceassistant.tools

/** Turns what Android says is on a screen into text for the assistant. The part that needs no phone. */
internal class ScreenText(private val width: Int, private val height: Int) {

    /** An area of the screen, in pixels. */
    class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun overlap(o: Area) = Area(maxOf(left, o.left), maxOf(top, o.top), minOf(right, o.right), minOf(bottom, o.bottom))
        val empty get() = right <= left || bottom <= top
    }

    private val shown = ArrayList<String>()
    private val further = ArrayList<String>()

    /**
     * Add a piece of text at [place], of which only what's inside [window] can be seen. Without a place it
     * counts as seen. What's above or below is kept apart, and what's off to the side, like the next tab, is left out.
     */
    fun add(text: String, place: Area?, window: Area = Area(0, 0, width, height)) {
        val clean = text.replace(SPACES, " ").trim()
        if (clean.none { it.isLetterOrDigit() }) return
        val list = when {
            place == null || !place.overlap(window).empty -> shown
            place.left < window.right && place.right > window.left -> further
            else -> return
        }
        if (list.lastOrNull() != clean) list.add(clean)
    }

    /** What can be seen, and the rest of the page. */
    val visible: String get() = join(shown)
    val more: String get() = join(further)

    private fun join(lines: List<String>): String {
        val text = lines.joinToString("\n", transform = ::conceal)
        return if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT).trimEnd() + "…"
    }

    companion object {
        private const val MAX_TEXT = 4000
        const val HIDDEN = "(hidden: it looks like a sign-in code)"
        private val SPACES = Regex("""\s+""")
        /** As authenticator apps show them: six or eight digits with nothing else on the line. */
        private val CODE = Regex("""\d{3}[ -]?\d{3}|\d{4}[ -]?\d{4}""")
        fun conceal(line: String) = if (CODE.matches(line) || Requests.hasSignInCode(line)) HIDDEN else line

        /** A page's address without what follows the path, as that can hold keys and searches. */
        fun address(url: String): String? = runCatching { java.net.URI(url) }.getOrNull()
            ?.takeIf { it.scheme?.lowercase() in setOf("http", "https") && !it.host.isNullOrEmpty() }
            ?.let { it.host + (if (it.port > 0) ":${it.port}" else "") + it.path.orEmpty().trimEnd('/') }
    }
}
