package com.homelab.voiceassistant.realtime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.audio.AudioCapture
import com.homelab.voiceassistant.audio.AudioPlayer
import com.homelab.voiceassistant.audio.Earcon
import com.homelab.voiceassistant.audio.PcmUtil
import com.homelab.voiceassistant.config.ServerConfig
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.tools.WebhookEndpoint
import com.homelab.voiceassistant.ui.TurnOverlay
import com.homelab.voiceassistant.ui.WaveformView
import com.homelab.voiceassistant.wake.MicArbiter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Why a turn was started — useful for logging and, later, UI/behavior differences. */
enum class TurnReason { ASSIST_GESTURE, WAKE_WORD }

/**
 * Single entry point for a conversation turn. Both triggers — the assist gesture
 * ([com.homelab.voiceassistant.voice.AssistantSession]) and the wake word (Phase 3) —
 * funnel through here.
 *
 * Phase 2: opens [RealtimeClient], configures the session, streams the mic (48->24 kHz)
 * via [AudioCapture], and plays the model's 24 kHz audio via [AudioPlayer]. With
 * server-side VAD the conversation is continuous until [endTurn].
 */
object ConversationController {
    private const val TAG = "ConversationController"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** After the model finishes a wake-word turn, wait this long for a follow-up before closing. */
    private const val FOLLOWUP_MS = 6_000L
    /** Backstop: close a turn after this much *inactivity* (no speech/response). Not a wall-clock
     *  cap — a live multi-exchange conversation keeps resetting it. Wake turns close faster via
     *  [FOLLOWUP_MS]; this catches abandoned/assist turns. */
    private const val IDLE_LIMIT_MS = 60_000L
    /** Last-resort runaway guard on total turn duration. Tool-driven replies can stream a while,
     *  so this is generous; the watchdog otherwise never ends a turn mid-response. */
    private const val ABSOLUTE_MAX_MS = 15 * 60_000L
    /** How often the watchdog checks idle/runaway conditions. */
    private const val WATCHDOG_TICK_MS = 2_000L

    private var client: RealtimeClient? = null
    private var capture: AudioCapture? = null
    private var player: AudioPlayer? = null
    private var audioManager: AudioManager? = null
    @Volatile private var active = false
    @Volatile private var turnId = 0
    @Volatile private var followupGen = 0
    /** True while the assistant is the one talking — routes audio levels to the right viz color. */
    @Volatile private var speaking = false
    /** True between response.created and response.done — the watchdog never ends a turn while a
     *  response is streaming, so a long tool-driven reply is not cut off mid-sentence. */
    @Volatile private var responseInFlight = false
    /** Last meaningful activity (speech or response event); drives the idle backstop. */
    @Volatile private var lastActivityMs = 0L
    /** Waveform hosted by the assist session's own window (set while an assist turn is shown). */
    @Volatile private var sessionWave: WaveformView? = null
    /** Post-turn wake-suppression window (read from WakeConfig at turn start). */
    @Volatile private var refractoryMs = WakeConfig.DEFAULT_REFRACTORY_MS
    private var reason: TurnReason = TurnReason.ASSIST_GESTURE

    /**
     * Let the assist session register/clear its in-window waveform. Assist turns draw their UI in
     * the VoiceInteractionSession window (which is on top); wake turns use [TurnOverlay] instead.
     */
    fun attachTurnUi(wave: WaveformView?) { sessionWave = wave }

    // Route turn-state UI to whichever surface is active (overlay for wake, session card for assist).
    private fun uiListening() { TurnOverlay.listening(); sessionWave?.setListening() }
    private fun uiSpeaking() { TurnOverlay.speaking(); sessionWave?.setSpeaking() }
    private fun uiLevel(rms: Float) { TurnOverlay.level(rms); sessionWave?.setLevel(rms) }

    /** Mark turn activity so the idle watchdog doesn't close an actively-used conversation. */
    private fun touch() { lastActivityMs = SystemClock.elapsedRealtime() }

    fun startTurn(context: Context, reason: TurnReason) {
        if (active) {
            Log.i(TAG, "startTurn($reason) ignored — turn already active")
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO not granted — cannot start turn (in-app request lands in Phase 6)")
            return
        }
        val serverConfig = ServerConfig(context)
        if (!serverConfig.isConfigured) {
            Log.w(TAG, "server not configured — set the endpoint in Settings (MainActivity)")
            return
        }
        if (!hasNetwork(context)) {
            // GrapheneOS per-app Network toggle off, airplane mode, or no connectivity. Fail fast
            // with a clear log instead of lighting the mic and churning through reconnect attempts.
            Log.w(TAG, "no usable network — not starting turn (check the per-app Network toggle / connectivity)")
            return
        }

        Log.i(TAG, "startTurn(reason=$reason)")
        refractoryMs = WakeConfig(context).refractoryMs // settle window applied at endTurn
        Earcon.ensureLoaded(context) // preload so the chime is ready when the mic goes hot
        active = true
        speaking = false
        responseInFlight = false
        lastActivityMs = SystemClock.elapsedRealtime()
        this.reason = reason
        val myTurn = ++turnId

        // Any failure during setup (audio routing, player, socket) must release the mic and reset
        // state so the wake-word loop recovers — never leave the arbiter latched.
        try {
        MicArbiter.beginExclusive() // make the wake-word loop release the mic for this turn
        routeToSpeaker(context)     // voice-comm path (for AEC) but output to the loudspeaker
        // Wake turns have no other UI, so show the modal overlay. Assist turns draw the same
        // card in their own (on-top) session window — see AssistantSession.
        if (reason == TurnReason.WAKE_WORD) TurnOverlay.show(context) { endTurn() }

        // Watchdog: ends the turn on prolonged inactivity or an absolute runaway, but NEVER while a
        // response is streaming — so a long tool-driven reply is never cut off mid-sentence.
        val turnStart = SystemClock.elapsedRealtime()
        scope.launch {
            while (true) {
                delay(WATCHDOG_TICK_MS)
                if (!active || turnId != myTurn) break
                val now = SystemClock.elapsedRealtime()
                if (now - turnStart >= ABSOLUTE_MAX_MS) {
                    Log.i(TAG, "turn $myTurn hit absolute max — ending")
                    endTurn(); break
                }
                if (responseInFlight) continue // don't cut the assistant off mid-response
                if (now - lastActivityMs >= IDLE_LIMIT_MS) {
                    Log.i(TAG, "turn $myTurn idle ${now - lastActivityMs}ms — ending")
                    endTurn(); break
                }
            }
        }

        val pl = AudioPlayer().also { it.start() }
        player = pl

        // Start capturing immediately and buffer until the socket is ready (pre-roll), so words
        // spoken right after the wake word during the connect gap aren't clipped. The mic is hot
        // now, so cue the user audibly/visually here rather than waiting for session.created.
        Earcon.playAcknowledge(context)
        uiListening()
        val cap = AudioCapture(onPcm = { bytes ->
            client?.sendAudioAppend(Base64.encodeToString(bytes, Base64.NO_WRAP))
            if (!speaking) uiLevel(PcmUtil.rms(bytes)) // green: hearing the user
        })
        capture = cap
        cap.start(scope)

        val callbacks = object : RealtimeClient.Callbacks {
            override fun onConnected() {
                // This speech2speech server auto-configures the session on connect (it owns the
                // agent instructions/voice) and rejects a client session.update as an unknown
                // event. So we send nothing here and wait for session.created before capturing.
            }

            override fun onSessionReady() {
                // Layer the user's standing context + this device's current webhook endpoint on top
                // of the server-side persona before any audio. Re-sent on every (re)connect, so a
                // mid-session roam (LAN <-> VPN) re-advertises the now-reachable address.
                client?.sendUserContext(buildTurnContext(context, serverConfig.instructions))
                // Capture has been buffering since startTurn; flush the pre-roll and stream live.
                // Idempotent, so a backoff reconnect (onSessionReady again) is harmless.
                capture?.goLive()
            }

            override fun onAudioDelta(pcm24: ByteArray) {
                pl.write(pcm24)
                touch()
                uiLevel(PcmUtil.rms(pcm24)) // blue: assistant speaking
            }

            override fun onUserTranscript(text: String) {
                touch()
                Log.i(TAG, "user transcript: \"$text\"")
                // Spoken closer ("goodbye") ends the turn at once and recycles the socket, instead
                // of leaving the mic hot for the follow-up window where background noise can loop.
                if (isCloserPhrase(text)) {
                    Log.i(TAG, "closer phrase detected — ending turn now")
                    endTurn()
                }
            }

            override fun onSpeechStarted() {
                pl.flush()        // barge-in
                followupGen++     // user is speaking again — cancel any pending follow-up close
                speaking = false
                touch()
                uiListening()
            }

            override fun onResponseStarted() {
                // A new response is being generated (often a tool-driven follow-up); don't let a
                // pending follow-up close fire mid-response.
                followupGen++
                speaking = true
                responseInFlight = true // watchdog won't end the turn until the response completes
                touch()
                uiSpeaking()
            }

            override fun onResponseDone() {
                // Wake turns have no UI to dismiss: after the reply, wait a short follow-up window
                // for the user to continue; close if they stay quiet. Assist turns end via onHide.
                speaking = false
                responseInFlight = false
                touch()
                uiListening()
                if (reason != TurnReason.WAKE_WORD) return
                val gen = ++followupGen
                scope.launch {
                    delay(FOLLOWUP_MS)
                    if (active && turnId == myTurn && followupGen == gen) {
                        Log.i(TAG, "wake turn idle after response — closing")
                        endTurn()
                    }
                }
            }

            override fun onError(message: String) {
                Log.e(TAG, "realtime error — ending turn: $message")
                responseInFlight = false
                endTurn()
            }

            override fun onClosed() {
                Log.i(TAG, "realtime closed")
            }
        }

        client = RealtimeClient(
            host = serverConfig.host,
            model = serverConfig.model,
            token = serverConfig.token,
            callbacks = callbacks,
        ).also { it.connect() }
        } catch (t: Throwable) {
            Log.e(TAG, "startTurn setup failed — releasing mic and resources: ${t.message}", t)
            endTurn()
        }
    }

    fun endTurn() {
        if (!active) return
        Log.i(TAG, "endTurn")
        active = false
        speaking = false
        responseInFlight = false
        // Each teardown step is isolated so one failure can't skip the mic-arbiter release below —
        // the wake-word loop must always be able to reacquire the mic.
        runCatching { capture?.stop() }; capture = null
        runCatching { client?.close() }; client = null
        runCatching { player?.stop() }; player = null
        runCatching { TurnOverlay.hide() }
        runCatching { restoreAudioRoute() }
        // Release the mic but hold off wake detection for the settle window (anti false-wake loop).
        MicArbiter.endExclusive(refractoryMs)
    }

    /**
     * Compose the per-turn context: the user's standing instructions plus — when device tools are
     * enabled — this device's currently-reachable webhook endpoint and token, so Hermes can call
     * back regardless of which network (LAN / VPN) the phone is on. The endpoint is resolved live
     * (VPN-aware) every turn, so roaming is handled. Token is included per the homelab choice.
     */
    private fun buildTurnContext(context: Context, instructions: String): String {
        val wh = WebhookConfig(context)
        if (!wh.enabled) return instructions
        val base = WebhookEndpoint.baseUrl(context, wh.port) ?: return instructions
        val device = "Phone device-tools endpoint for this session: $base " +
            "(POST /tool/{lookup_contact|place_call|send_sms|music_control|navigate}, " +
            "header 'Authorization: Bearer ${wh.token}')."
        return if (instructions.isBlank()) device else "$instructions\n\n$device"
    }

    /** Spoken closers that end a turn immediately (matched case-insensitively in the transcript). */
    private val CLOSERS = listOf("goodbye", "good bye", "good-bye")

    private fun isCloserPhrase(text: String): Boolean {
        val t = text.lowercase()
        return CLOSERS.any { t.contains(it) }
    }

    /**
     * Communication mode keeps the platform AEC engaged, but its default route is the earpiece.
     * Explicitly select the built-in loudspeaker so the assistant is heard hands-free.
     */
    private fun routeToSpeaker(context: Context) {
        val am = context.getSystemService(AudioManager::class.java)
        audioManager = am
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        val speaker = am.availableCommunicationDevices
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        if (speaker != null) {
            Log.i(TAG, "route to built-in speaker: ${am.setCommunicationDevice(speaker)}")
        } else {
            Log.w(TAG, "no built-in speaker communication device found")
        }
    }

    private fun restoreAudioRoute() {
        audioManager?.let { am ->
            runCatching { am.clearCommunicationDevice() }
            am.mode = AudioManager.MODE_NORMAL
        }
        audioManager = null
    }

    /**
     * True if there's a network with internet capability. On GrapheneOS the per-app Network toggle
     * being off (or airplane mode) shows up as no active/INTERNET-capable network for this app.
     * Returns true if the service is unavailable, so a probe failure never blocks a turn.
     */
    private fun hasNetwork(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
