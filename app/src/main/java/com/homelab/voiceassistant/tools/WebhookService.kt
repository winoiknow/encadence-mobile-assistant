package com.homelab.voiceassistant.tools

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.BuildConfig
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.config.PhoneCertificate
import com.homelab.voiceassistant.config.ToolsServerConfig
import com.homelab.voiceassistant.config.WebhookConfig

/**
 * Foreground service that lets Hermes run phone actions, in one of two ways ([ToolsServerConfig.useServer]):
 * the [WebhookServer] on this phone, or a [DeviceChannel] out to the device tools server. Always-on while
 * enabled. Started from a permitted starter (VoiceInteractionService.onReady or an Activity).
 */
class WebhookService : Service() {
    private var server: WebhookServer? = null
    private var channel: DeviceChannel? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        val started = if (ToolsServerConfig(this).useServer) startChannel() else startWebhook()
        if (!started) stopSelf()
        return if (started) START_STICKY else START_NOT_STICKY
    }

    private fun startWebhook(): Boolean {
        stopChannel()
        if (server != null) return true
        val cfg = WebhookConfig(this)
        val s = WebhookServer(cfg.port, cfg.token, ToolRouter(applicationContext))
        return try {
            s.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            Log.i(TAG, "webhook server listening on :${cfg.port}")
            server = s
            true
        } catch (t: Throwable) {
            Log.e(TAG, "failed to start webhook server: ${t.message}", t)
            false
        }
    }

    private fun startChannel(): Boolean {
        stopWebhook()
        if (channel != null) return true
        val cfg = ToolsServerConfig(this)
        val url = cfg.server
        val token = cfg.token
        if (url == null || token == null) {
            Log.w(TAG, "not paired with a tools server")
            return false
        }
        val router = ToolRouter(applicationContext)
        val c = DeviceChannel(
            url, token, BuildConfig.VERSION_NAME, phoneModel(Build.MANUFACTURER, Build.MODEL), ToolRouter.TOOLS,
            runTool = router::handle,
            onState = ToolsLink::update,
            log = { Log.i(TAG, "tools server: $it") },
            clock = SystemClock::elapsedRealtime,
            identity = PhoneCertificate(this),
        )
        channel = c
        ToolsLink.channel = c
        c.start()
        watchNetwork(c)
        return true
    }

    /** Reconnect as soon as the phone changes networks, rather than when the old one times out. */
    private fun watchNetwork(c: DeviceChannel) {
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var current = cm().activeNetwork
            override fun onAvailable(network: Network) {
                if (network != current) { current = network; c.networkChanged() }
            }
            override fun onLost(network: Network) { current = null }
        }
        runCatching { cm().registerDefaultNetworkCallback(cb) }.onSuccess { networkCallback = cb }
    }

    private fun cm() = getSystemService(ConnectivityManager::class.java)

    private fun stopWebhook() {
        server?.let { it.stop(); Log.i(TAG, "webhook server stopped") }
        server = null
    }

    private fun stopChannel() {
        networkCallback?.let { cb -> runCatching { cm().unregisterNetworkCallback(cb) } }
        networkCallback = null
        channel?.stop()
        if (ToolsLink.channel === channel) ToolsLink.channel = null
        channel = null
    }

    override fun onDestroy() {
        stopWebhook()
        stopChannel()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Device tools", NotificationManager.IMPORTANCE_LOW),
            )
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.webhook_notif_title))
            .setContentText(getString(R.string.webhook_notif_text))
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth) // placeholder glyph
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "WebhookService"
        private const val CHANNEL = "webhook"
        private const val NOTIF_ID = 43

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, WebhookService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WebhookService::class.java))
        }
    }
}
