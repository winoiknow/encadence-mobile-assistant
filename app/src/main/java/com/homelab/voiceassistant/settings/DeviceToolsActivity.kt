package com.homelab.voiceassistant.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.config.ToolsServerConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.DeviceChannel
import com.homelab.voiceassistant.tools.Pairing
import com.homelab.voiceassistant.tools.ScreenControl
import com.homelab.voiceassistant.tools.ToolsLink
import com.homelab.voiceassistant.tools.WebhookEndpoint

/** How the assistant reaches this phone's tools, which apps it may control, and autopilot. */
class DeviceToolsActivity : Page(R.layout.page_tools, R.string.tools_section) {
    private val webhook by lazy { WebhookConfig(this) }
    private val toolsServer by lazy { ToolsServerConfig(this) }
    private lateinit var connecting: Connecting
    private var showing = false
    private var watching: ConnectivityManager.NetworkCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connecting = Connecting(this) {
            findViewById<EditText>(R.id.pairingCode).text.clear()
            findViewById<EditText>(R.id.toolsServer).setText(toolsServer.server?.removePrefix("https://"))
            refresh()
        }
        row(R.id.toolsEnabled).onSwitch { webhook.enabled = it; PhoneSetup.restartTools(this); refresh() }
        findViewById<RadioGroup>(R.id.toolsRoute).setOnCheckedChangeListener { _, id ->
            val useServer = id == R.id.routeServer
            if (showing || useServer == toolsServer.useServer) return@setOnCheckedChangeListener
            toolsServer.useServer = useServer
            PhoneSetup.restartTools(this)
            refresh()
        }

        // Through a tools server
        findViewById<EditText>(R.id.toolsServer).setText(toolsServer.server?.removePrefix("https://"))
        findViewById<View>(R.id.scanPairing).setOnClickListener { connecting.scan(R.string.tools_scan_prompt) }
        findViewById<View>(R.id.pair).setOnClickListener {
            val address = Pairing.serverAddress(findViewById<EditText>(R.id.toolsServer).text.toString())
            val code = findViewById<EditText>(R.id.pairingCode).text.toString()
            when {
                address == null -> toast(R.string.tools_bad_server)
                code.isBlank() -> toast(R.string.tools_bad_code)
                else -> connecting.confirmPairing(Pairing.Invite(address, code))
            }
        }
        findViewById<View>(R.id.unpair).setOnClickListener {
            AlertDialog.Builder(this).setTitle(R.string.tools_unpair).setMessage(R.string.tools_unpair_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.tools_unpair) { _, _ -> toolsServer.forget(); PhoneSetup.restartTools(this); refresh() }
                .show()
        }

        // Through the webhook
        findViewById<TextView>(R.id.toolsToken).setOnClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("device token", webhook.token))
            toast(R.string.copied)
        }
        findViewById<View>(R.id.regenToken).setOnClickListener {
            webhook.regenerateToken()
            PhoneSetup.restartTools(this)
            refresh()
            toast(R.string.tools_regenerated)
        }

        row(R.id.controlApps).button.setOnClickListener { chooseApps() }
        row(R.id.autopilot).onSwitch { on -> if (on) warnAboutAutopilot() else webhook.sendPictures = false }
    }

    override fun onResume() {
        super.onResume()
        ToolsLink.onChange = { runOnUiThread { refresh() } }
        refresh()
        // The phone's address changes when it moves between Wi-Fi and VPN.
        watching = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = runOnUiThread { refresh() }
            override fun onLost(network: Network) = runOnUiThread { refresh() }
        }.also { runCatching { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(it) } }
    }

    override fun onPause() {
        super.onPause()
        ToolsLink.onChange = null
        watching?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        watching = null
    }

    private fun row(id: Int) = findViewById<SettingRow>(id)

    private fun refresh() {
        val useServer = toolsServer.useServer
        row(R.id.toolsEnabled).isOn = webhook.enabled
        showing = true
        findViewById<RadioGroup>(R.id.toolsRoute).check(if (useServer) R.id.routeServer else R.id.routeWebhook)
        showing = false
        findViewById<View>(R.id.webhookPanel).isVisible = !useServer
        findViewById<View>(R.id.serverPanel).isVisible = useServer
        if (useServer) showToolsServer() else showWebhook()

        val chosen = webhook.controlApps
        row(R.id.controlApps).show(
            if (!ScreenControl.allowed(this)) getString(R.string.control_apps_first)
            else ScreenControl.choices(this).filter { it.first in chosen }.joinToString(", ") { it.second }.ifEmpty { getString(R.string.control_apps_none) },
        )
        row(R.id.autopilot).isOn = webhook.sendPictures
    }

    private fun showWebhook() {
        val address = WebhookEndpoint.resolve(this)
        findViewById<TextView>(R.id.toolsUrl).text =
            if (address == null) getString(R.string.tools_no_address)
            else "http://${address.ip}:${webhook.port}  (${if (address.viaVpn) "via VPN" else "via LAN"})"
        findViewById<TextView>(R.id.toolsToken).text = webhook.token
    }

    private fun showToolsServer() {
        val paired = toolsServer.token != null
        val host = toolsServer.server?.removePrefix("https://")
        val state = ToolsLink.state
        val lost = state in listOf(DeviceChannel.State.REMOVED, DeviceChannel.State.REPLACED, DeviceChannel.State.CERTIFICATE_REFUSED)
        findViewById<View>(R.id.pairForm).isVisible = !paired || lost
        findViewById<View>(R.id.unpair).isVisible = paired
        findViewById<TextView>(R.id.toolsLinkStatus).apply {
            text = if (!paired) getString(R.string.tools_not_paired) else when (state) {
                DeviceChannel.State.CONNECTED -> getString(
                    if (ToolsLink.clientVerified) R.string.tools_link_verified else R.string.tools_link_connected, host, toolsServer.name)
                DeviceChannel.State.CERTIFICATE_REFUSED -> getString(R.string.tools_link_certificate, host)
                DeviceChannel.State.CONNECTING -> getString(R.string.tools_link_connecting, host)
                DeviceChannel.State.REMOVED -> getString(R.string.tools_link_removed, host)
                DeviceChannel.State.REPLACED -> getString(R.string.tools_link_replaced)
                DeviceChannel.State.STOPPED -> getString(R.string.tools_link_off, host)
            }
            setTextColor(ContextCompat.getColor(context, when {
                paired && lost -> R.color.status_failed
                paired && state == DeviceChannel.State.CONNECTED -> R.color.status_done
                else -> R.color.status_optional
            }))
        }
    }

    private fun chooseApps() {
        val apps = ScreenControl.choices(this)
        val chosen = webhook.controlApps.toMutableSet()
        AlertDialog.Builder(this).setTitle(R.string.control_apps_title)
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), BooleanArray(apps.size) { apps[it].first in chosen }) { _, i, on ->
                if (on) chosen.add(apps[i].first) else chosen.remove(apps[i].first)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> webhook.controlApps = chosen intersect apps.map { it.first }.toSet(); refresh() }
            .show()
    }

    /** It stays off unless the person agrees, also if they tap next to the warning or turn the phone. */
    private fun warnAboutAutopilot() {
        row(R.id.autopilot).isOn = false
        val title = SpannableString(getString(R.string.autopilot_warning_title)).apply {
            setSpan(ForegroundColorSpan(ContextCompat.getColor(this@DeviceToolsActivity, R.color.status_failed)), 0, length, 0)
        }
        AlertDialog.Builder(this).setTitle(title).setMessage(R.string.autopilot_warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.autopilot_agree) { _, _ -> webhook.sendPictures = true; row(R.id.autopilot).isOn = true }
            .show()
    }
}
