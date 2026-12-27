package com.homelab.voiceassistant.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The assistant's orb. Each state has its own colour, motion and icon, so colour is never the only
 * cue: listening ripples (mic), thinking circles (dots), speaking swells with the voice (bars).
 * With [ring] set it also draws the backing disc and the quiet-time ring used by the floating orb.
 */
class OrbView(context: Context, private val ring: Boolean = false) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val box = RectF()
    private var shaderFor: TurnUi.Mode? = null
    private var shader: Shader? = null
    private var level = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { shaderFor = null }

    override fun onDraw(canvas: Canvas) {
        val animate = ValueAnimator.areAnimatorsEnabled()
        val t = if (animate) SystemClock.uptimeMillis() / 1000f else 0f
        val mode = TurnUi.mode
        val cx = width / 2f
        val cy = height / 2f
        val outer = min(cx, cy)
        level += (TurnUi.level - level) * 0.25f

        if (ring) {
            fill.shader = null
            fill.color = 0xD1070B16.toInt()
            canvas.drawCircle(cx, cy, outer, fill)
        }
        val r = if (ring) outer * 0.86f else outer // room the animation may use
        val core = r * 0.72f

        when (mode) {
            TurnUi.Mode.LISTEN -> for (i in 0..1) {
                val p = if (animate) (t / 1.8f + i * 0.5f) % 1f else 0.4f + i * 0.4f
                line.color = ColorUtils.setAlphaComponent(mode.color, ((1f - p) * 190).toInt())
                line.strokeWidth = r * 0.03f
                canvas.drawCircle(cx, cy, core + (r * 0.97f - core) * p, line)
            }
            TurnUi.Mode.THINK -> {
                val a = r * 0.9f
                box.set(cx - a, cy - a, cx + a, cy + a)
                line.strokeWidth = r * 0.07f
                line.color = ColorUtils.setAlphaComponent(mode.color, 50)
                canvas.drawCircle(cx, cy, a, line)
                line.color = mode.color
                canvas.drawArc(box, t * 280f % 360f, 100f, false, line)
            }
            TurnUi.Mode.SPEAK -> {
                fill.shader = null
                fill.color = ColorUtils.setAlphaComponent(mode.color, 75)
                canvas.drawCircle(cx, cy, core + (r - core) * (0.25f + 0.75f * level), fill)
            }
        }

        if (shaderFor != mode) {
            shader = RadialGradient(
                cx - core * 0.3f, cy - core * 0.45f, core * 1.6f,
                intArrayOf(
                    ColorUtils.blendARGB(mode.color, 0xFFFFFFFF.toInt(), 0.65f), mode.color,
                    ColorUtils.blendARGB(mode.color, 0xFF000000.toInt(), 0.5f),
                ),
                floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP,
            )
            shaderFor = mode
        }
        fill.shader = shader
        canvas.drawCircle(cx, cy, core, fill)
        fill.shader = null
        drawIcon(canvas, mode, cx, cy, core * 0.5f, t)

        if (ring) TurnUi.quietLeft?.let { left ->
            val w = outer * 0.075f
            val a = outer - w
            box.set(cx - a, cy - a, cx + a, cy + a)
            line.color = 0xFFFFFFFF.toInt()
            line.strokeWidth = w
            canvas.drawArc(box, -90f, 360f * left, false, line)
        }
        if (animate) postInvalidateOnAnimation() else postInvalidateDelayed(200)
    }

    /** Icon in a box of half-size [s], in near-black for contrast against every state colour. */
    private fun drawIcon(c: Canvas, mode: TurnUi.Mode, cx: Float, cy: Float, s: Float, t: Float) {
        fill.color = INK; line.color = INK
        when (mode) {
            TurnUi.Mode.LISTEN -> {
                line.strokeWidth = s * 0.17f
                box.set(cx - s * 0.28f, cy - s * 0.85f, cx + s * 0.28f, cy + s * 0.2f)
                c.drawRoundRect(box, s * 0.28f, s * 0.28f, fill)
                box.set(cx - s * 0.6f, cy - s * 0.7f, cx + s * 0.6f, cy + s * 0.5f)
                c.drawArc(box, 0f, 180f, false, line)
                c.drawLine(cx, cy + s * 0.5f, cx, cy + s * 0.85f, line)
            }
            TurnUi.Mode.THINK -> for (i in -1..1) c.drawCircle(cx + i * s * 0.6f, cy, s * 0.2f, fill)
            TurnUi.Mode.SPEAK -> {
                line.strokeWidth = s * 0.22f
                for (i in 0..3) {
                    val h = s * (0.25f + (0.2f + 0.5f * level) * (0.6f + 0.4f * sin(t * 11f + i * 0.65f * PI.toFloat())))
                    val x = cx + (i - 1.5f) * s * 0.46f
                    c.drawLine(x, cy - h, x, cy + h, line)
                }
            }
        }
    }

    private companion object { const val INK = 0xFF07111F.toInt() }
}
