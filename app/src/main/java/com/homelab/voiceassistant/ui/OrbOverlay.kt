package com.homelab.voiceassistant.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.homelab.voiceassistant.realtime.ConversationController
import com.homelab.voiceassistant.tools.ScreenControl
import kotlin.math.hypot

/**
 * The turn as a small floating orb over whatever app is in use, plus a bubble with the assistant's
 * latest words. Only the orb and bubble take touches; the app beneath stays fully usable. Tap to
 * expand, hold to end the conversation, drag to move. Main thread only.
 */
internal class OrbOverlay {
    private var wm: WindowManager? = null
    private var type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private var orb: OrbView? = null
    private var bubble: LinearLayout? = null
    private lateinit var orbParams: WindowManager.LayoutParams
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var caption: TextView
    private lateinit var scroll: ScrollView
    private lateinit var buttons: View
    private lateinit var go: TextView

    /** Add the orb; returns whether it is showing (needs "Display over other apps"). */
    fun show(context: Context): Boolean {
        if (orb != null) return true
        if (!permitted(context)) return false
        // Some apps hide what others draw over them. Where the assistant may tap, the orb has to stay, to stop it with.
        val control = ScreenControl.service
        type = if (control != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val manager = (control ?: context).getSystemService(WindowManager::class.java) ?: return false
        // Android keeps an ordinary overlay above the navigation bar, but not this one.
        val bar = if (control == null) 0 else manager.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        val view = OrbView(context, ring = true).apply {
            setOnClickListener { TurnUi.expand() }
            setOnLongClickListener { ConversationController.endTurn(); true }
        }
        enableDrag(view)
        orbParams = params(context.dp(ORB_DP), context.dp(ORB_DP), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { y = context.dp(24) + bar }
        val b = buildBubble(context)
        bubbleParams = params(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        val added = runCatching {
            manager.addView(b, bubbleParams)
            bubble = b
            manager.addView(view, orbParams)
        }
        wm = manager
        if (added.isFailure) {
            Log.e(TAG, "addView failed: ${added.exceptionOrNull()?.message}")
            hide()
            return false
        }
        orb = view
        placeBubble()
        render()
        return true
    }

    fun hide() {
        listOfNotNull(orb, bubble).forEach { v -> runCatching { wm?.removeView(v) } }
        orb = null; bubble = null; wm = null
    }

    fun setSeen(seen: Boolean) { listOfNotNull(orb, bubble).forEach { it.alpha = if (seen) 1f else 0f } }

    fun setTouchable(on: Boolean) {
        for ((view, params) in listOf(orb to (if (orb != null) orbParams else null), bubble to (if (bubble != null) bubbleParams else null))) {
            if (view == null || params == null) continue
            val through = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            params.flags = if (on) params.flags and through.inv() else params.flags or through
            runCatching { wm?.updateViewLayout(view, params) }
        }
    }

    fun render() {
        val o = orb ?: return
        val b = bubble ?: return
        o.contentDescription = "Assistant, ${TurnUi.mode.label.lowercase()}. Tap to expand, hold to end."
        val a = TurnUi.action
        buttons.visibility = if (a != null) View.VISIBLE else View.GONE
        go.text = a?.yes ?: "Open now"
        val text = when {
            a != null -> "${a.title}\n${a.detail}" + (a.seconds?.let { "\nin $it s" } ?: "")
            else -> TurnUi.caption()
        }
        b.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        if (text != null && caption.text.toString() != text) {
            caption.text = text
            scroll.post { if (a == null) scroll.fullScroll(View.FOCUS_DOWN) else scroll.scrollTo(0, 0) }
        }
    }

    private fun buildBubble(context: Context): LinearLayout {
        val maxH = (context.resources.displayMetrics.heightPixels * 0.35f).toInt()
        caption = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 15f
            maxWidth = context.dp(280)
            setOnClickListener { TurnUi.expand() }
        }
        // Full reply text; a long one scrolls inside the bubble instead of covering the app.
        scroll = object : ScrollView(context) {
            override fun onMeasure(w: Int, h: Int) =
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
        }.apply { addView(caption); isVerticalScrollBarEnabled = false }
        buttons = LinearLayout(context).apply {
            setPadding(0, context.dp(10), 0, 0)
            addView(pillButton(context, "Cancel", 0xFF33405C.toInt(), Color.WHITE) { TurnUi.resolve(false) })
            go = pillButton(context, "Open now", 0xFF1760B8.toInt(), Color.WHITE) { TurnUi.resolve(true) }
            addView(go,
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = context.dp(8) })
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(11), context.dp(16), context.dp(11))
            background = GradientDrawable().apply { cornerRadius = context.dp(18).toFloat(); setColor(0xED0A1020.toInt()) }
            addView(scroll); addView(buttons)
        }
    }

    @SuppressLint("ClickableViewAccessibility") // taps and holds still go through the view's own click handling
    private fun enableDrag(view: View) {
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = orbParams.x; startY = orbParams.y; dragging = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop) { dragging = true; v.cancelLongPress(); v.isPressed = false; TurnUi.touch() }
                    if (dragging) {
                        val screen = wm?.currentWindowMetrics?.bounds
                        if (screen != null) {
                            val halfX = (screen.width() - v.width) / 2
                            orbParams.x = (startX + dx.toInt()).coerceIn(-halfX, halfX)
                            orbParams.y = (startY - dy.toInt()).coerceIn(0, (screen.height() * 0.8f).toInt())
                            runCatching { wm?.updateViewLayout(v, orbParams) }
                            placeBubble()
                        }
                    }
                    dragging
                }
                else -> dragging
            }
        }
    }

    /** Keep the bubble just above the orb, or below it when the orb is in the upper part of the screen. */
    private fun placeBubble() {
        val b = bubble ?: return
        val size = orbParams.height
        val gap = b.context.dp(10)
        val screenH = b.resources.displayMetrics.heightPixels
        val above = orbParams.y < screenH / 2
        bubbleParams.gravity = (if (above) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
        bubbleParams.y = if (above) orbParams.y + size + gap else (screenH - orbParams.y + gap)
        runCatching { wm?.updateViewLayout(b, bubbleParams) }
    }

    private fun params(w: Int, h: Int, g: Int) = WindowManager.LayoutParams(
        w, h, type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
    ).apply { gravity = g }

    companion object {
        private const val TAG = "OrbOverlay"
        private const val ORB_DP = 70
        fun permitted(context: Context): Boolean = Settings.canDrawOverlays(context)
    }
}
