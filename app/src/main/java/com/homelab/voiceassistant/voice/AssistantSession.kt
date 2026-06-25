package com.homelab.voiceassistant.voice

import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.TextView
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.realtime.ConversationController
import com.homelab.voiceassistant.realtime.TurnReason
import com.homelab.voiceassistant.ui.WaveformView

/**
 * The assist session. [onShow] is where the assist trigger lands (power long-press,
 * gesture, KEYCODE_ASSIST, or `am start ASSIST`) — including over the lockscreen via
 * `supportsLaunchVoiceAssistFromKeyguard`. It shows a centered card (waveform + Stop) and
 * starts a turn.
 *
 * This session window is on top during an assist turn, so the cancel UI lives **here** (the
 * separate [com.homelab.voiceassistant.ui.TurnOverlay] is used only for wake-word turns, which
 * have no session window). Tapping Stop hides the session → [onHide] → ends the turn.
 */
class AssistantSession(context: Context) : VoiceInteractionSession(context) {

    private val appContext = context.applicationContext
    private var wave: WaveformView? = null
    private var status: TextView? = null

    override fun onCreateContentView(): View {
        val view = layoutInflater.inflate(R.layout.voice_session, null)
        wave = view.findViewById(R.id.sessionWave)
        status = view.findViewById(R.id.sessionStatus)
        view.findViewById<Button>(R.id.sessionStop).setOnClickListener {
            Log.i(TAG, "Stop tapped")
            hide() // -> onHide -> endTurn
        }
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        Log.i(TAG, "onShow: assist triggered (showFlags=$showFlags)")
        ConversationController.attachTurnUi(wave, status) // feed live state into the card
        ConversationController.startTurn(appContext, TurnReason.ASSIST_GESTURE)
    }

    override fun onHide() {
        super.onHide()
        Log.i(TAG, "onHide")
        ConversationController.attachTurnUi(null)
        ConversationController.endTurn()
    }

    companion object {
        private const val TAG = "AssistantSession"
    }
}
