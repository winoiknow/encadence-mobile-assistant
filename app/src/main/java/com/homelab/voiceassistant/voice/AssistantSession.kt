package com.homelab.voiceassistant.voice

import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import com.homelab.voiceassistant.realtime.ConversationController
import com.homelab.voiceassistant.realtime.TurnReason

/**
 * The assist session. [onShow] is where the assist trigger lands (power long-press, gesture,
 * KEYCODE_ASSIST, or `am start ASSIST`) — including over the lockscreen via
 * `supportsLaunchVoiceAssistFromKeyguard`.
 *
 * It only starts the turn. The session draws no window of its own and closes at once: the turn is
 * shown by [com.homelab.voiceassistant.ui.TurnUi], which must outlive this session so that it can
 * shrink to the orb while the user works in another app.
 */
class AssistantSession(context: Context) : VoiceInteractionSession(context) {

    private val appContext = context.applicationContext

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        Log.i(TAG, "onShow: assist triggered (showFlags=$showFlags)")
        ConversationController.startTurn(appContext, TurnReason.ASSIST_GESTURE)
        hide()
    }

    private companion object { const val TAG = "AssistantSession" }
}
