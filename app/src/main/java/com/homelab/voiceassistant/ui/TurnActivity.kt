package com.homelab.voiceassistant.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.TextView
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.realtime.ConversationController

/**
 * Over-lockscreen turn indicator for wake-word turns. A plain TYPE_APPLICATION_OVERLAY can't draw
 * over the secure keyguard, so a wake that fires with the screen off / locked shows this instead:
 * a translucent **show-when-locked + turn-screen-on** Activity. It reuses the session card layout
 * and registers the same waveform + status surface with the controller (via [ConversationController.attachTurnUi]),
 * so the Listening / Thinking / Speaking states drive it identically to the overlay and assist card.
 *
 * Launchable from the background (the wake service) because the app holds SYSTEM_ALERT_WINDOW,
 * which exempts it from background-activity-launch restrictions.
 */
class TurnActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true) // render over the keyguard (minSdk 33)
        setTurnScreenOn(true)   // light the display if it was off
        setContentView(R.layout.voice_session)

        val wave = findViewById<WaveformView>(R.id.sessionWave)
        val status = findViewById<TextView>(R.id.sessionStatus)
        findViewById<Button>(R.id.sessionStop).setOnClickListener {
            ConversationController.endTurn() // -> dismiss() finishes this activity
        }
        ConversationController.attachTurnUi(wave, status)
        instance = this
        Log.i(TAG, "shown over lockscreen")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
            ConversationController.attachTurnUi(null)
        }
    }

    @Deprecated("Back ends the turn")
    override fun onBackPressed() {
        ConversationController.endTurn()
    }

    companion object {
        private const val TAG = "TurnActivity"
        @Volatile private var instance: TurnActivity? = null

        /** Launch the over-lockscreen indicator (no-op-safe; logged on failure). */
        fun show(context: Context) {
            val i = Intent(context, TurnActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { context.startActivity(i) }
                .onFailure { Log.e(TAG, "startActivity failed: ${it.message}") }
        }

        /** Finish the indicator if it's showing (called from endTurn). */
        fun dismiss() {
            instance?.let { a -> a.runOnUiThread { runCatching { a.finish() } } }
        }
    }
}
