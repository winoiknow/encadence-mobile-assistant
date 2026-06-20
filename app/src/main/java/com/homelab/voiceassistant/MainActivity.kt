package com.homelab.voiceassistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.homelab.voiceassistant.config.ServerConfig
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.WebhookService
import com.homelab.voiceassistant.wake.WakeModelStore
import com.homelab.voiceassistant.wake.WakeWordService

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

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCustom { store.importFromUri(uri, displayName(uri)) }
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
        refreshWakeStatus()

        findViewById<Button>(R.id.importUrl).setOnClickListener {
            val u = url.text.toString().trim()
            if (u.isEmpty()) { toast("Enter a model URL first"); return@setOnClickListener }
            importCustom { store.downloadFromUrl(u) }
        }
        findViewById<Button>(R.id.pickFile).setOnClickListener {
            pickFile.launch(arrayOf("*/*"))
        }

        // Device tools (webhooks)
        val toolsEnabled = findViewById<Switch>(R.id.toolsEnabled)
        val toolsUrl = findViewById<TextView>(R.id.toolsUrl)
        val toolsToken = findViewById<TextView>(R.id.toolsToken)
        toolsUrl.text = webhookBaseUrl()
        toolsToken.text = webhook.token
        toolsEnabled.isChecked = webhook.enabled
        toolsEnabled.setOnCheckedChangeListener { _, checked ->
            webhook.enabled = checked
            if (checked) WebhookService.start(this) else WebhookService.stop(this)
            toast(if (checked) "Device tools on" else "Device tools off")
        }
        toolsToken.setOnClickListener { copyToClipboard("device token", webhook.token) }
        findViewById<Button>(R.id.regenToken).setOnClickListener {
            toolsToken.text = webhook.regenerateToken()
            if (webhook.enabled) { WebhookService.stop(this); WebhookService.start(this) }
            toast("Token regenerated")
        }

        // Turn indicator overlay permission
        val overlayStatus = findViewById<TextView>(R.id.overlayStatus)
        refreshOverlayStatus(overlayStatus)
        findViewById<Button>(R.id.overlayGrant).setOnClickListener {
            if (Settings.canDrawOverlays(this)) {
                toast(getString(R.string.overlay_granted))
            } else {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    ),
                )
            }
        }

        // Background reliability — exempt the always-on listener from battery optimization.
        val batteryStatus = findViewById<TextView>(R.id.batteryStatus)
        refreshBatteryStatus(batteryStatus)
        findViewById<Button>(R.id.batteryGrant).setOnClickListener {
            if (isIgnoringBatteryOptimizations()) {
                toast(getString(R.string.battery_granted))
            } else {
                // Direct opt-out prompt (allowed for an always-on assistant); falls back to the
                // battery-optimization settings list if no app handles the direct intent.
                val direct = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"),
                )
                if (direct.resolveActivity(packageManager) != null) {
                    startActivity(direct)
                } else {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }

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
            if (wake.enabled) WakeWordService.reload(this) else WakeWordService.stop(this)
            toast(getString(R.string.saved))
        }
    }

    override fun onResume() {
        super.onResume()
        // Reflect grants the user may have just toggled in system Settings.
        findViewById<TextView?>(R.id.overlayStatus)?.let { refreshOverlayStatus(it) }
        findViewById<TextView?>(R.id.batteryStatus)?.let { refreshBatteryStatus(it) }
    }

    private fun refreshOverlayStatus(status: TextView) {
        status.text = getString(
            if (Settings.canDrawOverlays(this)) R.string.overlay_granted
            else R.string.overlay_not_granted,
        )
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun refreshBatteryStatus(status: TextView) {
        status.text = getString(
            if (isIgnoringBatteryOptimizations()) R.string.battery_granted
            else R.string.battery_not_granted,
        )
    }

    /** Run an import on a background thread; on success switch to custom mode and reload. */
    private fun importCustom(action: () -> WakeModelStore.ImportResult) {
        toast(getString(R.string.wake_importing))
        Thread {
            val result = action()
            runOnUiThread {
                if (result.ok) {
                    wake.mode = WakeConfig.MODE_CUSTOM
                    wake.customName = WakeModelStore.CUSTOM_NAME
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
        val hasCustom = wake.customName != null
        status.text = getString(if (hasCustom) R.string.wake_custom_active else R.string.wake_no_custom)
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun thresholdText(progress: Int) = "Detection threshold: %.2f".format(progress / 100f)

    private fun webhookBaseUrl(): String = "http://${deviceIpv4() ?: "0.0.0.0"}:${webhook.port}"

    /** First site-local IPv4 (the LAN address Hermes should target). */
    private fun deviceIpv4(): String? =
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(getString(R.string.copied))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
