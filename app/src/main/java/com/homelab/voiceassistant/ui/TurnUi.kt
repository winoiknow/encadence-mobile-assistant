package com.homelab.voiceassistant.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * State and routing for everything shown during a turn. A turn is drawn on one of two surfaces: the
 * full view ([TurnActivity]) or, once it leaves the foreground, the floating [OrbOverlay]. Both read
 * from here, so the conversation carries over when the user shrinks or expands it.
 *
 * Fields other than the @Volatile ones are confined to the main thread. The conversation text lives
 * in memory only and is cleared when the next turn starts.
 */
object TurnUi {
    private const val TAG = "TurnUi"

    enum class Mode(val color: Int, val label: String) {
        LISTEN(0xFF3DDC97.toInt(), "Listening"),
        THINK(0xFFB79BFF.toInt(), "Thinking"),
        SPEAK(0xFF4DA3FF.toInt(), "Speaking"),
    }

    /** One message. While [open], more reply text joins it; [settled] is the part already final. */
    class Line(val fromUser: Boolean, var text: String, var open: Boolean, var settled: String = "")

    /** An app about to open: counting down, or (when [seconds] is null) waiting for an unlock. With [yes] it's a question, answered by that button or Cancel. */
    class Action(val title: String, val detail: String, var seconds: Int?, val yes: String? = null, val onResult: (Boolean) -> Unit)

    /** The app most recently opened this turn, so the full view can offer a way back to it. */
    class Opened(val label: String, val intent: Intent)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private val orb = OrbOverlay()

    @Volatile var active = false; private set
    @Volatile var mode = Mode.LISTEN; private set
    /** Smoothed-by-the-view audio level (0..1) of whoever is talking. */
    @Volatile var level = 0f; private set
    /** Share of the quiet window left (1..0) while it is being counted down on the orb, else null. */
    @Volatile var quietLeft: Float? = null; private set
    /** Last tap or app launch; restarts the quiet window so the turn can't end under the user's thumb. */
    @Volatile var lastInteractionMs = 0L; private set
    /** The user is typing in the full view; the mic is paused meanwhile. */
    @Volatile var typing = false; private set
    @Volatile private var fullShown = false
    @Volatile private var orbShown = false
    @Volatile private var deliberate = false
    @Volatile private var actionPending = false

    val lines = ArrayList<Line>()
    var action: Action? = null; private set
    var opened: Opened? = null; private set
    /** Where the user's next transcript belongs: it can arrive after the reply has started. */
    private var userAt = 0

    /**
     * Whether to wait through a longer silence: the user shrank the view or opened an app from it
     * (so is likely reading), or an app is waiting to open. Merely leaving the view doesn't count —
     * that also happens when a phone call takes over the screen.
     */
    val extended: Boolean get() = actionPending || (orbShown && deliberate)

    fun start(context: Context) {
        app = context.applicationContext
        active = true
        mode = Mode.LISTEN
        level = 0f
        quietLeft = null
        deliberate = false
        typing = false
        main.post {
            lines.clear(); userAt = 0
            action = null; actionPending = false; opened = null
            TurnActivity.show(app)
            main.removeCallbacks(checkShown)
            main.postDelayed(checkShown, SHOW_CHECK_MS)
        }
    }

    /**
     * Android sometimes refuses to open the full view from the background, without telling us. Fall back
     * to the orb; having it on screen also permits a second try at the full view.
     */
    private val checkShown = Runnable {
        if (!active || fullShown || orbShown) return@Runnable
        Log.w(TAG, "full view didn't open; showing the orb and trying again")
        orbShown = orb.show(app)
        main.postDelayed({ if (active && !fullShown && !deliberate) TurnActivity.show(app) }, SHOW_RETRY_MS)
    }

    fun end() {
        active = false
        quietLeft = null
        main.post {
            if (active) return@post // a new turn already took over
            resolve(false)
            orb.hide(); orbShown = false
            TurnActivity.dismiss()
        }
    }

    fun setMode(m: Mode) {
        mode = m
        if (m != Mode.LISTEN) quietLeft = null
        refresh()
    }

    /** Raw RMS from the mic or the speaker; gained so ordinary speech spans most of the range. */
    fun setLevel(rms: Float) { level = (rms * LEVEL_GAIN).coerceIn(0f, 1f) }

    fun setQuiet(left: Float?) { quietLeft = left?.coerceIn(0f, 1f) }

    fun userSpeaking() { quietLeft = null; main.post { userAt = lines.size } }

    fun userSaid(text: String) = main.post {
        lines.add(userAt.coerceAtMost(lines.size), Line(true, text.trim(), false))
        userAt = lines.size
        render()
    }

    fun userTyped(text: String) = main.post {
        lines.add(Line(true, text, false))
        userAt = lines.size
        render()
    }

    fun setTyping(on: Boolean) { typing = on; touch(); refresh() }

    /** A new reply is starting: its text gets a message of its own. */
    fun replyStarted() = main.post { lines.forEach { it.open = false } }

    /**
     * Reply text: a streamed piece, or a complete transcript when [done]. The server may send several
     * complete transcripts for one reply (one per sentence), so they are joined into one message.
     */
    fun assistantSaid(text: String, done: Boolean) = main.post {
        val line = lines.lastOrNull { !it.fromUser && it.open }
            ?: if (text.isBlank()) return@post else Line(false, "", true).also { lines.add(it) }
        if (done) {
            line.settled = listOf(line.settled, text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
            line.text = line.settled
        } else {
            if (line.text == line.settled && line.settled.isNotEmpty() && !text.startsWith(" ")) line.text += " "
            line.text += text
        }
        render()
    }

    /** The assistant's latest words, for the orb's bubble; null once the user has spoken since. */
    fun caption(): String? = lines.lastOrNull()?.takeIf { !it.fromUser }?.text

    // --- surfaces ---------------------------------------------------------------------------------

    /** Called by [TurnActivity] as it becomes visible or hidden. */
    internal fun onFullViewVisible(visible: Boolean) {
        fullShown = visible
        if (visible) { orb.hide(); orbShown = false } else if (active) { typing = false; orbShown = orb.show(app) }
    }

    /** Shrink to the orb, revealing whatever is behind the full view. */
    fun shrink() {
        if (!OrbOverlay.permitted(app)) return
        touch(); deliberate = true
        TurnActivity.toBack()
    }

    /**
     * Get the full view out of the way, so that the app behind it is the one on the screen. BLOCKS the
     * calling thread; false if it can't shrink or there's no turn.
     */
    fun reveal(): Boolean {
        if (!active || (fullShown && !OrbOverlay.permitted(app))) return false
        if (!fullShown) { deliberate = true; return true } // already an orb; from here on the assistant is working in an app
        main.post { shrink() }
        repeat(REVEAL_TRIES) {
            Thread.sleep(REVEAL_STEP_MS)
            if (!fullShown) { Thread.sleep(REVEAL_STEP_MS * 3); return active } // the app behind needs a moment too
        }
        return false
    }

    /** Run [look] with the orb and its bubble out of the picture for a moment. Not on the main thread. */
    fun <T> withoutOrb(look: () -> T): T {
        main.post { orb.setSeen(false) }
        Thread.sleep(REVEAL_STEP_MS)
        try { return look() } finally { main.post { orb.setSeen(true) } }
    }

    /** Run [touch] with the orb and its bubble letting touches through to the app below. Not on the main thread. */
    fun letThrough(touch: () -> Unit) {
        main.post { orb.setTouchable(false) }
        Thread.sleep(REVEAL_STEP_MS)
        try { touch() } finally { main.post { orb.setTouchable(true) } }
    }

    /** App control was turned on or off, which changes how the orb is drawn. */
    fun redrawOrb() { main.post { if (orbShown) { orb.hide(); orbShown = orb.show(app) } } }

    fun expand() { touch(); TurnActivity.show(app) }

    fun touch() { lastInteractionMs = SystemClock.elapsedRealtime() }

    // --- opening apps -----------------------------------------------------------------------------

    fun isLocked(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /**
     * Show "Opening X…" with a countdown on the current surface. BLOCKS the calling (webhook) thread;
     * returns true to go ahead, false if cancelled, or null if no turn is on screen to ask on.
     */
    fun confirmOpen(title: String, detail: String, windowMs: Long): Boolean? {
        if (!active || !(fullShown || orbShown)) return null
        if (windowMs <= 0L) return true
        val latch = CountDownLatch(1)
        val go = AtomicBoolean(false)
        actionPending = true; touch()
        main.post {
            resolve(false) // a newer request replaces one still counting down
            val a = Action(title, detail, ((windowMs + 999) / 1000).toInt()) { go.set(it); latch.countDown() }
            action = a; actionPending = true
            render()
            tick(a)
        }
        // On a stuck main thread fall through to "not opened" rather than launching unannounced.
        runCatching { latch.await(windowMs + 3000, TimeUnit.MILLISECONDS) }
        return go.get()
    }

    /** Ask the user something on the current surface. BLOCKS the calling thread; only tapping [yes] in time counts as agreeing. */
    fun ask(title: String, detail: String, yes: String, waitMs: Long): Boolean {
        if (!active || !(fullShown || orbShown) || isLocked(app)) return false
        val latch = CountDownLatch(1)
        val agreed = AtomicBoolean(false)
        val a = Action(title, detail, null, yes) { agreed.set(it); latch.countDown() }
        actionPending = true; touch()
        main.post { resolve(false); action = a; actionPending = true; render() }
        // The conversation mustn't end for lack of speech while the question is open.
        val until = SystemClock.elapsedRealtime() + waitMs
        while (active && SystemClock.elapsedRealtime() < until && !latch.await(1, TimeUnit.SECONDS)) touch()
        main.post { if (action === a) resolve(false) }
        return agreed.get() && active
    }

    private fun tick(a: Action) {
        main.postDelayed({
            if (action !== a) return@postDelayed
            val left = (a.seconds ?: return@postDelayed) - 1
            if (left <= 0) resolve(true) else { a.seconds = left; render(); tick(a) }
        }, 1000)
    }

    /** Offer to run [launch] once the user unlocks. False if there's no full view to offer it on. */
    fun offerAfterUnlock(title: String, detail: String, launch: () -> Unit): Boolean {
        if (!active || !fullShown) return false
        actionPending = true; touch()
        main.post {
            resolve(false)
            action = Action(title, detail, null) { go -> if (go) launch() }
            actionPending = true
            render()
        }
        return true
    }

    /** Settle the pending action, if any (main thread): Open/Cancel tapped, timed out, or turn over. */
    fun resolve(go: Boolean) {
        val a = action ?: return
        action = null; actionPending = false
        touch()
        a.onResult(go)
        render()
    }

    /** An app was launched from the turn: remember it and get out of its way. */
    fun onOpened(label: String, intent: Intent) {
        if (!active) return
        touch(); deliberate = true
        main.post { opened = Opened(label, intent); TurnActivity.toBack(); render() }
    }

    fun reopen() {
        val o = opened ?: return
        touch(); deliberate = true
        runCatching { app.startActivity(o.intent) }
            .onSuccess { TurnActivity.toBack() }
            .onFailure { Log.w(TAG, "reopen failed: ${it.message}") }
    }

    /** The connection to the tools server came or went; the badge shows it. */
    fun linkChanged() { if (active) refresh() }

    private fun refresh() { main.post { render() } }

    private fun render() {
        TurnActivity.render()
        orb.render()
    }

    private const val LEVEL_GAIN = 6f
    private const val SHOW_CHECK_MS = 600L
    private const val SHOW_RETRY_MS = 300L
    private const val REVEAL_STEP_MS = 100L
    private const val REVEAL_TRIES = 20
}
