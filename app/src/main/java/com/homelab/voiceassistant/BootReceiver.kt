package com.homelab.voiceassistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.WebhookService

/**
 * Restarts background services after a reboot (Phase 5) or an update of this app.
 *
 * The wake-word **microphone** FGS is intentionally NOT started here: Android 14+ forbids starting
 * a mic-typed foreground service from a background context such as a BOOT_COMPLETED receiver. Its
 * boot restart is handled by the assistant role instead — when this app is the Digital assistant,
 * the system re-binds [com.homelab.voiceassistant.voice.AssistantInteractionService] early in boot
 * and its `onReady()` starts the wake service from that permitted-starter context.
 *
 * The webhook server is `specialUse` (not a while-in-use type), so it may be started from
 * BOOT_COMPLETED and is restored here so device tools work after a reboot without opening the app.
 * The same goes for MY_PACKAGE_REPLACED: Android doesn't always bind the assistant again after an
 * update. MainActivity then starts the wake word, which needs the app to be open.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        Log.i(TAG, "restoring services after ${intent.action}")
        if (WebhookConfig(context).enabled) {
            runCatching { WebhookService.start(context) }
                .onFailure { Log.e(TAG, "failed to restart webhook service: ${it.message}") }
        }
    }

    private companion object { const val TAG = "BootReceiver" }
}
