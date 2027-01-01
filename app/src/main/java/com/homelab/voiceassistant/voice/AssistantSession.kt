package com.homelab.voiceassistant.voice

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import com.homelab.voiceassistant.realtime.ConversationController
import com.homelab.voiceassistant.realtime.TurnReason
import com.homelab.voiceassistant.tools.ScreenReader

/**
 * The assist session. [onShow] is where the assist trigger lands (power long-press, gesture,
 * KEYCODE_ASSIST, or `am start ASSIST`) — including over the lockscreen via
 * `supportsLaunchVoiceAssistFromKeyguard`.
 *
 * It only starts the turn. The session draws no window of its own and closes at once: the turn is
 * shown by [com.homelab.voiceassistant.ui.TurnUi], which must outlive this session so that it can
 * shrink to the orb while the user works in another app.
 *
 * [ScreenReader] also opens one, to be told what is on the screen. That one stays until Android has answered.
 */
class AssistantSession(context: Context) : VoiceInteractionSession(context) {

    private val appContext = context.applicationContext

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (ScreenReader.isLook(args)) return ScreenReader.onOpened(this)
        Log.i(TAG, "onShow: assist triggered (showFlags=$showFlags)")
        ConversationController.startTurn(appContext, TurnReason.ASSIST_GESTURE)
        hide()
    }

    override fun onHandleAssist(state: AssistState) {
        ScreenReader.onScreen(appContext, state)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        ScreenReader.onPicture(screenshot)
    }

    private companion object { const val TAG = "AssistantSession" }
}
