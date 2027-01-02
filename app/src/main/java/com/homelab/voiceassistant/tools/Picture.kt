package com.homelab.voiceassistant.tools

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.util.Base64
import android.view.Display
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Pictures of the screen for autopilot, the model at home that does whole tasks. They are never stored. */
internal object Picture {
    /** As in the comparison of the models: about 1008 x 2240. More is slower and no better. */
    private const val MAX_PIXELS = 1008 * 2240
    private const val QUALITY = 85
    private const val WAIT_MS = 2000L
    private const val TRIES = 3
    /** Android allows about three a second. */
    private const val PAUSE_MS = 400L

    /** BLOCKS. Null if Android doesn't give one. Apps that forbid screenshots are black in it. */
    fun take(service: AccessibilityService): Bitmap? {
        repeat(TRIES) {
            val done = CountDownLatch(1)
            var picture: Bitmap? = null
            service.takeScreenshot(Display.DEFAULT_DISPLAY, Runnable::run, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    picture = result.hardwareBuffer.use { Bitmap.wrapHardwareBuffer(it, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, true) }
                    done.countDown()
                }
                override fun onFailure(error: Int) { done.countDown() }
            })
            done.await(WAIT_MS, TimeUnit.MILLISECONDS)
            picture?.let { return it }
            Thread.sleep(PAUSE_MS)
        }
        return null
    }

    /** Only what's in [visible] can be seen; the rest is gray. */
    fun jpeg(picture: Bitmap, visible: Region): String {
        val away = RegionIterator(Region(0, 0, picture.width, picture.height).apply { op(visible, Region.Op.DIFFERENCE) })
        val gray = Paint().apply { color = Color.GRAY }
        val canvas = Canvas(picture)
        val piece = Rect()
        while (away.next(piece)) canvas.drawRect(piece, gray)
        val scale = sqrt(MAX_PIXELS.toFloat() / (picture.width * picture.height)).coerceAtMost(1f)
        val small = if (scale == 1f) picture else Bitmap.createScaledBitmap(picture, (picture.width * scale).roundToInt(), (picture.height * scale).roundToInt(), true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
