package com.homelab.voiceassistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/**
 * A small animated bar waveform for the turn-status overlay. The bars rise and fall with the
 * live audio level and shimmer with a travelling sine so there's motion even during silence.
 *
 * Colour signals the turn phase: green while the user is being heard, blue while the assistant
 * speaks, dim grey while connecting. Self-animating via [postInvalidateOnAnimation].
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val bars = 9
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = 0xE60B1120.toInt() // translucent dark pill
    }
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private val arcRect = RectF()

    @Volatile private var barColor = COLOR_CONNECTING
    @Volatile private var thinking = false
    @Volatile private var targetAmp = 0f
    private var amp = 0f

    /** Push the latest normalized audio level (0..1). Gained + clamped for visible motion. */
    fun setLevel(level: Float) {
        val v = (level * LEVEL_GAIN).coerceIn(0f, 1f)
        if (v > targetAmp) targetAmp = v // attack fast; onDraw handles the decay
    }

    fun setListening() { barColor = COLOR_LISTEN; thinking = false }
    fun setSpeaking() { barColor = COLOR_SPEAK; thinking = false }
    fun setConnecting() { barColor = COLOR_CONNECTING; thinking = false }
    /** Waiting on the agent: swap the bars for a spinning arc until the reply starts. */
    fun setThinking() { barColor = COLOR_THINK; thinking = true }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pill = h * 0.5f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, pill, pill, bgPaint)

        if (thinking) {
            drawSpinner(canvas, w, h)
            postInvalidateOnAnimation()
            return
        }

        // Smooth the amplitude toward target, then let target decay so bars settle when quiet.
        amp += (targetAmp - amp) * 0.35f
        targetAmp *= 0.90f

        barPaint.color = barColor
        val padding = h * 0.28f
        val usableH = h - padding * 2
        val slot = w / (bars + 1)
        val barW = slot * 0.5f
        val t = SystemClock.uptimeMillis() / 1000f

        for (i in 0 until bars) {
            // Travelling wave gives life during silence; amplitude scales the dynamic range.
            val wave = 0.5f + 0.5f * abs(sin(t * 3.2f + i * 0.7f))
            val frac = (0.18f + (0.82f * amp) * wave).coerceIn(0.08f, 1f)
            val barH = usableH * frac
            val cx = slot * (i + 1)
            val top = padding + (usableH - barH) / 2f
            rect.set(cx - barW / 2, top, cx + barW / 2, top + barH)
            canvas.drawRoundRect(rect, barW / 2, barW / 2, barPaint)
        }
        postInvalidateOnAnimation()
    }

    /** A rotating 270° arc on a faint track — the "thinking / waiting on the agent" indicator. */
    private fun drawSpinner(canvas: Canvas, w: Float, h: Float) {
        val cx = w / 2f
        val cy = h / 2f
        val radius = h * 0.30f
        val stroke = (h * 0.10f).coerceAtLeast(3f)
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        spinnerPaint.strokeWidth = stroke
        // Faint full track, then the bright sweeping arc rotating with time.
        spinnerPaint.color = (barColor and 0x00FFFFFF) or 0x33000000 // ~20% alpha track
        canvas.drawArc(arcRect, 0f, 360f, false, spinnerPaint)
        spinnerPaint.color = barColor
        val start = (SystemClock.uptimeMillis() / 3L % 360L).toFloat()
        canvas.drawArc(arcRect, start, 270f, false, spinnerPaint)
    }

    companion object {
        private val COLOR_LISTEN = Color.parseColor("#34E7C0")     // green — hearing the user
        private val COLOR_SPEAK = Color.parseColor("#4DA6FF")      // blue — assistant speaking
        private val COLOR_CONNECTING = Color.parseColor("#5A6B82") // grey — connecting
        private val COLOR_THINK = Color.parseColor("#FFB454")      // amber — waiting on the agent
        private const val LEVEL_GAIN = 6f
    }
}
