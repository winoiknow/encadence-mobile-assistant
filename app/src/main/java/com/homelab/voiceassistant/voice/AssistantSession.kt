package com.homelab.voiceassistant.voice

import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.realtime.ConversationController
import com.homelab.voiceassistant.realtime.TurnReason

/**
 * The assist session. [onShow] is where the assist trigger lands (power long-press,
 * gesture, KEYCODE_ASSIST, or `am start ASSIST`) — including over the lockscreen via
 * `supportsLaunchVoiceAssistFromKeyguard`. It shows a thin overlay and starts a turn.
 */
class AssistantSession(context: Context) : VoiceInteractionSession(context) {

    private val appContext = context.applicationContext

    override fun onCreateContentView(): View =
        layoutInflater.inflate(R.layout.voice_session, null)

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        Log.i(TAG, "onShow: assist triggered (showFlags=$showFlags)")
        ConversationController.startTurn(appContext, TurnReason.ASSIST_GESTURE)
    }

    override fun onHide() {
        super.onHide()
        Log.i(TAG, "onHide")
        ConversationController.endTurn()
    }

    companion object {
        private const val TAG = "AssistantSession"
    }
}
