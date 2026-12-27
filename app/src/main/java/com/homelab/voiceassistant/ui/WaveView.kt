package com.homelab.voiceassistant.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.min
import kotlin.math.sin

/**
 * The full view's waveform: three overlaid sines driven by live audio in either direction. The
 * louder the audio, the taller, tighter and faster the waves; near silence they flatten and drift.
 */
class WaveView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    private val density = resources.displayMetrics.density
    private var level = 0f
    private var phase = 0f
    private var last = 0L

    override fun onDraw(canvas: Canvas) {
        val animate = ValueAnimator.areAnimatorsEnabled()
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0f else min(0.05f, (now - last) / 1000f)
        last = now
        val mode = TurnUi.mode
        val target = if (mode == TurnUi.Mode.THINK) 0.05f else TurnUi.level
        // Rise quickly, fall more gently, so syllables read as pulses instead of flicker.
        level += (target - level) * min(1f, dt * if (target > level) 18f else 7f)
        if (animate) phase += dt * (1.5f + 13f * level)

        wave(canvas, mode.color, 90, 1.5f, 0.42f, 1.7f, 1.3f)
        wave(canvas, mode.color, 140, 2f, 0.62f, 0.7f, -0.7f)
        wave(canvas, mode.color, 255, 3f, 0.82f, 1f, 1f)
        if (animate) postInvalidateOnAnimation() else postInvalidateDelayed(100)
    }

    private fun wave(c: Canvas, color: Int, alpha: Int, stroke: Float, amp: Float, tight: Float, speed: Float) {
        val mid = width / 2f
        val cy = height / 2f
        val h = cy * amp * (0.1f + 0.9f * level)
        // Pivot on the centre so changing the wavelength squeezes the wave instead of sliding it.
        val f = (0.022f + 0.05f * level) * tight / density
        path.rewind()
        var x = 0f
        while (x <= width) {
            val d = (x - mid) / mid
            val envelope = (1f - d * d).let { it * it } // taper to nothing at both edges
            val y = cy + h * envelope * sin((x - mid) * f + phase * speed)
            if (x == 0f) path.moveTo(x, y) else path.lineTo(x, y)
            x += 2f * density
        }
        paint.color = ColorUtils.setAlphaComponent(color, alpha)
        paint.strokeWidth = stroke * density
        c.drawPath(path, paint)
    }
}
