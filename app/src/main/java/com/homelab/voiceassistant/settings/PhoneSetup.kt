package com.homelab.voiceassistant.settings

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.config.ToolsServerConfig
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.WebhookService
import com.homelab.voiceassistant.voice.AssistantInteractionService
import com.homelab.voiceassistant.wake.WakeWordService

/** What the phone allows this app, and the services that should run because of it. */
object PhoneSetup {
    const val ASSISTANT_START_MS = 5_000L

    // Granted in advance, because a tool that runs has no screen to ask from.
    val TOOLS = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS)
    val CALENDAR = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    val LOCATION = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun unrestrictedBattery(context: Context) =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    enum class Assistant { BOUND, NOT_STARTED, ROLE_ONLY, NONE }

    /** False when the app itself has only just started: look again after [ASSISTANT_START_MS]. */
    val assistantSettled get() = AssistantInteractionService.ready ||
        SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() > ASSISTANT_START_MS

    /**
     * BOUND = our VoiceInteractionService is the active one, which also starts the wake word after a restart.
     * NOT_STARTED = it is chosen, but Android hasn't started it, which can happen after an update.
     */
    fun assistant(context: Context): Assistant {
        val chosen = runCatching { Settings.Secure.getString(context.contentResolver, "voice_interaction_service") }.getOrNull()
        if (chosen?.startsWith("${context.packageName}/") == true) {
            return if (AssistantInteractionService.ready || !assistantSettled) Assistant.BOUND else Assistant.NOT_STARTED
        }
        val role = context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        // If the setting can't be read, the role has to do: Android's own screen sets both.
        return when {
            role && chosen == null -> Assistant.BOUND
            role -> Assistant.ROLE_ONLY
            else -> Assistant.NONE
        }
    }

    /** Whether everything is allowed that isn't optional. Phone actions are: not everyone wants those. */
    fun complete(context: Context) = assistant(context) == Assistant.BOUND &&
        granted(context, Manifest.permission.RECORD_AUDIO) && granted(context, Manifest.permission.POST_NOTIFICATIONS) &&
        Settings.canDrawOverlays(context) && unrestrictedBattery(context)

    /** Start what should be on but isn't, such as after an update. Does nothing for what is running. */
    fun startServices(context: Context) {
        if (WakeConfig(context).enabled) WakeWordService.start(context)
        startTools(context)
    }

    /** Apply a change to whether or how the assistant reaches this phone. */
    fun restartTools(context: Context) {
        WebhookService.stop(context)
        startTools(context)
    }

    private fun startTools(context: Context) {
        val server = ToolsServerConfig(context)
        if (WebhookConfig(context).enabled && (!server.useServer || server.token != null)) WebhookService.start(context)
    }
}
