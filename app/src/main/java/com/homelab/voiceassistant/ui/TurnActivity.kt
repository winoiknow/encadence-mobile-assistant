package com.homelab.voiceassistant.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.realtime.ConversationController

/**
 * The full view of a turn, for both the wake word and the assist gesture: live waveform, the
 * conversation text, a card when an app is about to open, and Stop. When it leaves the foreground
 * (shrunk, Home, or another app opened) [TurnUi] swaps in the floating orb; tapping that returns here.
 *
 * Shows over the lock screen and lights the display, with the conversation text hidden while locked.
 * Launchable from the background because the app holds SYSTEM_ALERT_WINDOW.
 */
class TurnActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var badge: TextView
    private lateinit var greeting: TextView
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private lateinit var card: LinearLayout
    private lateinit var cardTitle: TextView
    private lateinit var cardCount: TextView
    private lateinit var cardDetail: TextView
    private lateinit var cardOpen: Button
    private lateinit var reopen: Button
    private lateinit var status: TextView
    private lateinit var shrink: View
    private lateinit var keyboard: View
    private lateinit var voiceRow: View
    private lateinit var typeRow: View
    private lateinit var input: EditText
    private val bubbles = ArrayList<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Android 15 and later always do this. Without it, build() never gets the insets it makes its margins from.
        window.setDecorFitsSystemWindows(false)
        setContentView(build())
        instance = this
        if (!TurnUi.active) finish() // turn ended before we appeared, or the process was recreated
    }

    override fun onStart() { super.onStart(); if (TurnUi.active) { TurnUi.onFullViewVisible(true); update() } }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) TurnUi.onFullViewVisible(false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); update() } // lock state may have changed

    override fun onDestroy() { super.onDestroy(); if (instance === this) instance = null }

    @Deprecated("Back shrinks to the orb, or ends the turn when there can't be one")
    override fun onBackPressed() {
        if (TurnUi.typing) showTyping(false) else if (canShrink()) TurnUi.shrink() else ConversationController.endTurn()
    }

    private fun canShrink() = OrbOverlay.permitted(this) && !TurnUi.isLocked(this)

    private fun update() {
        val locked = TurnUi.isLocked(this)
        val mode = TurnUi.mode
        shrink.visibility = if (canShrink()) View.VISIBLE else View.INVISIBLE
        val typing = TurnUi.typing && !locked
        val paused = typing && mode == TurnUi.Mode.LISTEN
        status.text = if (paused) "Mic paused while you type" else mode.label
        status.setTextColor(if (paused) 0xFFC3CEE3.toInt() else mode.color)
        keyboard.visibility = if (locked) View.INVISIBLE else View.VISIBLE
        voiceRow.visibility = if (typing) View.GONE else View.VISIBLE
        typeRow.visibility = if (typing) View.VISIBLE else View.GONE

        val protection = Protection.summary(this).overall
        badge.text = protection.label
        badge.setTextColor(protection.color)
        badge.compoundDrawablesRelative[0]?.setTint(protection.color)

        val lines = TurnUi.lines
        greeting.text = if (locked && lines.isNotEmpty()) "Conversation text is hidden while locked" else "How can I help?"
        greeting.textSize = if (locked && lines.isNotEmpty()) 17f else 34f
        greeting.visibility = if (locked || lines.isEmpty()) View.VISIBLE else View.GONE
        scroll.visibility = if (locked || lines.isEmpty()) View.GONE else View.VISIBLE
        if (locked) { list.removeAllViews(); bubbles.clear() } else syncBubbles(lines)

        val a = TurnUi.action
        card.visibility = if (a != null) View.VISIBLE else View.GONE
        if (a != null) {
            cardTitle.text = a.title
            // The destination is personal too, so keep it off the lock screen.
            cardDetail.text = if (locked) "Unlock your phone to open it" else a.detail
            cardCount.text = a.seconds?.let { "in $it s" } ?: ""
            cardOpen.text = a.yes ?: if (a.seconds == null) "Unlock" else "Open now"
        }
        val o = TurnUi.opened
        reopen.visibility = if (o != null && a == null && !locked) View.VISIBLE else View.GONE
        if (o != null) reopen.text = "Back to ${o.label}"
    }

    private fun syncBubbles(lines: List<TurnUi.Line>) {
        // A late user transcript is inserted mid-list, so rebuild on any change in count.
        if (bubbles.size != lines.size) {
            list.removeAllViews(); bubbles.clear()
            for (l in lines) {
                val v = TextView(this).apply {
                    setTextColor(INK); textSize = 16f; maxWidth = dp(290)
                    setPadding(dp(16), dp(11), dp(16), dp(11))
                    background = round(20, if (l.fromUser) 0xFF17553F.toInt() else 0xFF1B2846.toInt())
                }
                list.addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    gravity = if (l.fromUser) Gravity.END else Gravity.START; topMargin = dp(10)
                })
                bubbles.add(v)
            }
        }
        var changed = false
        lines.forEachIndexed { i, l -> if (bubbles[i].text.toString() != l.text) { bubbles[i].text = l.text; changed = true } }
        if (changed) scroll.post { scroll.scrollTo(0, list.height) } // not fullScroll: it steals focus from the text box
    }

    private fun onOpenTapped() {
        if (TurnUi.action?.run { seconds != null || yes != null } == true) { TurnUi.resolve(true); return }
        TurnUi.touch()
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { TurnUi.resolve(true); update() }
            override fun onDismissError() { Log.w(TAG, "keyguard dismiss failed") }
        })
    }

    private fun explainProtection() {
        TurnUi.touch()
        val s = Protection.summary(this)
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(s.overall.label).setMessage(s.detail).setPositiveButton("OK", null).show()
    }

    private fun showTyping(on: Boolean) {
        TurnUi.setTyping(on)
        update()
        if (on) input.requestFocus()
        val ime = WindowInsets.Type.ime()
        window.insetsController?.let { if (on) input.post { it.show(ime) } else it.hide(ime) }
    }

    private fun send() {
        val message = input.text.toString()
        if (message.isBlank()) return
        input.text.clear()
        ConversationController.sendTyped(applicationContext, message)
    }

    // --- layout -----------------------------------------------------------------------------------

    private fun build(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(GROUND) }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(b.left + dp(16), b.top + dp(8), b.right + dp(16), b.bottom + dp(20))
            insets
        }

        title = text(18f, INK, "Assistant", true)
        shrink = iconButton(R.drawable.ic_shrink, 0xFF16203A.toInt(), "Shrink to orb") { TurnUi.shrink() }
        root.addView(FrameLayout(this).apply {
            addView(shrink, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START))
            addView(title, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
        badge = text(13f, INK, "", true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesRelativeWithIntrinsicBounds(getDrawable(R.drawable.ic_lock)?.mutate(), null, null, null)
            setOnClickListener { explainProtection() }
        }
        root.addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
        root.addView(WaveView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(104)))

        greeting = text(34f, INK, "How can I help?", true).apply { gravity = Gravity.CENTER }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM }
        scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; defaultFocusHighlightEnabled = false; addView(list) }
        root.addView(FrameLayout(this).apply {
            addView(greeting, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
            addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        cardTitle = text(18f, DARK, "", true)
        cardCount = text(16f, DARK, "", true)
        cardDetail = text(16f, 0xFF46516A.toInt(), "").apply { maxLines = 3 }
        cardOpen = pillButton(this, "Open now", 0xFF1760B8.toInt(), Color.WHITE) { onOpenTapped() }
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(22, INK)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(LinearLayout(context).apply {
                addView(cardTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(cardCount)
            })
            addView(cardDetail)
            addView(LinearLayout(context).apply {
                addView(pillButton(context, "Cancel", 0xFFDBE1EC.toInt(), DARK) { TurnUi.resolve(false) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(cardOpen, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })
        }
        reopen = pillButton(this, "", 0xFF16203A.toInt(), INK) { TurnUi.reopen() }
        for (v in listOf(card, reopen)) root.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })

        status = text(18f, INK, "", true).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        root.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        voiceRow = FrameLayout(this).apply {
            keyboard = iconButton(R.drawable.ic_keyboard, 0xFF16203A.toInt(), "Type instead") { showTyping(true) }
            addView(keyboard, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(12) })
            addView(OrbView(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, FrameLayout.LayoutParams(dp(128), dp(128), Gravity.CENTER))
            addView(iconButton(R.drawable.ic_stop, 0xFFC93440.toInt(), "Stop") { ConversationController.endTurn() },
                FrameLayout.LayoutParams(dp(56), dp(56), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(12) })
        }
        root.addView(voiceRow, LinearLayout.LayoutParams(MATCH_PARENT, dp(134)))

        input = EditText(this).apply {
            id = View.generateViewId()
            nextFocusDownId = id // Enter would otherwise move focus away after sending
            hint = "Type a message"
            setTextColor(INK); setHintTextColor(0xFFAAB6CC.toInt()); textSize = 16f
            background = round(26, 0xFF1B2846.toInt())
            setPadding(dp(18), dp(12), dp(18), dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, action, event ->
                // The keyboard's send key, or Enter on a physical keyboard (consume its key-up too).
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER
                if (action == EditorInfo.IME_ACTION_SEND || (enter && event?.action == KeyEvent.ACTION_DOWN)) send()
                action == EditorInfo.IME_ACTION_SEND || enter
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = TurnUi.touch()
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        typeRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(pillButton(context, "Send", INK, DARK) { send() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
            })
            addView(pillButton(context, "Back to voice", Color.TRANSPARENT, INK) { showTyping(false) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        root.addView(typeRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        return root
    }

    private fun text(size: Float, color: Int, value: String, strong: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun round(radius: Int, color: Int) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(color) }

    private fun iconButton(icon: Int, bg: Int, description: String, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        contentDescription = description
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), round(28, bg), null)
        setOnClickListener { onClick() }
    }

    companion object {
        private const val TAG = "TurnActivity"
        private const val INK = 0xFFF3F6FC.toInt()
        private const val DARK = 0xFF0A1020.toInt()
        private const val GROUND = 0xFF070B16.toInt()
        private var instance: TurnActivity? = null // main thread only

        fun show(context: Context) {
            val i = Intent(context, TurnActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { context.startActivity(i) }
                .onFailure { Log.e(TAG, "startActivity failed: ${it.message}") }
        }

        internal fun render() { instance?.takeIf { !it.isFinishing }?.update() }
        internal fun toBack() { instance?.moveTaskToBack(true) }
        internal fun dismiss() { instance?.finish() }
    }
}
