package com.homelab.voiceassistant.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.CountDownTimer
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A brief "about to do X — ✕ Cancel" countdown overlay for destructive device actions (place a
 * call, send an SMS). Lets the server skip a verbal confirmation round trip: the action fires
 * immediately, but the user gets a few seconds to cancel by hand.
 *
 * [await] BLOCKS the calling (webhook worker) thread until the user cancels or the window elapses,
 * then returns true to proceed / false if cancelled. If overlays aren't permitted or the window is
 * non-positive, it returns true immediately (no gate), so the feature degrades to dial-immediately.
 */
object ActionConfirm {
    private const val TAG = "ActionConfirm"
    private val main = Handler(Looper.getMainLooper())

    fun await(context: Context, message: String, windowMs: Long): Boolean {
        val app = context.applicationContext
        if (windowMs <= 0L || !Settings.canDrawOverlays(app)) return true // no gate — proceed

        val latch = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val rootRef = arrayOfNulls<View>(1)
        val wm = app.getSystemService(WindowManager::class.java)
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, app.resources.displayMetrics).toInt() }

        main.post {
            val scrim = FrameLayout(app).apply {
                setBackgroundColor(0xB3000000.toInt())
                isClickable = true
            }
            val card = LinearLayout(app).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(24f), dp(20f), dp(24f), dp(20f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(20f).toFloat(); setColor(0xF21A2233.toInt()); setStroke(dp(1f), 0x33FFFFFF)
                }
            }
            val msg = TextView(app).apply {
                text = message
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); gravity = Gravity.CENTER
            }
            val count = TextView(app).apply {
                setTextColor(0xFFB8C2D0.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); gravity = Gravity.CENTER
            }
            val cancel = Button(app).apply {
                text = "✕  Cancel"
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                background = GradientDrawable().apply { cornerRadius = dp(24f).toFloat(); setColor(0xFFE5484D.toInt()) }
                setPadding(dp(28f), dp(10f), dp(28f), dp(10f))
            }
            card.addView(msg, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            card.addView(count, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
            card.addView(cancel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16f) })
            scrim.addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

            val timer = object : CountDownTimer(windowMs, 200) {
                override fun onTick(msLeft: Long) { count.text = "proceeding in ${(msLeft / 1000) + 1}s" }
                override fun onFinish() { latch.countDown() }
            }
            cancel.setOnClickListener {
                cancelled.set(true); timer.cancel(); latch.countDown()
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            )
            val ok = runCatching { wm.addView(scrim, params) }.isSuccess
            if (ok) { rootRef[0] = scrim; timer.start() } else latch.countDown() // can't show -> proceed
        }

        runCatching { latch.await(windowMs + 1500, TimeUnit.MILLISECONDS) }
        main.post { rootRef[0]?.let { runCatching { wm.removeView(it) } } }
        if (cancelled.get()) Log.i(TAG, "action cancelled by user: $message")
        return !cancelled.get()
    }
}
