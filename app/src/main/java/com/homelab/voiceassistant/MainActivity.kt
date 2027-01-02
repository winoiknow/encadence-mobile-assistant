package com.homelab.voiceassistant

import android.Manifest
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.config.LocationConfig
import com.homelab.voiceassistant.config.ServerConfig
import com.homelab.voiceassistant.config.PhoneCertificate
import com.homelab.voiceassistant.config.ToolsServerConfig
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.DeviceChannel
import com.homelab.voiceassistant.tools.NotificationAccess
import com.homelab.voiceassistant.tools.ScreenControl
import com.homelab.voiceassistant.tools.Pairing
import com.homelab.voiceassistant.tools.Setup
import com.homelab.voiceassistant.tools.ToolsLink
import com.homelab.voiceassistant.tools.WebhookEndpoint
import com.homelab.voiceassistant.tools.WebhookService
import com.homelab.voiceassistant.voice.AssistantInteractionService
import com.homelab.voiceassistant.wake.WakeModelStore
import com.homelab.voiceassistant.wake.WakeWordService
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * On-device settings: speech2speech server ([ServerConfig]) and wake word ([WakeConfig]).
 * Both are per-user data stored on the device — nothing is baked into the APK. The wake model
 * is the bundled built-in or a custom .onnx imported via file pick or URL download, copied into
 * app-private storage and validated. Saving reloads the wake detector.
 */
class MainActivity : AppCompatActivity() {

    private val server by lazy { ServerConfig(this) }
    private val wake by lazy { WakeConfig(this) }
    private val store by lazy { WakeModelStore(this) }
    private val webhook by lazy { WebhookConfig(this) }
    private val toolsServer by lazy { ToolsServerConfig(this) }
    private val location by lazy { LocationConfig(this) }
    /** The screen is catching up with settings that were already saved, so its switches must not act. */
    private var showing = false
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = displayName(uri)
            importCustom(name) { store.importFromUri(uri, name) }
        }
    }

    private val scanPairing = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult // backed out
        val setup = Pairing.parseSetup(text)
        val invite = Pairing.parseInvite(text)
        when {
            setup != null -> confirmSetup(setup)
            invite != null -> confirmPairing(invite)
            else -> toast(getString(R.string.tools_bad_qr))
        }
    }

    // Phase 6: runtime-permission and role requests for the setup checklist. Both just refresh
    // the checklist on return — the OS dialog/screen does the actual granting.
    private val requestPerms = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { refreshSetup(); refreshLocationStatus() }

    private val requestAssistantRole = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        refreshSetup()
        // Some phones, such as Samsung's, refuse at once without asking. The person then has to choose it
        // in Android's settings. A slower "no" came from the person, so leave it at that.
        val asked = SystemClock.elapsedRealtime() - assistantRequestedAt > REFUSED_AT_ONCE_MS
        if (!asked && assistantState() == AssistantState.NONE) openAssistantSettings()
    }
    private var assistantRequestedAt = 0L

    private fun openAssistantSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            .onSuccess { toast(getString(R.string.assistant_choose)) }
            .onFailure { toast(getString(R.string.assistant_choose_yourself)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val host = findViewById<EditText>(R.id.host)
        val model = findViewById<EditText>(R.id.model)
        val token = findViewById<EditText>(R.id.token)
        val instructions = findViewById<EditText>(R.id.instructions)
        val wakeEnabled = findViewById<Switch>(R.id.wakeEnabled)
        val mode = findViewById<RadioGroup>(R.id.wakeMode)
        val url = findViewById<EditText>(R.id.wakeUrl)
        val threshold = findViewById<SeekBar>(R.id.threshold)
        val thresholdLabel = findViewById<TextView>(R.id.thresholdLabel)
        val debounce = findViewById<SeekBar>(R.id.debounce)
        val debounceLabel = findViewById<TextView>(R.id.debounceLabel)
        val refractory = findViewById<SeekBar>(R.id.refractory)
        val refractoryLabel = findViewById<TextView>(R.id.refractoryLabel)

        host.setText(server.host)
        model.setText(server.model)
        token.setText(server.token)
        instructions.setText(server.instructions)

        wakeEnabled.isChecked = wake.enabled
        wakeEnabled.setOnCheckedChangeListener { _, checked ->
            wake.enabled = checked
            if (checked) WakeWordService.start(this) else WakeWordService.stop(this)
            toast(if (checked) "Wake detection on" else "Wake detection off")
        }

        mode.check(if (wake.mode == WakeConfig.MODE_CUSTOM) R.id.rbCustom else R.id.rbBuiltin)
        threshold.progress = (wake.threshold * 100).toInt()
        thresholdLabel.text = thresholdText(threshold.progress)
        threshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                thresholdLabel.text = thresholdText(p)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Debounce: SeekBar 0..3 maps to 1..4 consecutive frames.
        debounce.progress = (wake.triggerFrames - 1).coerceIn(0, debounce.max)
        debounceLabel.text = getString(R.string.wake_debounce_label, debounce.progress + 1)
        onSeek(debounce) { debounceLabel.text = getString(R.string.wake_debounce_label, it + 1) }

        // Post-turn settle window in ms (0..3000).
        refractory.progress = wake.refractoryMs.toInt().coerceIn(0, refractory.max)
        refractoryLabel.text = getString(R.string.wake_refractory_label, refractory.progress)
        onSeek(refractory) { refractoryLabel.text = getString(R.string.wake_refractory_label, it) }
        refreshWakeStatus()

        // Turn-taking (Silero VAD)
        val vadEnabled = findViewById<Switch>(R.id.vadEnabled)
        val vadThreshold = findViewById<SeekBar>(R.id.vadThreshold)
        val vadThresholdLabel = findViewById<TextView>(R.id.vadThresholdLabel)
        val followup = findViewById<SeekBar>(R.id.followup)
        val followupLabel = findViewById<TextView>(R.id.followupLabel)
        val hangover = findViewById<SeekBar>(R.id.hangover)
        val hangoverLabel = findViewById<TextView>(R.id.hangoverLabel)

        vadEnabled.isChecked = wake.vadEnabled
        // VAD speech threshold 0..1 via 0..100. Takes effect on the next turn (read at startTurn).
        vadThreshold.progress = (wake.vadThreshold * 100).toInt().coerceIn(0, vadThreshold.max)
        vadThresholdLabel.text = vadThresholdText(vadThreshold.progress)
        onSeek(vadThreshold) { vadThresholdLabel.text = vadThresholdText(it) }
        // Follow-up window (ms) and speech hangover (ms).
        followup.progress = wake.followupGraceMs.toInt().coerceIn(0, followup.max)
        followupLabel.text = getString(R.string.vad_followup_label, followup.progress)
        onSeek(followup) { followupLabel.text = getString(R.string.vad_followup_label, it) }
        hangover.progress = wake.vadHangoverMs.toInt().coerceIn(0, hangover.max)
        hangoverLabel.text = getString(R.string.vad_hangover_label, hangover.progress)
        onSeek(hangover) { hangoverLabel.text = getString(R.string.vad_hangover_label, it) }

        findViewById<Button>(R.id.importUrl).setOnClickListener {
            val u = url.text.toString().trim()
            if (u.isEmpty()) { toast("Enter a model URL first"); return@setOnClickListener }
            importCustom(urlLeaf(u)) { store.downloadFromUrl(u) }
        }
        findViewById<Button>(R.id.pickFile).setOnClickListener {
            pickFile.launch(arrayOf("*/*"))
        }

        // Device tools
        val toolsEnabled = findViewById<Switch>(R.id.toolsEnabled)
        val toolsToken = findViewById<TextView>(R.id.toolsToken)
        refreshToolsUrl()
        watchNetworkChanges()  // re-resolve the reachable address as the phone roams (LAN <-> VPN)
        toolsToken.text = webhook.token
        toolsEnabled.isChecked = webhook.enabled
        toolsEnabled.setOnCheckedChangeListener { _, checked ->
            if (showing) return@setOnCheckedChangeListener
            webhook.enabled = checked
            restartTools()
            toast(if (checked) "Device tools on" else "Device tools off")
        }
        toolsToken.setOnClickListener { copyToClipboard("device token", webhook.token) }
        findViewById<Button>(R.id.regenToken).setOnClickListener {
            toolsToken.text = webhook.regenerateToken()
            if (webhook.enabled) { WebhookService.stop(this); WebhookService.start(this) }
            toast("Token regenerated")
        }
        wireToolsServer()
        findViewById<Button>(R.id.scanSetup).setOnClickListener { scan(R.string.connect_scan_prompt) }
        findViewById<Button>(R.id.typeSetup).setOnClickListener { typeSetup() }

        // Location (opt-in "near me" origin)
        val locEnabled = findViewById<Switch>(R.id.locationEnabled)
        val locPrecise = findViewById<Switch>(R.id.locationPrecise)
        locEnabled.isChecked = location.enabled
        locPrecise.isChecked = location.precise
        locEnabled.setOnCheckedChangeListener { _, checked ->
            location.enabled = checked
            if (checked && !LOCATION_PERMS.any { granted(it) }) requestPerms.launch(LOCATION_PERMS)
            refreshLocationStatus()
        }
        locPrecise.setOnCheckedChangeListener { _, checked -> location.precise = checked }
        findViewById<Button>(R.id.locationGrant).setOnClickListener {
            if (LOCATION_PERMS.any { granted(it) }) toast(getString(R.string.status_granted))
            else requestPerms.launch(LOCATION_PERMS)
        }
        refreshLocationStatus()

        wireSetupChecklist()

        findViewById<Button>(R.id.save).setOnClickListener {
            server.host = host.text.toString()
            server.model = model.text.toString()
            server.token = token.text.toString()
            server.instructions = instructions.text.toString()
            wake.mode = if (mode.checkedRadioButtonId == R.id.rbCustom) {
                WakeConfig.MODE_CUSTOM
            } else {
                WakeConfig.MODE_BUILTIN
            }
            wake.threshold = threshold.progress / 100f
            wake.triggerFrames = debounce.progress + 1
            wake.refractoryMs = refractory.progress.toLong()
            wake.vadEnabled = vadEnabled.isChecked
            wake.vadThreshold = vadThreshold.progress / 100f
            wake.followupGraceMs = followup.progress.toLong()
            wake.vadHangoverMs = hangover.progress.toLong()
            if (wake.enabled) WakeWordService.reload(this) else WakeWordService.stop(this)
            toast(getString(R.string.saved))
        }
    }

    override fun onResume() {
        super.onResume()
        // Permissions/roles may have changed in a system screen we launched — re-reflect them.
        restoreServices()
        refreshSetup()
        refreshToolsUrl()
        refreshLocationStatus()
        ToolsLink.onChange = { runOnUiThread { refreshToolsServer() } }
        refreshToolsServer()
    }

    override fun onPause() {
        super.onPause()
        ToolsLink.onChange = null
    }

    override fun onDestroy() {
        netCallback?.let { cb ->
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        netCallback = null
        super.onDestroy()
    }

    // ---- Everything at once, with a setup code from the enCadence console ----

    private fun scan(prompt: Int) = scanPairing.launch(
        ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false)
            .setOrientationLocked(false).setPrompt(getString(prompt)),
    )

    private fun typeSetup() {
        val form = layoutInflater.inflate(R.layout.dialog_setup_code, null)
        AlertDialog.Builder(this).setTitle(R.string.connect_type).setView(form)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.connect_continue) { _, _ ->
                val address = Pairing.serverAddress(form.findViewById<EditText>(R.id.setupServer).text.toString())
                val code = form.findViewById<EditText>(R.id.setupCode).text.toString()
                when {
                    address == null -> toast(getString(R.string.tools_bad_server))
                    code.isBlank() -> toast(getString(R.string.connect_bad_code))
                    else -> confirmSetup(Pairing.Invite(address, code))
                }
            }.show()
    }

    /** A setup code can come from anyone, so name the server and what it will be able to do. */
    private fun confirmSetup(invite: Pairing.Invite) {
        val replaces = if (server.isConfigured || toolsServer.token != null) "\n\n" + getString(R.string.connect_replaces) else ""
        AlertDialog.Builder(this).setTitle(R.string.connect_title)
            .setMessage(getString(R.string.connect_message, invite.server.removePrefix("https://")) + replaces)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.connect_do) { _, _ -> setUp(invite) }
            .show()
    }

    private fun setUp(invite: Pairing.Invite) = whileWaiting(R.string.connect_busy, {
        // Saved at once: the code works only once, and the key is never shown again.
        Setup.redeem(invite.server, invite.code).also { server.host = it.url; server.token = it.key; server.model = it.models.first() }
    }) { settings ->
        showServer()
        if (settings.models.size == 1) pairAfterSetup(settings) else {
            AlertDialog.Builder(this).setTitle(R.string.connect_model).setCancelable(false)
                .setItems(settings.models.toTypedArray()) { _, i ->
                    server.model = settings.models[i]
                    showServer()
                    pairAfterSetup(settings)
                }.show()
        }
    }

    private fun pairAfterSetup(settings: Setup.Settings) {
        val tools = settings.tools ?: return setupDone(getString(R.string.connect_done_talk))
        whileWaiting(R.string.tools_pairing, {
            toolsServer.save(Pairing.pair(tools.server, tools.code))
            toolsServer.useServer = true
            webhook.enabled = true
        }, onProblem = { problem ->
            AlertDialog.Builder(this).setMessage(getString(R.string.connect_half, problem))
                .setNegativeButton(R.string.connect_later, null)
                .setPositiveButton(R.string.connect_again) { _, _ -> pairAfterSetup(settings) }
                .show()
        }) {
            showing = true
            findViewById<Switch>(R.id.toolsEnabled).isChecked = true
            findViewById<RadioGroup>(R.id.toolsRoute).check(R.id.routeServer)
            showing = false
            findViewById<EditText>(R.id.toolsServer).setText(tools.server.removePrefix("https://"))
            restartTools()
            refreshToolsServer()
            setupDone(getString(R.string.connect_done))
        }
    }

    private fun setupDone(message: String) {
        AlertDialog.Builder(this).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
    }

    /** Otherwise Save would put back what the fields still show. */
    private fun showServer() {
        findViewById<EditText>(R.id.host).setText(server.host)
        findViewById<EditText>(R.id.model).setText(server.model)
        findViewById<EditText>(R.id.token).setText(server.token)
    }

    /** Run [work] in the background behind a message. The screen can't turn meanwhile, which would lose the answer. */
    private fun <T> whileWaiting(message: Int, work: () -> T, onProblem: (String) -> Unit = ::setupDone, then: (T) -> Unit) {
        val before = requestedOrientation
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        val waiting = AlertDialog.Builder(this).setMessage(message).setCancelable(false).show()
        Thread {
            val result = runCatching(work)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                waiting.dismiss()
                requestedOrientation = before
                result.onSuccess(then).onFailure {
                    onProblem(if (it is Pairing.PairingException) it.message!! else getString(R.string.connect_not_stored, it.javaClass.simpleName))
                }
            }
        }.start()
    }

    // ---- Device tools through a tools server ----

    private fun wireToolsServer() {
        val route = findViewById<RadioGroup>(R.id.toolsRoute)
        route.check(if (toolsServer.useServer) R.id.routeServer else R.id.routeWebhook)
        route.setOnCheckedChangeListener { _, id ->
            if (showing) return@setOnCheckedChangeListener
            toolsServer.useServer = id == R.id.routeServer
            restartTools()
            refreshToolsServer()
        }
        val server = findViewById<EditText>(R.id.toolsServer)
        val code = findViewById<EditText>(R.id.pairingCode)
        server.setText(toolsServer.server?.removePrefix("https://"))
        findViewById<Button>(R.id.scanPairing).setOnClickListener { scan(R.string.tools_scan_prompt) }
        findViewById<Button>(R.id.pair).setOnClickListener {
            val address = Pairing.serverAddress(server.text.toString())
            when {
                address == null -> toast(getString(R.string.tools_bad_server))
                code.text.isBlank() -> toast(getString(R.string.tools_bad_code))
                else -> confirmPairing(Pairing.Invite(address, code.text.toString()))
            }
        }
        findViewById<Button>(R.id.unpair).setOnClickListener {
            AlertDialog.Builder(this).setTitle(R.string.tools_unpair).setMessage(R.string.tools_unpair_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.tools_unpair) { _, _ -> toolsServer.forget(); restartTools(); refreshToolsServer() }
                .show()
        }
        refreshToolsServer()
    }

    /** A pairing code can come from anyone, so name the server and what it will be able to do. */
    private fun confirmPairing(invite: Pairing.Invite) {
        AlertDialog.Builder(this).setTitle(R.string.tools_pair_title)
            .setMessage(getString(R.string.tools_pair_message, invite.server.removePrefix("https://")))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.tools_pair) { _, _ -> pair(invite) }
            .show()
    }

    private fun pair(invite: Pairing.Invite) {
        toast(getString(R.string.tools_pairing))
        Thread {
            val problem = try {
                toolsServer.save(Pairing.pair(invite.server, invite.code))
                null
            } catch (e: Pairing.PairingException) {
                e.message
            } catch (e: Exception) {
                "Couldn't store the pairing securely: ${e.javaClass.simpleName}"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (problem != null) {
                    AlertDialog.Builder(this).setMessage(problem).setPositiveButton(android.R.string.ok, null).show()
                    return@runOnUiThread
                }
                findViewById<EditText>(R.id.pairingCode).text.clear()
                findViewById<EditText>(R.id.toolsServer).setText(invite.server.removePrefix("https://"))
                restartTools()
                refreshToolsServer()
            }
        }.start()
    }

    /** Apply a change to whether or how Hermes reaches this phone. */
    private fun restartTools() {
        WebhookService.stop(this)
        startTools()
    }

    private fun startTools() {
        val ready = !toolsServer.useServer || toolsServer.token != null
        if (webhook.enabled && ready) WebhookService.start(this)
    }

    /** Start what should be on but isn't, such as after an update. Does nothing for what is running. */
    private fun restoreServices() {
        if (wake.enabled && granted(Manifest.permission.RECORD_AUDIO)) WakeWordService.start(this)
        startTools()
    }

    private fun refreshToolsServer() {
        val useServer = toolsServer.useServer
        findViewById<View>(R.id.webhookPanel).visibility = if (useServer) View.GONE else View.VISIBLE
        findViewById<View>(R.id.serverPanel).visibility = if (useServer) View.VISIBLE else View.GONE
        if (!useServer) return
        val paired = toolsServer.token != null
        val host = toolsServer.server?.removePrefix("https://")
        val lost = ToolsLink.state in listOf(DeviceChannel.State.REMOVED, DeviceChannel.State.REPLACED, DeviceChannel.State.CERTIFICATE_REFUSED)
        findViewById<View>(R.id.pairForm).visibility = if (!paired || lost) View.VISIBLE else View.GONE
        findViewById<View>(R.id.unpair).visibility = if (paired) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.toolsLinkStatus).text = if (!paired) getString(R.string.tools_not_paired) else when (ToolsLink.state) {
            DeviceChannel.State.CONNECTED -> getString(
                if (ToolsLink.clientVerified) R.string.tools_link_verified else R.string.tools_link_connected, host, toolsServer.name)
            DeviceChannel.State.CERTIFICATE_REFUSED -> getString(R.string.tools_link_certificate, host)
            DeviceChannel.State.CONNECTING -> getString(R.string.tools_link_connecting, host)
            DeviceChannel.State.REMOVED -> getString(R.string.tools_link_removed, host)
            DeviceChannel.State.REPLACED -> getString(R.string.tools_link_replaced)
            DeviceChannel.State.STOPPED -> getString(R.string.tools_link_off, host)
        }
        // Also when it was refused: that's when an admin needs it most.
        val certificate = if (paired) runCatching { PhoneCertificate(this).details() }.getOrNull() else null
        findViewById<TextView>(R.id.phoneCertificate).apply {
            visibility = if (certificate == null) View.GONE else View.VISIBLE
            text = certificate?.run {
                getString(R.string.tools_certificate, name, serial, issuer, java.text.DateFormat.getDateInstance().format(expires))
            }
        }
    }

    // ---- Setup & permissions checklist (Phase 6) ----

    private fun wireSetupChecklist() {
        findViewById<Button>(R.id.setupAssistantBtn).setOnClickListener {
            // The system assistant picker sets BOTH the role and voice_interaction_service (the
            // latter is what makes the wake listener auto-restart at boot — see DEVELOPMENT_PLAN).
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                assistantRequestedAt = SystemClock.elapsedRealtime()
                requestAssistantRole.launch(rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
            } else {
                openAssistantSettings()
            }
        }
        findViewById<Button>(R.id.setupMicBtn).setOnClickListener {
            requestOrInform(Manifest.permission.RECORD_AUDIO)
        }
        findViewById<Button>(R.id.setupNotifBtn).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestOrInform(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        findViewById<Button>(R.id.setupToolsBtn).setOnClickListener {
            val missing = TOOL_PERMS.filter { !granted(it) }
            if (missing.isEmpty()) toast(getString(R.string.status_granted))
            else requestPerms.launch(missing.toTypedArray())
        }
        findViewById<Button>(R.id.overlayGrant).setOnClickListener {
            if (Settings.canDrawOverlays(this)) toast(getString(R.string.status_granted))
            else startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
            )
        }
        findViewById<Button>(R.id.batteryGrant).setOnClickListener {
            if (isIgnoringBatteryOptimizations()) {
                toast(getString(R.string.status_granted))
            } else {
                val direct = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"),
                )
                if (direct.resolveActivity(packageManager) != null) startActivity(direct)
                else startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        findViewById<Button>(R.id.calendarGrant).setOnClickListener { requestPerms.launch(CALENDAR_PERMS) }
        findViewById<Button>(R.id.notifAccessGrant).setOnClickListener {
            val ours = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, NotificationAccess.component(this).flattenToString())
            runCatching { startActivity(ours) }
                .onFailure { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        findViewById<Button>(R.id.controlGrant).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.controlAppsChoose).setOnClickListener { chooseControlApps() }
        findViewById<Switch>(R.id.sendPictures).apply {
            isChecked = WebhookConfig(context).sendPictures
            setOnCheckedChangeListener { _, on -> WebhookConfig(context).sendPictures = on }
        }
        findViewById<Switch>(R.id.readScreen).apply {
            isChecked = WebhookConfig(context).readScreen
            setOnCheckedChangeListener { _, on -> WebhookConfig(context).readScreen = on }
        }
        refreshSetup()
    }

    /** Request a single runtime permission via the system dialog (no-op if already granted). */
    private fun requestOrInform(permission: String) {
        if (granted(permission)) { toast(getString(R.string.status_granted)); return }
        requestPerms.launch(arrayOf(permission))
    }

    private fun refreshSetup() {
        // Digital assistant: green only when our VoiceInteractionService is actually bound
        // (voice_interaction_service), since the role alone doesn't survive-restart the listener.
        val assistantStatus = findViewById<TextView?>(R.id.setupAssistantStatus) ?: return
        val assistantBtn = findViewById<Button>(R.id.setupAssistantBtn)
        val state = assistantState()
        assistantStatus.text = getString(
            when (state) {
                AssistantState.BOUND -> R.string.assistant_ok
                AssistantState.NOT_STARTED -> R.string.assistant_not_started
                AssistantState.ROLE_ONLY -> R.string.assistant_partial
                AssistantState.NONE -> R.string.assistant_missing
            },
        )
        assistantStatus.setDone(state == AssistantState.BOUND)
        // Choosing it again does nothing when it's already chosen; only a restart of the phone helps then.
        assistantBtn.isEnabled = state == AssistantState.ROLE_ONLY || state == AssistantState.NONE

        bindRow(R.id.setupMicStatus, R.id.setupMicBtn, granted(Manifest.permission.RECORD_AUDIO))
        val notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            granted(Manifest.permission.POST_NOTIFICATIONS)
        bindRow(R.id.setupNotifStatus, R.id.setupNotifBtn, notifOk)
        bindRow(R.id.setupToolsStatus, R.id.setupToolsBtn, TOOL_PERMS.all { granted(it) })
        bindRow(R.id.overlayStatus, R.id.overlayGrant, Settings.canDrawOverlays(this))
        bindRow(R.id.batteryStatus, R.id.batteryGrant, isIgnoringBatteryOptimizations())
        bindRow(R.id.calendarStatus, R.id.calendarGrant, CALENDAR_PERMS.all { granted(it) }, R.string.calendar_optional)
        bindRow(R.id.notifAccessStatus, R.id.notifAccessGrant, NotificationAccess.allowed(this), R.string.notif_access_optional)
        bindRow(R.id.controlStatus, R.id.controlGrant, ScreenControl.allowed(this), R.string.control_optional)
        val chosen = WebhookConfig(this).controlApps
        findViewById<TextView>(R.id.controlAppsStatus).apply {
            text = ScreenControl.choices(context).filter { it.first in chosen }.joinToString(", ") { it.second }.ifEmpty { getString(R.string.control_apps_none) }
            setTextColor(ContextCompat.getColor(context, R.color.status_optional))
        }
    }

    private fun chooseControlApps() {
        val apps = ScreenControl.choices(this)
        val chosen = WebhookConfig(this).controlApps.toMutableSet()
        AlertDialog.Builder(this).setTitle(R.string.control_apps_title)
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), BooleanArray(apps.size) { apps[it].first in chosen }) { _, i, on ->
                if (on) chosen.add(apps[i].first) else chosen.remove(apps[i].first)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                WebhookConfig(this).controlApps = chosen intersect apps.map { it.first }.toSet()
                refreshSetup()
            }.show()
    }

    /** Set a checklist row's status text + button enablement from a granted flag. [optional] says what it's for, if it isn't required. */
    private fun bindRow(statusId: Int, buttonId: Int, ok: Boolean, optional: Int? = null) {
        findViewById<TextView>(statusId).apply {
            text = getString(if (ok) R.string.status_granted else optional ?: R.string.status_missing)
            if (ok || optional == null) setDone(ok) else setTextColor(ContextCompat.getColor(context, R.color.status_optional))
        }
        findViewById<Button>(buttonId).isEnabled = !ok
    }

    /** Green when done, amber when something is left to do. */
    private fun TextView.setDone(ok: Boolean) =
        setTextColor(ContextCompat.getColor(context, if (ok) R.color.status_done else R.color.status_to_do))

    private enum class AssistantState { BOUND, NOT_STARTED, ROLE_ONLY, NONE }

    /**
     * BOUND = our VoiceInteractionService is the active one (auto-restarts at boot). NOT_STARTED = it is
     * chosen, but Android hasn't started it, which can happen after an update.
     */
    private fun assistantState(): AssistantState {
        val vis = runCatching {
            Settings.Secure.getString(contentResolver, "voice_interaction_service")
        }.getOrNull()
        val ours = "$packageName/.voice.AssistantInteractionService"
        if (vis != null && (vis == ours || vis.startsWith("$packageName/"))) {
            if (AssistantInteractionService.ready) return AssistantState.BOUND
            val age = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
            if (age > ASSISTANT_START_MS) return AssistantState.NOT_STARTED
            // The app itself has only just started, so give Android a moment and look again.
            window.decorView.postDelayed({ if (!isDestroyed) refreshSetup() }, ASSISTANT_START_MS)
            return AssistantState.BOUND
        }
        val roleHeld = getSystemService(RoleManager::class.java)
            ?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        // If the secure setting is unreadable, treat a held role as bound (selecting via the
        // picker sets both); only show "partial" when we positively read a different/empty value.
        return when {
            roleHeld && vis == null -> AssistantState.BOUND
            roleHeld -> AssistantState.ROLE_ONLY
            else -> AssistantState.NONE
        }
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    /**
     * Run an import on a background thread; on success switch to custom mode and reload. [label] is
     * the user-facing name of the model (picked filename or URL leaf), persisted for the status line
     * since the file itself is stored under the generic [WakeModelStore.CUSTOM_NAME].
     */
    private fun importCustom(label: String?, action: () -> WakeModelStore.ImportResult) {
        toast(getString(R.string.wake_importing))
        Thread {
            val result = action()
            runOnUiThread {
                if (result.ok) {
                    wake.mode = WakeConfig.MODE_CUSTOM
                    wake.customName = WakeModelStore.CUSTOM_NAME
                    wake.customLabel = label
                    findViewById<RadioGroup>(R.id.wakeMode).check(R.id.rbCustom)
                    refreshWakeStatus()
                    if (wake.enabled) WakeWordService.reload(this)
                    toast(getString(R.string.wake_imported))
                } else {
                    toast(result.error ?: "Import failed")
                }
            }
        }.start()
    }

    private fun refreshWakeStatus() {
        val status = findViewById<TextView>(R.id.wakeStatus)
        if (wake.customName == null) {
            status.text = getString(R.string.wake_no_custom)
            return
        }
        // Show what's actually loaded: the original name (if recorded), plus size + import date read
        // off the stored file so the line reflects the real on-disk model, not just a saved flag.
        val name = wake.customLabel ?: getString(R.string.wake_custom_unnamed)
        val file = java.io.File(store.customDir, WakeModelStore.CUSTOM_NAME)
        status.text = if (file.exists()) {
            val kb = (file.length() + 512) / 1024
            val date = android.text.format.DateFormat.getDateFormat(this).format(java.util.Date(file.lastModified()))
            getString(R.string.wake_custom_active_named, name, kb, date)
        } else {
            // Flagged custom but the file is gone (cleared data / failed copy) — surface it.
            getString(R.string.wake_custom_missing, name)
        }
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /** Best-effort human name for a model URL: the last non-empty path segment. */
    private fun urlLeaf(url: String): String? =
        url.substringBefore('?').trimEnd('/').substringAfterLast('/').ifBlank { null }

    /** Reflect the location share/permission state in the Location section status line. */
    private fun refreshLocationStatus() {
        val status = findViewById<TextView?>(R.id.locationStatus) ?: return
        val ok = LOCATION_PERMS.any { granted(it) }
        status.text = when {
            !location.enabled -> "Off — not shared"
            ok -> "On — " + if (location.precise) "precise" else "approximate (~1 km)"
            else -> "On — needs location permission (tap Grant)"
        }
    }

    private fun thresholdText(progress: Int) = "Detection threshold: %.2f".format(progress / 100f)

    private fun vadThresholdText(progress: Int) = "VAD speech threshold: %.2f".format(progress / 100f)

    /** Attach a progress listener that just reports the current value (used for label updates). */
    private fun onSeek(sb: SeekBar, onChange: (Int) -> Unit) {
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) = onChange(p)
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
    }

    /** Show the VPN-aware webhook base URL Hermes should target, with which path is active. */
    private fun refreshToolsUrl() {
        val view = findViewById<TextView?>(R.id.toolsUrl) ?: return
        val addr = WebhookEndpoint.resolve(this)
        view.text = if (addr == null) {
            "No reachable address (connect Wi-Fi or VPN)"
        } else {
            val via = if (addr.viaVpn) "via VPN" else "via LAN"
            "http://${addr.ip}:${webhook.port}  ($via)"
        }
    }

    /** Refresh the displayed address when connectivity changes (roaming between LAN and VPN). */
    private fun watchNetworkChanges() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = runOnUiThread { refreshToolsUrl() }
            override fun onLost(network: Network) = runOnUiThread { refreshToolsUrl() }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
            .onSuccess { netCallback = cb }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(getString(R.string.copied))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private companion object {
        const val ASSISTANT_START_MS = 5_000L
        const val REFUSED_AT_ONCE_MS = 1_000L

        // Pre-granted in onboarding because device-tool webhooks have no Activity to prompt from.
        val TOOL_PERMS = arrayOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
        )
        val CALENDAR_PERMS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        // Requested when the user opts into location sharing (FINE; OS may downgrade to coarse).
        val LOCATION_PERMS = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
    }
}
