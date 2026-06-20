package com.homelab.voiceassistant.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full-screen, modal turn-status indicator drawn over whatever app is in front. A dimmed scrim
 * makes it obvious the assistant is active; a centered card shows a waveform (green = hearing you,
 * blue = speaking) and a large **Stop** button so a turn — including a false wake — can always be
 * cancelled by hand. The scrim blocks touches to the app behind so the Stop button is unmissable.
 *
 * Uses TYPE_APPLICATION_OVERLAY (needs "Display over other apps"); if not granted the overlay is
 * skipped and the turn still works. All window ops run on the main thread; audio callbacks (IO
 * threads) may call [level]/[listening]/[speaking] freely.
 */
object TurnOverlay {
    private const val TAG = "TurnOverlay"

    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var root: View? = null
    private var wave: WaveformView? = null
    private var label: TextView? = null

    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** Show the overlay for a turn. [onCancel] is invoked on the main thread when Stop is tapped. */
    fun show(context: Context, onCancel: () -> Unit) = main.post {
        if (root != null) return@post
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            Log.w(TAG, "overlay permission not granted — skipping turn visualization")
            return@post
        }
        val manager = app.getSystemService(WindowManager::class.java)
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, app.resources.displayMetrics).toInt() }

        // Scrim: full-screen translucent backdrop that also consumes stray touches.
        val scrim = FrameLayout(app).apply {
            setBackgroundColor(0xB3000000.toInt()) // ~70% black
            isClickable = true                      // swallow taps outside the card
        }

        // Card: rounded dark panel holding the status, waveform, and Stop button.
        val card = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24f), dp(20f), dp(24f), dp(20f))
            background = GradientDrawable().apply {
                cornerRadius = dp(20f).toFloat()
                setColor(0xF21A2233.toInt())
                setStroke(dp(1f), 0x33FFFFFF)
            }
        }
        val statusView = TextView(app).apply {
            text = "Connecting…"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
        }
        val waveView = WaveformView(app).apply { setConnecting() }
        val stop = Button(app).apply {
            text = "■  Stop"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = GradientDrawable().apply {
                cornerRadius = dp(24f).toFloat()
                setColor(0xFFE5484D.toInt()) // red — unambiguous cancel
            }
            setPadding(dp(28f), dp(10f), dp(28f), dp(10f))
            setOnClickListener { runCatching { onCancel() } }
        }

        card.addView(statusView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(waveView, LinearLayout.LayoutParams(dp(220f), dp(56f)).apply { topMargin = dp(14f) })
        card.addView(stop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18f) })
        scrim.addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Touchable (Stop button) but not focusable, so hardware Back/Home still escape.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { manager.addView(scrim, params) }
            .onSuccess { wm = manager; root = scrim; wave = waveView; label = statusView }
            .onFailure { Log.e(TAG, "addView failed: ${it.message}") }
    }

    fun listening() = main.post { wave?.setListening(); label?.text = "Listening…" }
    fun speaking() = main.post { wave?.setSpeaking(); label?.text = "Speaking…" }

    /** Latest normalized audio level (0..1) for the active stream. */
    fun level(rms: Float) {
        wave?.setLevel(rms) // thread-safe (volatile in the view); no thread hop needed
    }

    fun hide() = main.post {
        val v = root ?: return@post
        runCatching { wm?.removeView(v) }
        root = null; wave = null; label = null; wm = null
    }
}
