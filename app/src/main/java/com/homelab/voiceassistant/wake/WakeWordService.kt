package com.homelab.voiceassistant.wake

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import ai.onnxruntime.OrtEnvironment
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.audio.AudioResampler
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.realtime.ConversationController
import com.homelab.voiceassistant.realtime.TurnReason
import java.util.concurrent.atomic.AtomicReference

/**
 * Always-listening wake-word microphone foreground service (DECISIONS.md decision 1; source §6).
 * Captures at 48 kHz, downsamples 48->16 kHz, and feeds [OpenWakeWordDetector]. On detection it
 * starts a realtime turn; the [MicArbiter] flag (raised by the realtime path) makes this loop
 * release the mic for the duration of the turn and reacquire it afterward.
 *
 * Must be started from a permitted starter (VoiceInteractionService.onReady or a foreground
 * Activity) — Android 14+ forbids starting a mic FGS from the background.
 */
class WakeWordService : Service() {
    @Volatile private var running = false
    private var thread: Thread? = null
    /** Used and closed only by the capture thread, so it can't be closed in the middle of scoring. */
    private var detector: WakeWordDetector? = null
    /** A rebuilt detector waiting for the capture thread to swap it in. */
    private val replacement = AtomicReference<WakeWordDetector?>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RELOAD && running) {
            Thread({ reloadDetector() }, "wake-reload").start()
            return START_STICKY
        }
        // A RELOAD that arrives while not running falls through to a normal (fresh) start,
        // which builds the detector from the current config and calls startForeground.
        if (running) return START_STICKY
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO not granted — wake service idle")
            return START_STICKY
        }

        try {
            detector = buildDetector()
        } catch (t: Throwable) {
            Log.e(TAG, "failed to build wake detector: ${t.message}", t)
            stopSelf()
            return START_NOT_STICKY
        }

        running = true
        thread = Thread({ captureLoop() }, "wake-capture").apply { start() }
        Log.i(TAG, "wake word service started")
        return START_STICKY
    }

    private fun buildDetector(): WakeWordDetector {
        val env = OrtEnvironment.getEnvironment()
        val store = WakeModelStore(this)
        val config = WakeConfig(this)
        return OpenWakeWordDetector(
            env = env,
            melModel = store.melModel(),
            embeddingModel = store.embeddingModel(),
            classifierModel = store.classifierModel(config),
            threshold = config.threshold,
            triggerFrames = config.triggerFrames, // consecutive-frame debounce (Phase 7)
            onWake = { onWakeDetected() },
        )
    }

    private fun reloadDetector() {
        try {
            replacement.getAndSet(buildDetector())?.close()
            if (!running) replacement.getAndSet(null)?.close() // stopped while building
        } catch (t: Throwable) {
            Log.e(TAG, "detector reload failed, keeping the current one: ${t.message}", t)
        }
    }

    private fun onWakeDetected() {
        Log.i(TAG, "wake detected -> starting realtime turn")
        // ConversationController raises the MicArbiter exclusive flag; the capture loop releases
        // the mic on its next iteration and reacquires it when the turn ends.
        ConversationController.startTurn(applicationContext, TurnReason.WAKE_WORD)
    }

    @SuppressLint("MissingPermission")
    private fun captureLoop() {
        val captureRate = 48_000
        val resampler = AudioResampler(3) // 48 -> 16 kHz
        val minBuf = AudioRecord.getMinBufferSize(
            captureRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val frame = ShortArray(captureRate / 25) // ~40 ms
        var record: AudioRecord? = null
        var wasSettling = false

        fun release() {
            record?.let { runCatching { it.stop() }; it.release() }
            record = null
        }

        while (running) {
            if (MicArbiter.realtimeActive) {
                if (record != null) { release(); Log.i(TAG, "mic yielded to realtime turn") }
                Thread.sleep(50)
                continue
            }
            replacement.getAndSet(null)?.let {
                detector?.close()
                detector = it
                Log.i(TAG, "detector reloaded from current WakeConfig")
            }
            if (record == null) {
                record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, captureRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, captureRate / 5 * 2),
                )
                if (record!!.state != AudioRecord.STATE_INITIALIZED) {
                    Log.e(TAG, "AudioRecord init failed"); release(); Thread.sleep(500); continue
                }
                record!!.startRecording()
                Log.i(TAG, "wake mic listening (${captureRate}Hz -> 16kHz)")
            }
            val n = record!!.read(frame, 0, frame.size)
            if (n > 0) {
                val pcm16 = resampler.process(frame, n) // keep resampler state continuous
                if (MicArbiter.inRefractory()) {
                    // Post-turn settle: discard audio and keep the detector clean so trailing
                    // conversation/background can't immediately re-trigger a wake.
                    if (!wasSettling) {
                        detector?.reset(); wasSettling = true
                        Log.i(TAG, "post-turn settle — wake suppressed")
                    }
                } else {
                    if (wasSettling) { wasSettling = false; Log.i(TAG, "wake re-armed") }
                    detector?.accept(pcm16, pcm16.size)
                }
            }
        }
        release()
        detector?.close()
        detector = null
        replacement.getAndSet(null)?.close()
    }

    override fun onDestroy() {
        running = false
        thread?.join(300)
        Log.i(TAG, "wake word service stopped")
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Wake word", NotificationManager.IMPORTANCE_LOW),
            )
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.wake_notif_title))
            .setContentText(getString(R.string.wake_notif_text))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "WakeWordService"
        private const val CHANNEL = "wake_word"
        private const val NOTIF_ID = 42
        const val ACTION_RELOAD = "com.homelab.voiceassistant.wake.RELOAD"

        /** Does nothing without the microphone: Android doesn't let the service run then, and the app would crash. */
        fun start(context: Context) = send(context, Intent(context, WakeWordService::class.java))

        private fun send(context: Context, intent: Intent) {
            val allowed = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO)
            if (allowed == PackageManager.PERMISSION_GRANTED) ContextCompat.startForegroundService(context, intent)
            else Log.w(TAG, "RECORD_AUDIO not granted, so not listening")
        }

        /** Stop always-listening (releases the mic and ends inference). */
        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }

        /** Rebuild the detector from the current WakeConfig (call after changing the model). */
        fun reload(context: Context) = send(context, Intent(context, WakeWordService::class.java).setAction(ACTION_RELOAD))
    }
}
