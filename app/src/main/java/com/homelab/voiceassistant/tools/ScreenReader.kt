package com.homelab.voiceassistant.tools

import android.app.assist.AssistStructure
import android.app.assist.AssistStructure.ViewNode
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import com.homelab.voiceassistant.ui.TurnUi
import com.homelab.voiceassistant.voice.AssistantInteractionService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reads the text of the app on the screen. Android gives it to the default assistant on request, without
 * accessibility access. Many apps share little of it, so the assistant also gets a picture, which [PictureReader]
 * reads on the phone and which is then thrown away. Apps that forbid screenshots, like most banking apps, give
 * neither. Nothing is asked for or kept outside a request.
 */
internal object ScreenReader {
    private const val TAG = "ScreenReader"
    private const val KEY_LOOK = "look"
    private const val TEXT_TIMEOUT_MS = 5_000L
    private const val PICTURE_TIMEOUT_MS = 1_500L
    private const val SHORT_PAGE = 300

    /** [fromPicture]: the text was read from a picture, so a letter may be wrong. */
    class Screen(val app: String, val page: String?, val text: String, val more: String, val fromPicture: Boolean = false, private val shared: String = text) {
        /** Firefox gives a page's address but not its text, only that of its own buttons. */
        val pageMissing get() = page != null && shared.length + more.length < SHORT_PAGE
        fun readAs(picture: String) = Screen(app, page, picture, more, true, shared)
    }

    /** One request. Android answers once for each app on the screen; there are two in split screen. */
    private class Look {
        val screens = ArrayList<Screen>()
        val texts = CountDownLatch(1)
        val pictures = CountDownLatch(1)
        @Volatile var picture: Bitmap? = null
        @Volatile var refused = false
        @Volatile var ourselves = false
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var look: Look? = null
    @Volatile private var session: VoiceInteractionSession? = null

    /** BLOCKS the calling thread. The screens, or why they can't be read. */
    @Synchronized
    fun read(context: Context): Pair<List<Screen>?, String?> {
        val assistant = AssistantInteractionService.current
            ?: return null to "Android hasn't started the assistant; the user has to restart the phone"
        val now = Look()
        look = now
        val answered = TurnUi.withoutOrb {
            main.post {
                val what = VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT
                runCatching { assistant.showSession(Bundle().apply { putBoolean(KEY_LOOK, true) }, what) }
                    .onFailure { Log.w(TAG, "couldn't ask for the screen: ${it.message}"); now.texts.countDown(); now.pictures.countDown() }
            }
            now.texts.await(TEXT_TIMEOUT_MS, TimeUnit.MILLISECONDS).also { now.pictures.await(PICTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        }
        look = null
        main.post { session?.hide(); session = null }
        val shared = synchronized(now.screens) { now.screens.toList() }
        val picture = now.picture
        // Our own settings hold keys, so a picture with them in it isn't read.
        val seen = if (picture == null || now.refused || now.ourselves || shared.isEmpty()) "" else readPicture(context, picture)
        picture?.recycle()
        val screens = when {
            !TextFinder.saysMore(seen, shared.joinToString("\n") { it.text }) -> shared
            shared.size == 1 -> listOf(shared.single().readAs(seen))
            else -> shared + Screen("Everything on the screen", null, seen, "", true)
        }
        return when {
            screens.any { it.text.isNotEmpty() || it.page != null } -> screens to null
            now.refused -> null to "Android didn't share the screen. The user can check Settings > Apps > Default apps > Digital assistant app > Use text from screen"
            screens.isNotEmpty() -> null to "${screens.first().app} is open, but no text could be read: it may forbid screenshots, or show only pictures"
            now.ourselves -> null to "only the enCadence app itself is on the screen"
            else -> null to if (answered) "nothing readable is on the screen" else "the phone didn't say what's on the screen in time"
        }
    }

    private fun readPicture(context: Context, picture: Bitmap): String = runCatching {
        val bars = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val text = ScreenText(picture.width, picture.height)
        PictureReader(context).read(picture, bars.top, picture.height - bars.bottom).forEach { text.add(it, null) }
        text.visible
    }.onFailure { Log.w(TAG, "couldn't read the picture: ${it.message}") }.getOrDefault("")

    /** Whether a session was opened to look at the screen, not to start a conversation. */
    fun isLook(args: Bundle?) = args?.getBoolean(KEY_LOOK) == true

    /** The session that will bring the answers. It stays open until they are in. */
    fun onOpened(opened: VoiceInteractionSession) { if (look == null) opened.hide() else session = opened }

    /** Android's picture of the screen, or none if the user or an app doesn't allow it. */
    fun onPicture(picture: Bitmap?) {
        val now = look ?: return
        now.picture = picture
        now.pictures.countDown()
    }

    /** Android's answer for one app. */
    fun onScreen(context: Context, state: VoiceInteractionSession.AssistState) {
        val now = look ?: return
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
        if (state.index >= state.count - 1) now.texts.countDown()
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
