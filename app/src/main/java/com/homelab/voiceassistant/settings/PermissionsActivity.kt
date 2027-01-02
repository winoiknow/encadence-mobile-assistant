package com.homelab.voiceassistant.settings

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.config.LocationConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.NotificationAccess
import com.homelab.voiceassistant.tools.ScreenControl

/** What the assistant may use on this phone. Android's own screens do the granting; each row shows the outcome. */
class PermissionsActivity : Page(R.layout.page_permissions, R.string.permissions_title) {
    private val location by lazy { LocationConfig(this) }

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private var assistantAskedAt = 0L
    private val askAssistant = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh()
        // Some phones, such as Samsung's, refuse at once without asking. The person then has to choose it
        // in Android's settings. A slower "no" came from the person, so leave it at that.
        val asked = SystemClock.elapsedRealtime() - assistantAskedAt > REFUSED_AT_ONCE_MS
        if (!asked && PhoneSetup.assistant(this) == PhoneSetup.Assistant.NONE) openAssistantSettings()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        row(R.id.assistant).button.setOnClickListener { chooseAssistant() }
        row(R.id.microphone).button.setOnClickListener { ask.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        row(R.id.notifications).button.setOnClickListener { ask.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
        row(R.id.phoneActions).button.setOnClickListener { ask.launch(PhoneSetup.TOOLS) }
        row(R.id.overlay).button.setOnClickListener { startActivity(aboutUs(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        row(R.id.battery).button.setOnClickListener {
            val direct = aboutUs(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            startActivity(if (direct.resolveActivity(packageManager) != null) direct else Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        row(R.id.calendar).button.setOnClickListener { ask.launch(PhoneSetup.CALENDAR) }
        row(R.id.readNotifications).button.setOnClickListener {
            val ours = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, NotificationAccess.component(this).flattenToString())
            runCatching { startActivity(ours) }.onFailure { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        row(R.id.readScreen).onSwitch { WebhookConfig(this).readScreen = it }
        row(R.id.control).button.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        row(R.id.location).onSwitch { on ->
            location.enabled = on
            if (on && !locationAllowed()) ask.launch(PhoneSetup.LOCATION)
            refresh()
        }
        row(R.id.locationPrecise).onSwitch { location.precise = it; refresh() }
        row(R.id.locationPermission).button.setOnClickListener { ask.launch(PhoneSetup.LOCATION) }
    }

    override fun onResume() {
        super.onResume()
        PhoneSetup.startServices(this) // the wake word can start once the microphone is allowed
        refresh()
    }

    private fun row(id: Int) = findViewById<SettingRow>(id)
    private fun aboutUs(action: String) = Intent(action, Uri.parse("package:$packageName"))
    private fun locationAllowed() = PhoneSetup.LOCATION.any { PhoneSetup.granted(this, it) }

    private fun chooseAssistant() {
        // Android's own question sets both the role and voice_interaction_service, which starts the wake word after a restart.
        val roles = getSystemService(RoleManager::class.java)
        if (roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) != true) return openAssistantSettings()
        assistantAskedAt = SystemClock.elapsedRealtime()
        askAssistant.launch(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
    }

    private fun openAssistantSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            .onSuccess { toast(R.string.assistant_choose) }
            .onFailure { toast(R.string.assistant_choose_yourself) }
    }

    private fun refresh() {
        val assistant = PhoneSetup.assistant(this)
        row(R.id.assistant).apply {
            show(
                getString(
                    when (assistant) {
                        PhoneSetup.Assistant.BOUND -> R.string.assistant_ok
                        PhoneSetup.Assistant.NOT_STARTED -> R.string.assistant_not_started
                        PhoneSetup.Assistant.ROLE_ONLY -> R.string.assistant_partial
                        PhoneSetup.Assistant.NONE -> R.string.assistant_missing
                    },
                ),
                if (assistant == PhoneSetup.Assistant.BOUND) R.color.status_done else R.color.status_to_do,
            )
            // Choosing it again does nothing when it's already chosen; only a restart of the phone helps then.
            button.isEnabled = assistant == PhoneSetup.Assistant.ROLE_ONLY || assistant == PhoneSetup.Assistant.NONE
        }
        if (!PhoneSetup.assistantSettled) window.decorView.postDelayed({ if (!isDestroyed) refresh() }, PhoneSetup.ASSISTANT_START_MS)

        row(R.id.microphone).showGranted(PhoneSetup.granted(this, Manifest.permission.RECORD_AUDIO))
        row(R.id.notifications).showGranted(PhoneSetup.granted(this, Manifest.permission.POST_NOTIFICATIONS))
        row(R.id.phoneActions).showGranted(PhoneSetup.TOOLS.all { PhoneSetup.granted(this, it) })
        row(R.id.overlay).showGranted(Settings.canDrawOverlays(this))
        row(R.id.battery).showGranted(PhoneSetup.unrestrictedBattery(this))
        row(R.id.calendar).showGranted(PhoneSetup.CALENDAR.all { PhoneSetup.granted(this, it) }, R.string.calendar_optional)
        row(R.id.readNotifications).showGranted(NotificationAccess.allowed(this), R.string.notif_access_optional)
        row(R.id.readScreen).isOn = WebhookConfig(this).readScreen
        row(R.id.control).showGranted(ScreenControl.allowed(this), R.string.control_optional)
        row(R.id.location).isOn = location.enabled
        row(R.id.locationPrecise).apply { isOn = location.precise; isEnabled = location.enabled }
        row(R.id.locationPermission).showGranted(locationAllowed(), if (location.enabled) null else R.string.location_optional)
    }

    private companion object { const val REFUSED_AT_ONCE_MS = 1_000L }
}
