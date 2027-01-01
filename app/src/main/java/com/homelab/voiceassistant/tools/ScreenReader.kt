package com.homelab.voiceassistant.tools

import android.app.assist.AssistStructure
import android.app.assist.AssistStructure.ViewNode
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.text.InputType
import android.util.Log
import android.view.View
import com.homelab.voiceassistant.voice.AssistantInteractionService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reads the text of the app on the screen. Android gives it to the default assistant on request, without
 * accessibility access and without a picture. Apps that forbid screenshots, like most banking apps, give nothing.
 * Nothing is asked for or kept outside a request.
 */
internal object ScreenReader {
    private const val TAG = "ScreenReader"
    private const val KEY_LOOK = "look"
    private const val TIMEOUT_MS = 5_000L
    private const val SHORT_PAGE = 300

    class Screen(val app: String, val page: String?, val text: String, val more: String) {
        /** Firefox gives a page's address but not its text, only that of its own buttons. */
        val pageMissing get() = page != null && text.length + more.length < SHORT_PAGE
    }

    /** One request. Android answers once for each app on the screen; there are two in split screen. */
    private class Look {
        val screens = ArrayList<Screen>()
        val done = CountDownLatch(1)
        @Volatile var refused = false
        @Volatile var ourselves = false
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var look: Look? = null

    /** BLOCKS the calling thread. The screens, or why they can't be read. */
    @Synchronized
    fun read(): Pair<List<Screen>?, String?> {
        val assistant = AssistantInteractionService.current
            ?: return null to "Android hasn't started the assistant; the user has to restart the phone"
        val now = Look()
        look = now
        main.post {
            runCatching { assistant.showSession(Bundle().apply { putBoolean(KEY_LOOK, true) }, VoiceInteractionSession.SHOW_WITH_ASSIST) }
                .onFailure { Log.w(TAG, "couldn't ask for the screen: ${it.message}"); now.done.countDown() }
        }
        val answered = now.done.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        look = null
        val screens = synchronized(now.screens) { now.screens.toList() }
        return when {
            screens.any { it.text.isNotEmpty() || it.page != null } -> screens to null
            now.refused -> null to "Android didn't share the screen. The user can check Settings > Apps > Default apps > Digital assistant app > Use text from screen"
            screens.isNotEmpty() -> null to "${screens.first().app} is open, but it has no readable text: it may hide it for safety, or show only pictures"
            now.ourselves -> null to "only the enCadence app itself is on the screen"
            else -> null to if (answered) "nothing readable is on the screen" else "the phone didn't say what's on the screen in time"
        }
    }

    /** Whether a session was opened to look at the screen, not to start a conversation. */
    fun isLook(args: Bundle?) = args?.getBoolean(KEY_LOOK) == true

    /** Android's answer for one app. Returns whether it was the last one. */
    fun onScreen(context: Context, state: VoiceInteractionSession.AssistState): Boolean {
        val now = look ?: return true
        val structure = state.assistStructure
        if (structure == null) {
            now.refused = true
        } else if (structure.activityComponent?.packageName == context.packageName) {
            now.ourselves = true
        } else {
            val screen = runCatching { screen(context, structure, state.assistContent?.webUri?.toString()) }
                .onFailure { Log.w(TAG, "couldn't read the screen: ${it.message}") }.getOrNull()
            // The app in use comes first.
            if (screen != null) synchronized(now.screens) { if (state.isFocused) now.screens.add(0, screen) else now.screens.add(screen) }
        }
        val last = state.index >= state.count - 1
        if (last) now.done.countDown()
        return last
    }

    private fun screen(context: Context, structure: AssistStructure, url: String?): Screen {
        val metrics = context.resources.displayMetrics
        val text = ScreenText(metrics.widthPixels, metrics.heightPixels)
        for (i in 0 until structure.windowNodeCount) {
            val w = structure.getWindowNodeAt(i)
            val window = ScreenText.Area(w.left, w.top, w.left + w.width, w.top + w.height)
            walk(w.rootViewNode, w.left, w.top, window, text)
        }
        return Screen(appName(context, structure.activityComponent?.packageName.orEmpty()), url?.let(ScreenText::address), text.visible, text.more)
    }

    private fun walk(node: ViewNode, x: Int, y: Int, window: ScreenText.Area, out: ScreenText) {
        if (node.visibility != View.VISIBLE || node.alpha == 0f || isPassword(node)) return
        val left = x + node.left
        val top = y + node.top
        val place = if (node.width > 0 || node.height > 0) ScreenText.Area(left, top, left + node.width, top + node.height) else null
        val words = (node.text?.takeIf { it.isNotBlank() } ?: node.contentDescription)?.toString().orEmpty()
        val state = if (!node.isCheckable) "" else if (node.isChecked) "(on)" else "(off)"
        out.add("$words $state", place, window)
        val inner = if (place != null && scrolls(node)) window.overlap(place) else window
        for (i in 0 until node.childCount) walk(node.getChildAt(i), left - node.scrollX, top - node.scrollY, inner, out)
    }

    private fun scrolls(node: ViewNode) =
        node.scrollX != 0 || node.scrollY != 0 || SCROLLING.any { node.className.orEmpty().endsWith(it) }

    /** Android leaves passwords out by itself; this also skips the fields, so dots aren't read out. */
    private fun isPassword(node: ViewNode): Boolean {
        val type = node.inputType
        val variation = type and InputType.TYPE_MASK_VARIATION
        val typed = when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
        return typed || node.htmlInfo?.attributes.orEmpty().any { it.first == "type" && it.second.equals("password", ignoreCase = true) }
    }

    private fun appName(context: Context, name: String): String = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        context.packageManager.run {
            if (resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == name) "Home screen"
            else getApplicationLabel(getApplicationInfo(name, 0)).toString()
        }
    } catch (e: PackageManager.NameNotFoundException) {
        name
    }

    private val SCROLLING = listOf("ScrollView", "RecyclerView", "ListView", "GridView", "WebView", "ViewPager")
}
