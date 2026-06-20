package com.homelab.voiceassistant.ui

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager

/**
 * A floating turn-status indicator drawn over whatever app is in front, so the user has a
 * hands-free visual cue of what the assistant is doing during a wake-word or assist turn:
 * a green waveform while it hears them, blue while it speaks back.
 *
 * Uses TYPE_APPLICATION_OVERLAY, which needs the "Display over other apps" grant
 * (`Settings.canDrawOverlays`). If that isn't granted the overlay is silently skipped — the
 * turn still works, just without the visual. The grant is part of Phase 6 onboarding.
 *
 * All window operations are marshalled to the main thread; audio callbacks (which arrive on IO
 * threads) can call [level]/[listening]/[speaking] freely.
 */
object TurnOverlay {
    private const val TAG = "TurnOverlay"

    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var view: WaveformView? = null

    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun show(context: Context) = main.post {
        if (view != null) return@post
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            Log.w(TAG, "overlay permission not granted — skipping turn visualization")
            return@post
        }
        val manager = app.getSystemService(WindowManager::class.java)
        val v = WaveformView(app).apply { setConnecting() }
        val dp = app.resources.displayMetrics.density
        val params = WindowManager.LayoutParams(
            (200 * dp).toInt(),
            (56 * dp).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (120 * dp).toInt()
        }
        runCatching { manager.addView(v, params) }
            .onSuccess { wm = manager; view = v }
            .onFailure { Log.e(TAG, "addView failed: ${it.message}") }
    }

    fun listening() = main.post { view?.setListening() }
    fun speaking() = main.post { view?.setSpeaking() }

    /** Latest normalized audio level (0..1) for the active stream. */
    fun level(rms: Float) {
        view?.setLevel(rms) // thread-safe (volatile in the view); no need to hop threads
    }

    fun hide() = main.post {
        val v = view ?: return@post
        runCatching { wm?.removeView(v) }
        view = null
        wm = null
    }
}
