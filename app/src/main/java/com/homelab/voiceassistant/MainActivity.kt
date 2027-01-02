package com.homelab.voiceassistant

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.PopupWindow
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.homelab.voiceassistant.config.PhoneCertificate
import com.homelab.voiceassistant.config.ServerConfig
import com.homelab.voiceassistant.realtime.ServerCheck
import com.homelab.voiceassistant.settings.Connecting
import com.homelab.voiceassistant.settings.DeviceToolsActivity
import com.homelab.voiceassistant.settings.PermissionsActivity
import com.homelab.voiceassistant.settings.PhoneSetup
import com.homelab.voiceassistant.settings.ServerActivity
import com.homelab.voiceassistant.settings.TuningActivity
import com.homelab.voiceassistant.settings.WakeWordActivity
import com.homelab.voiceassistant.settings.matchSystemBars
import com.homelab.voiceassistant.settings.open
import com.homelab.voiceassistant.settings.openWeb
import java.text.DateFormat

/** The start screen: connect this phone, see whether that works, and open the settings. */
class MainActivity : AppCompatActivity() {
    private val server by lazy { ServerConfig(this) }
    private lateinit var connecting: Connecting
    private var check: ServerCheck? = null
    private var menu: PopupWindow? = null
    private var watching: ConnectivityManager.NetworkCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        matchSystemBars()
        connecting = Connecting(this, ::refresh)
        findViewById<TextView>(R.id.version).text = getString(R.string.version, BuildConfig.VERSION_NAME)
        findViewById<View>(R.id.scanSetup).setOnClickListener { connecting.scan(R.string.connect_scan_prompt) }
        findViewById<View>(R.id.typeSetup).setOnClickListener { connecting.typeSetup() }
        findViewById<View>(R.id.serverCard).setOnClickListener { checkServer() }
        findViewById<View>(R.id.toDo).setOnClickListener { open<PermissionsActivity>() }
        findViewById<View>(R.id.settingsButton).setOnClickListener(::showMenu)
        findViewById<View>(R.id.license).setOnClickListener { openWeb("$REPOSITORY/blob/main/LICENSE") }
        findViewById<View>(R.id.feedback).setOnClickListener { openWeb("$REPOSITORY/issues/new") }
    }

    override fun onResume() {
        super.onResume()
        PhoneSetup.startServices(this)
        refresh()
        watchNetwork()
    }

    override fun onPause() {
        super.onPause()
        menu?.dismiss()
        watching?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        watching = null
        check?.cancel()
        check = null
    }

    private fun refresh() {
        findViewById<TextView>(R.id.endpoint).text = server.host.ifBlank { getString(R.string.server_none) }
        findViewById<View>(R.id.modelLabel).isVisible = server.model.isNotBlank()
        findViewById<TextView>(R.id.model).apply { text = server.model; isVisible = server.model.isNotBlank() }
        val certificate = runCatching { PhoneCertificate(this).details() }.getOrNull()
        findViewById<TextView>(R.id.certificate).text = certificate?.run {
            getString(R.string.certificate_details, name, serial, issuer, DateFormat.getDateInstance().format(expires))
        } ?: getString(R.string.certificate_none)
        checkServer()
        showToDo()
        if (!PhoneSetup.assistantSettled) window.decorView.postDelayed({ if (!isDestroyed) showToDo() }, PhoneSetup.ASSISTANT_START_MS)
    }

    /** Only there when something is left to do, since the permissions are on a page of their own. */
    private fun showToDo() = findViewById<TextView>(R.id.toDo).run {
        isVisible = !PhoneSetup.complete(context)
        setText(
            if (PhoneSetup.assistant(context) == PhoneSetup.Assistant.NOT_STARTED) R.string.assistant_not_started_home
            else R.string.permissions_missing,
        )
    }

    private fun checkServer() {
        check?.cancel()
        check = null
        if (!server.isConfigured) return showStatus(R.string.server_not_set, R.color.status_optional)
        showStatus(R.string.server_checking, R.color.status_optional)
        check = ServerCheck(server.host, server.model, server.token, PhoneCertificate(this)) { result ->
            check = null
            when (result) {
                ServerCheck.Result.CONNECTED -> showStatus(R.string.server_connected, R.color.status_done)
                ServerCheck.Result.FULL -> showStatus(R.string.server_full, R.color.status_to_do)
                ServerCheck.Result.UNREACHABLE -> showStatus(R.string.server_unreachable, R.color.status_failed)
                ServerCheck.Result.KEY -> showStatus(R.string.server_key, R.color.status_failed)
                ServerCheck.Result.MODEL -> showStatus(R.string.server_model, R.color.status_failed)
                ServerCheck.Result.CERTIFICATE -> showStatus(R.string.server_certificate, R.color.status_failed)
            }
        }.also { it.start() }
    }

    private fun showStatus(text: Int, color: Int) = findViewById<TextView>(R.id.serverStatus).run {
        this.text = getString(R.string.server_status, getString(text))
        setTextColor(ContextCompat.getColor(context, color))
    }

    /** Check again when the phone moves to another network while this screen is open. */
    private fun watchNetwork() {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val start = manager.activeNetwork
        watching = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = start
            override fun onAvailable(network: Network) = changed(network)
            override fun onLost(network: Network) = changed(null)
            private fun changed(network: Network?) = runOnUiThread {
                if (network != current && watching === this) { current = network; checkServer() }
            }
        }.also { runCatching { manager.registerDefaultNetworkCallback(it) } }
    }

    /** The menu opens upward from its button. Back, or a tap next to it, closes it. */
    private fun showMenu(button: View) {
        val list = layoutInflater.inflate(R.layout.menu, null)
        val popup = PopupWindow(list, WRAP_CONTENT, WRAP_CONTENT, true)
        fun entry(id: Int, go: () -> Unit) = list.findViewById<View>(id).setOnClickListener { popup.dismiss(); go() }
        entry(R.id.menuPermissions) { open<PermissionsActivity>() }
        entry(R.id.menuServer) { open<ServerActivity>() }
        entry(R.id.menuWake) { open<WakeWordActivity>() }
        entry(R.id.menuTuning) { open<TuningActivity>() }
        entry(R.id.menuTools) { open<DeviceToolsActivity>() }
        popup.elevation = 8 * resources.displayMetrics.density
        popup.setOnDismissListener { menu = null }
        menu = popup
        val at = IntArray(2).also(button::getLocationInWindow)
        list.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        popup.height = minOf(list.measuredHeight, at[1]) // in landscape it may have to scroll
        popup.showAtLocation(button, Gravity.BOTTOM or Gravity.START, at[0], window.decorView.height - at[1])
    }

    private companion object {
        const val REPOSITORY = "https://github.com/winoiknow/encadence-mobile-assistant"
    }
}
