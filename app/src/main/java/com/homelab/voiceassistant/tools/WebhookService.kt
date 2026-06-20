package com.homelab.voiceassistant.tools

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.config.WebhookConfig

/**
 * Foreground service hosting the device-tools [WebhookServer] so Hermes can reach the phone to
 * execute actions. Always-on while enabled (an idle socket listener is cheap, unlike the wake
 * detector). Started from a permitted starter (VoiceInteractionService.onReady or an Activity).
 */
class WebhookService : Service() {
    private var server: WebhookServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (server == null) {
            val cfg = WebhookConfig(this)
            server = WebhookServer(cfg.port, cfg.token, ToolRouter(applicationContext))
            try {
                server!!.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                Log.i(TAG, "webhook server listening on :${cfg.port}")
            } catch (t: Throwable) {
                Log.e(TAG, "failed to start webhook server: ${t.message}", t)
                server = null
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        Log.i(TAG, "webhook server stopped")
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
