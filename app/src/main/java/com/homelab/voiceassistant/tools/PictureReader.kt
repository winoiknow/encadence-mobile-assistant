package com.homelab.voiceassistant.tools

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import com.homelab.voiceassistant.tools.ScreenText.Area
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * Reads the text in a picture of the screen, on the phone itself, with the PP-OCRv6 tiny models: one finds the
 * lines, the other reads them. Loaded for each request and closed after it, as requests are rare.
 */
internal class PictureReader(private val context: Context) {

    /** The lines of text between [top] and [bottom], in reading order, without sign-in codes. */
    fun read(picture: Bitmap, top: Int, bottom: Int): List<String> {
        val began = SystemClock.elapsedRealtime()
        val env = OrtEnvironment.getEnvironment()
        val characters = context.assets.open("ocr/characters.txt").bufferedReader().use { it.readText() }.split("\n")
        // Hardware pictures can't be read point by point.
        val soft = if (picture.config == Bitmap.Config.ARGB_8888) picture else picture.copy(Bitmap.Config.ARGB_8888, false)
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(THREADS)
            val boxes = env.createSession(model("find"), options).use { find(env, it, soft) }
                .filter { val middle = (it.top + it.bottom) / 2; middle in top until bottom }
                .take(MAX_LINES)
            val pieces = env.createSession(model("read"), options).use { session ->
                boxes.mapNotNull { b -> line(env, session, soft, b, characters).ifEmpty { null }?.let { b to ScreenText.conceal(it) } }
            }
            Log.i(TAG, "${pieces.size} pieces of text in ${SystemClock.elapsedRealtime() - began} ms")
            if (soft !== picture) soft.recycle()
            return TextFinder.inOrder(pieces)
        }
    }

    private fun model(name: String) = context.assets.open("ocr/$name.onnx").use { it.readBytes() }

    private fun find(env: OrtEnvironment, session: OrtSession, picture: Bitmap): List<Area> {
        // Text gets about the same size on every phone, whatever the sharpness of its screen.
        val scale = (TEXT_SCALE / context.resources.displayMetrics.density).coerceAtMost(1f)
        fun side(n: Int) = ((n * scale / 32).roundToInt() * 32).coerceAtLeast(32)
        val w = side(picture.width); val h = side(picture.height)
        val input = pixels(picture, Rect(0, 0, picture.width, picture.height), w, h, MEAN, SPREAD)
        return OnnxTensor.createTensor(env, input, longArrayOf(1, 3, h.toLong(), w.toLong())).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val scores = FloatArray(w * h)
                (result[0] as OnnxTensor).floatBuffer.get(scores)
                TextFinder.boxes(scores, w, h, picture.width / w.toFloat(), picture.height / h.toFloat())
            }
        }
    }

    private fun line(env: OrtEnvironment, session: OrtSession, picture: Bitmap, b: Area, characters: List<String>): String {
        val area = Rect(b.left.coerceAtLeast(0), b.top.coerceAtLeast(0), b.right.coerceAtMost(picture.width), b.bottom.coerceAtMost(picture.height))
        if (area.width() < 2 || area.height() < 2) return ""
        val w = (area.width() * LINE_HEIGHT / area.height().toFloat()).roundToInt().coerceIn(16, MAX_LINE_WIDTH)
        val input = pixels(picture, area, w, LINE_HEIGHT, HALF, HALF)
        return OnnxTensor.createTensor(env, input, longArrayOf(1, 3, LINE_HEIGHT.toLong(), w.toLong())).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                TextFinder.text((result[0].value as Array<Array<FloatArray>>)[0], characters)
            }
        }
    }

    /** Part of the picture at the size a model wants, as blue, green and red layers. */
    private fun pixels(picture: Bitmap, area: Rect, w: Int, h: Int, mean: FloatArray, spread: FloatArray): FloatBuffer {
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(small).drawBitmap(picture, area, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        val points = IntArray(w * h)
        small.getPixels(points, 0, w, 0, 0, w, h)
        small.recycle()
        val out = FloatArray(3 * w * h)
        for (i in points.indices) for (layer in 0..2) {
            out[layer * w * h + i] = ((points[i] shr (8 * layer) and 0xFF) / 255f - mean[layer]) / spread[layer]
        }
        return FloatBuffer.wrap(out)
    }

    private companion object {
        const val TAG = "PictureReader"
        const val THREADS = 4
        const val MAX_LINES = 200
        const val TEXT_SCALE = 1.4f
        const val LINE_HEIGHT = 48
        const val MAX_LINE_WIDTH = 3200
        val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val SPREAD = floatArrayOf(0.229f, 0.224f, 0.225f)
        val HALF = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}
