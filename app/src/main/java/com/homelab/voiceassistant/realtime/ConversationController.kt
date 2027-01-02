package com.homelab.voiceassistant.realtime

import ai.onnxruntime.OrtEnvironment
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.homelab.voiceassistant.R
import com.homelab.voiceassistant.audio.AudioCapture
import com.homelab.voiceassistant.audio.AudioPlayer
import com.homelab.voiceassistant.audio.Earcon
import com.homelab.voiceassistant.audio.PcmUtil
import com.homelab.voiceassistant.audio.SileroVad
import com.homelab.voiceassistant.config.PhoneCertificate
import com.homelab.voiceassistant.config.ServerConfig
import com.homelab.voiceassistant.config.ToolsServerConfig
import com.homelab.voiceassistant.config.WakeConfig
import com.homelab.voiceassistant.config.WebhookConfig
import com.homelab.voiceassistant.location.DeviceLocation
import com.homelab.voiceassistant.tools.MessageGuard
import com.homelab.voiceassistant.tools.ScreenControl
import com.homelab.voiceassistant.tools.SpokenYes
import com.homelab.voiceassistant.tools.ToolRouter
import com.homelab.voiceassistant.tools.ToolsLink
import com.homelab.voiceassistant.tools.WebhookEndpoint
import com.homelab.voiceassistant.ui.Protection
import com.homelab.voiceassistant.ui.TurnUi
import com.homelab.voiceassistant.wake.MicArbiter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentLinkedQueue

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
    /** Silence allowed while the turn is shrunk to the orb (or an app is waiting to open): the user is
     *  probably reading a map or page, so the normal follow-up window would hang up on them. */
    private const val ORB_QUIET_MS = 20_000L
    /** How often the reply's playout level is sampled for the visuals. */
    private const val LEVEL_TICK_MS = 33L
    /** Pause between a cancelled reply and the next request. Asked immediately, the server returns an
     *  empty reply; 500 ms was reliable when measured. */
    private const val AFTER_CANCEL_MS = 750L
    /** Last-resort runaway guard on total turn duration. Tool-driven replies can stream a while,
     *  so this is generous; the watchdog otherwise never ends a turn mid-response. */
    private const val ABSOLUTE_MAX_MS = 15 * 60_000L
    /** How often the watchdog checks idle/runaway conditions. */
    private const val WATCHDOG_TICK_MS = 2_000L
    /** How often the VAD-driven follow-up loop polls for trailing local silence. */
    private const val VAD_POLL_MS = 100L
    /** When media was playing, wait this long after pausing it before the earcon, so the cue
     *  lands in silence rather than racing the fade-out (other apps pause asynchronously). */
    private const val EARCON_SETTLE_MS = 200L
    /** Pre-roll kept while gating the wire, so a follow-up's onset isn't clipped (24 kHz PCM16). */
    private const val GATE_PREROLL_MS = 300
    private const val MAX_GATE_PREROLL_BYTES = 24_000 * 2 * GATE_PREROLL_MS / 1000
    /** Bundled official Silero VAD v5 model. */
    private const val VAD_ASSET = "vad/silero_vad.onnx"

    /** Wire rate of the audio we stream to the server — MUST match [AudioCapture]'s outRate (24 kHz).
     *  Advertised to the server via session.update so it resamples to its 16 kHz pipeline instead of
     *  misreading our audio at 16 kHz. */
    private const val SEND_SAMPLE_RATE = 24_000

    /** A/B switches for the capture DSP that feeds the server's speaker-ID. AEC stays on
     *  unconditionally (barge-in); NS+AGC default off because they degrade the voiceprint. Set both
     *  true to rebuild the old all-effects-on path for comparison. */
    private const val VOICE_EFFECTS_NS = true
    private const val VOICE_EFFECTS_AGC = true

    /**
     * Preferred communication-route devices, best first. External headsets (which carry their own
     * mic) win over the phone's own transducers; among built-ins the loudspeaker beats the earpiece
     * so the assistant is heard hands-free. The first connected type wins.
     */
    private val COMM_DEVICE_PRIORITY = intArrayOf(
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    )

    private var client: RealtimeClient? = null
    private var capture: AudioCapture? = null
    private var player: AudioPlayer? = null
    private var audioManager: AudioManager? = null
    private var deviceCallback: AudioDeviceCallback? = null
    /** Transient audio-focus request held for the turn; pauses other media, abandoned on endTurn. */
    private var focusRequest: AudioFocusRequest? = null
    /** Whether media was playing when the turn began — gates the earcon settle delay. */
    @Volatile private var mediaWasActive = false
    /** On-device VAD; created once (lazily) and reused across turns — reset, not rebuilt, per turn. */
    private var vad: SileroVad? = null
    /** True while VAD is gating the wire — set after a reply (idle/follow-up), cleared on speech. */
    @Volatile private var gating = false
    /** Pre-roll buffer used only while gating; touched solely on the capture thread. */
    private val gatePreRoll = ArrayDeque<ByteArray>()
    private var gatePreRollBytes = 0
    /** VAD-driven follow-up grace (local trailing silence before close); read from WakeConfig. */
    @Volatile private var followupGraceMs = WakeConfig.DEFAULT_FOLLOWUP_GRACE_MS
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
    /** Typed messages not sent yet: the session isn't ready, or a reply is being cancelled first. */
    private val typed = ConcurrentLinkedQueue<String>()
    /** Set when a typed message was delivered but the server was too busy to be asked for a reply. */
    @Volatile private var replyOwed = false
    /** Discard the rest of a reply that a typed message cut off. */
    @Volatile private var dropAudio = false
    /** Whether the user has spoken or typed this turn. */
    @Volatile private var heardUser = false
    /** True once the first audio delta of the current response has played — flips Thinking→Speaking. */
    @Volatile private var audioStarted = false
    /** Guards against double user-context injection: onSessionReady fires on both session.created and
     *  the session.updated ACK to our format update. Reset per connection in onConnected, so a
     *  reconnect still re-injects context once (LAN<->VPN roam). */
    @Volatile private var contextSent = false
    /** Post-turn wake-suppression window (read from WakeConfig at turn start). */
    @Volatile private var refractoryMs = WakeConfig.DEFAULT_REFRACTORY_MS
    private var reason: TurnReason = TurnReason.ASSIST_GESTURE
    /** Lets Hermes reach this phone through the tools server during this turn, if one is set up. */
    @Volatile private var sessionCode: String? = null

    private fun uiListening() = TurnUi.setMode(TurnUi.Mode.LISTEN)
    private fun uiThinking() = TurnUi.setMode(TurnUi.Mode.THINK)
    private fun uiSpeaking() = TurnUi.setMode(TurnUi.Mode.SPEAK)

    /** Mark turn activity so the idle watchdog doesn't close an actively-used conversation. */
    private fun touch() { lastActivityMs = SystemClock.elapsedRealtime() }

    /**
     * Forward a mic frame to the server. Normally streams everything; while [gating] (the idle
     * phase after a reply) it sends only when the VAD reports speech, holding a short pre-roll so a
     * follow-up's onset isn't clipped. Runs solely on the capture thread, so [gatePreRoll] needs no
     * extra locking. The hangover in [SileroVad] keeps a trailing tail flowing so the server still
     * endpoints the utterance normally before the gate closes.
     */
    private fun sendMicAudio(bytes: ByteArray) {
        if (TurnUi.typing) return // mic paused
        val v = vad
        if (!gating || v == null) {
            if (gatePreRoll.isNotEmpty()) { gatePreRoll.clear(); gatePreRollBytes = 0 }
            sendRaw(bytes)
            return
        }
        if (v.speechActive) {
            while (gatePreRoll.isNotEmpty()) sendRaw(gatePreRoll.removeFirst())
            gatePreRollBytes = 0
            sendRaw(bytes)
        } else {
            gatePreRoll.addLast(bytes)
            gatePreRollBytes += bytes.size
            while (gatePreRollBytes > MAX_GATE_PREROLL_BYTES && gatePreRoll.isNotEmpty()) {
                gatePreRollBytes -= gatePreRoll.removeFirst().size
            }
        }
    }

    private fun sendRaw(bytes: ByteArray) {
        client?.sendAudioAppend(Base64.encodeToString(bytes, Base64.NO_WRAP))
    }

    /**
     * Lazily build the Silero VAD once (the session is the expensive part) and reuse it across
     * turns; per-turn tunables are pushed in each call. Returns null if the model can't load, in
     * which case the turn degrades to the legacy blind follow-up window.
     */
    private fun ensureVad(context: Context, config: WakeConfig): SileroVad? {
        vad?.let {
            it.threshold = config.vadThreshold
            it.hangoverMs = config.vadHangoverMs
            return it
        }
        return runCatching {
            val bytes = context.applicationContext.assets.open(VAD_ASSET).use { it.readBytes() }
            SileroVad(
                OrtEnvironment.getEnvironment(), bytes,
                threshold = config.vadThreshold, hangoverMs = config.vadHangoverMs,
            ).also { vad = it; Log.i(TAG, "Silero VAD loaded") }
        }.getOrElse {
            Log.e(TAG, "failed to load Silero VAD — falling back to blind follow-up: ${it.message}")
            null
        }
    }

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
        val wakeConfig = WakeConfig(context)
        refractoryMs = wakeConfig.refractoryMs // settle window applied at endTurn
        followupGraceMs = wakeConfig.followupGraceMs
        // Prepare the VAD for this turn (created once, reused). Wire-gating only kicks in after the
        // first reply (the idle/follow-up phase), so the initial utterance streams unconditionally.
        val turnVad = if (wakeConfig.vadEnabled) ensureVad(context, wakeConfig) else null
        turnVad?.reset()
        gating = false
        gatePreRoll.clear(); gatePreRollBytes = 0
        Earcon.ensureLoaded(context) // preload so the chime is ready when the mic goes hot
        active = true
        speaking = false
        responseInFlight = false
        audioStarted = false
        heardUser = false
        typed.clear(); replyOwed = false; dropAudio = false
        lastActivityMs = SystemClock.elapsedRealtime()
        this.reason = reason
        val myTurn = ++turnId
        MessageGuard.shared.reset()
        sessionCode = ToolsLink.channel?.startConversation()
        contextSent = false // new socket this turn; onConnected resets it again on each reconnect
        // Refresh the "near me" fix (opt-in; no-op if off/ungranted). A cold fix can take tens of
        // seconds, long after the context went out, so forward it to the session when it lands.
        DeviceLocation.warm(context) { sendLocationUpdate(context, myTurn) }

        // Any failure during setup (audio routing, player, socket) must release the mic and reset
        // state so the wake-word loop recovers — never leave the arbiter latched.
        try {
        MicArbiter.beginExclusive() // make the wake-word loop release the mic for this turn
        routeAudio(context)         // voice-comm path (for AEC); follows the active output device
        TurnUi.start(context)

        // Watchdog: ends the turn on prolonged inactivity or an absolute runaway, but NEVER while a
        // response is streaming — so a long tool-driven reply is never cut off mid-sentence.
        val turnStart = SystemClock.elapsedRealtime()
        scope.launch {
            while (true) {
                delay(WATCHDOG_TICK_MS)
                if (!active || turnId != myTurn) break
                val now = SystemClock.elapsedRealtime()
                // Typing, and the assistant working in an app, are activity too.
                if (TurnUi.typing || TurnUi.extended) lastActivityMs = maxOf(lastActivityMs, TurnUi.lastInteractionMs)
                if (now - turnStart >= ABSOLUTE_MAX_MS) {
                    Log.i(TAG, "turn $myTurn hit absolute max — ending")
                    endTurn(); break
                }
                if (responseInFlight) continue // don't cut the assistant off mid-response
                // Shrunk to the orb before anyone has spoken: no reply means the follow-up window never
                // started, so apply the orb's limit here instead of leaving the mic on for longer.
                if (!heardUser && TurnUi.extended &&
                    now - maxOf(lastActivityMs, TurnUi.lastInteractionMs) >= ORB_QUIET_MS
                ) {
                    Log.i(TAG, "turn $myTurn: shrunk and never spoken to — ending")
                    endTurn(); break
                }
                if (now - lastActivityMs >= IDLE_LIMIT_MS) {
                    Log.i(TAG, "turn $myTurn idle ${now - lastActivityMs}ms — ending")
                    endTurn(); break
                }
            }
        }

        val pl = AudioPlayer().also { it.start() }
        player = pl
        scope.launch { // the reply's visuals follow what is audible now, not what just arrived
            while (active && turnId == myTurn) {
                if (speaking) TurnUi.setLevel(pl.levelNow())
                delay(LEVEL_TICK_MS)
            }
        }

        // Start capturing immediately and buffer until the socket is ready (pre-roll), so words
        // spoken right after the wake word during the connect gap aren't clipped. The mic is hot
        // now, so cue the user audibly/visually here rather than waiting for session.created.
        // routeAudio already requested transient audio focus (pausing other media); if media was
        // playing, let it settle a beat so the chime lands in silence instead of racing the fade.
        if (mediaWasActive) {
            scope.launch { delay(EARCON_SETTLE_MS); if (active && turnId == myTurn) Earcon.playAcknowledge(context) }
        } else {
            Earcon.playAcknowledge(context)
        }
        uiListening()
        val cap = AudioCapture(
            onPcm = { bytes ->
                sendMicAudio(bytes)
                if (!speaking) TurnUi.setLevel(if (TurnUi.typing) 0f else PcmUtil.rms(bytes)) // green: hearing the user
            },
            // 16 kHz tap feeds the VAD; null when VAD is off so the resampler isn't even built.
            onPcm16k = turnVad?.let { v -> { samples: ShortArray, n: Int -> v.accept(samples, n) } },
            // A/B toggle for speaker-ID: NS+AGC off (default) preserves the voiceprint for the
            // server's speaker embedder; flip both to true to restore the old all-effects-on path.
            enableNoiseSuppressor = VOICE_EFFECTS_NS,
            enableAutomaticGainControl = VOICE_EFFECTS_AGC,
        )
        capture = cap
        cap.start(scope)

        val callbacks = object : RealtimeClient.Callbacks {
            override fun onConnected() {
                // Advertise our 24 kHz wire format before any audio. The server owns the persona/
                // voice/tools, but it does NOT infer our input rate — left unset it assumes its
                // 16 kHz pipeline rate and misreads our 24 kHz audio (~1.5x pitch shift, which
                // tanks STT/VAD and speaker-ID). The server deep-merges this and ACKs session.updated.
                contextSent = false // new connection: re-inject context once on the next ready
                Protection.voiceVerified = false
                client?.sendSessionUpdate(SEND_SAMPLE_RATE)
            }

            override fun onVerified() { Protection.voiceVerified = true }

            override fun onRefused(reason: RealtimeClient.Refusal) {
                val text = when (reason) {
                    RealtimeClient.Refusal.KEY -> R.string.voice_refused_key
                    RealtimeClient.Refusal.MODEL -> R.string.voice_refused_model
                    RealtimeClient.Refusal.CERTIFICATE -> R.string.voice_refused_certificate
                }
                Handler(Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
            }

            override fun onSessionReady() {
                // Layer the user's standing context + this device's current webhook endpoint on top
                // of the server-side persona before any audio. Once per connection: this fires on
                // both session.created and our session.updated ACK, but re-fires per (re)connect so a
                // mid-session roam (LAN <-> VPN) re-advertises the now-reachable address.
                if (!contextSent) {
                    client?.sendUserContext(buildTurnContext(context, serverConfig.instructions))
                    contextSent = true
                }
                // Capture has been buffering since startTurn; flush the pre-roll and stream live.
                // Idempotent, so a backoff reconnect (onSessionReady again) is harmless.
                capture?.goLive()
                flushTyped(myTurn)
            }

            override fun onAudioDelta(pcm24: ByteArray) {
                if (dropAudio) return
                pl.write(pcm24)
                touch()
                // First audio of the reply: leave the "Thinking…" spinner for the speaking waveform.
                if (!audioStarted) { audioStarted = true; uiSpeaking() }
            }

            override fun onUserTranscript(text: String) {
                touch()
                Log.i(TAG, "user transcript: \"$text\"")
                MessageGuard.shared.heard(text)
                SpokenYes.shared.heard(text)
                // Spoken closer ("goodbye") ends the turn at once and recycles the socket, instead
                // of leaving the mic hot for the follow-up window where background noise can loop.
                if (isCloserPhrase(text)) {
                    Log.i(TAG, "closer phrase detected — ending turn now")
                    endTurn()
                    return
                }
                TurnUi.userSaid(text)
                maybeDeterministicAction(context, text)
            }

            override fun onAssistantTranscript(text: String, done: Boolean) {
                if (done) SpokenYes.shared.assistantSaid(text)
                TurnUi.assistantSaid(text, done)
            }

            override fun onSpeechStarted() {
                pl.flush()        // barge-in
                SpokenYes.shared.speechStarted()
                ScreenControl.userSpoke()
                heardUser = true
                followupGen++     // user is speaking again — cancel any pending follow-up close
                gating = false    // stream this utterance cleanly (server VAD owns endpointing)
                speaking = false
                touch()
                TurnUi.userSpeaking()
                uiListening()
            }

            override fun onResponseStarted() {
                // A new response is being generated (often a tool-driven follow-up); don't let a
                // pending follow-up close fire mid-response.
                followupGen++
                gating = false
                speaking = true
                responseInFlight = true // watchdog won't end the turn until the response completes
                TurnUi.replyStarted()
                audioStarted = false    // waiting on the agent now — show the thinking spinner
                touch()
                uiThinking()
            }

            override fun onBusy() { replyOwed = true }

            override fun onResponseDone() {
                responseInFlight = false
                touch()
                val wasCut = dropAudio
                dropAudio = false
                if (typed.isNotEmpty() || replyOwed) {
                    followupGen++
                    speaking = false
                    scope.launch {
                        if (wasCut) delay(AFTER_CANCEL_MS)
                        flushTyped(myTurn)
                    }
                    return
                }
                sendLocationUpdate(context, myTurn) // a fix that landed mid-response was held back
                // Enter the idle/follow-up phase: gate the wire so background noise can't reach the
                // server (and falsely keep the turn alive). A real follow-up disengages gating in
                // onSpeechStarted once its onset passes the VAD.
                gating = turnVad != null
                val gen = ++followupGen
                fun current() = active && turnId == myTurn && followupGen == gen
                scope.launch {
                    // response.done means the server finished SENDING; the AudioPlayer still has
                    // buffered audio playing out. Stay "speaking" and start counting silence only
                    // when playback actually drains, so the window is real post-reply silence.
                    while (current() && !pl.isDrained()) delay(VAD_POLL_MS)
                    if (!current()) return@launch
                    speaking = false
                    uiListening()
                    val replyEndedAt = SystemClock.elapsedRealtime()
                    SpokenYes.shared.replyPlayed()
                    // Close once the user has been silent for the window. With VAD, a live follow-up
                    // keeps pushing lastSpeechAtMs out while noise (which VAD ignores) doesn't. Without
                    // it this is a blind timer. Re-read each tick: shrinking to the orb lengthens it.
                    while (current()) {
                        delay(VAD_POLL_MS)
                        if (responseInFlight) continue // a new reply began; never close mid-response
                        if (!TurnUi.typing && SpokenYes.shared.unanswered(maybe = (turnVad?.lastSpeechAtMs ?: 0L) > replyEndedAt)) {
                            Log.i(TAG, "turn $myTurn: no answer to sending a message — closing")
                            endTurn(); break
                        }
                        val extended = TurnUi.extended
                        val normal = if (turnVad != null) followupGraceMs else FOLLOWUP_MS
                        val window = when {
                            TurnUi.typing -> IDLE_LIMIT_MS // never hang up on a half-written message
                            extended -> maxOf(ORB_QUIET_MS, normal)
                            reason == TurnReason.WAKE_WORD -> normal
                            else -> IDLE_LIMIT_MS // assist turns stay open in the full view
                        }
                        val quietSince = maxOf(replyEndedAt, turnVad?.lastSpeechAtMs ?: 0L, TurnUi.lastInteractionMs)
                        val left = window - (SystemClock.elapsedRealtime() - quietSince)
                        TurnUi.setQuiet(if (extended && !TurnUi.typing) left.toFloat() / window else null)
                        if (left <= 0) {
                            Log.i(TAG, "turn $myTurn: ${window}ms of silence after playout — closing")
                            endTurn(); break
                        }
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
                // The server hung up (our own close() happens after the turn is over). Nothing more can
                // be heard or said, so finish playing what arrived and end, rather than sit "listening".
                scope.launch {
                    while (active && turnId == myTurn && !pl.isDrained()) delay(VAD_POLL_MS)
                    if (active && turnId == myTurn) endTurn()
                }
            }
        }

        Protection.voiceVerified = false
        client = RealtimeClient(
            host = serverConfig.host,
            model = serverConfig.model,
            token = serverConfig.token,
            callbacks = callbacks,
            identity = runCatching { PhoneCertificate(context) }.getOrNull(),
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
        gating = false
        gatePreRoll.clear(); gatePreRollBytes = 0
        sessionCode = null
        if (SpokenYes.shared.pending) ScreenControl.dropUnsent()
        SpokenYes.shared.forget()
        runCatching { ToolsLink.channel?.endConversation() }
        // VAD session is reused across turns (reset, not closed); just clear its streaming state.
        runCatching { vad?.reset() }
        // Each teardown step is isolated so one failure can't skip the mic-arbiter release below —
        // the wake-word loop must always be able to reacquire the mic.
        runCatching { capture?.stop() }; capture = null
        runCatching { client?.close() }; client = null
        runCatching { player?.stop() }; player = null
        runCatching { TurnUi.end() }
        runCatching { restoreAudioRoute() }
        // Release the mic but hold off wake detection for the settle window (anti false-wake loop).
        MicArbiter.endExclusive(refractoryMs)
    }

    /** Send a message the user typed in the full view, cutting off any reply in progress. */
    fun sendTyped(context: Context, text: String) {
        val message = text.trim()
        if (!active || message.isEmpty()) return
        touch()
        if (message.lowercase().trimEnd('.', '!') in CLOSERS) { endTurn(); return }
        heardUser = true
        followupGen++ // cancel any pending follow-up close
        MessageGuard.shared.heard(message)
        SpokenYes.shared.typed(message)
        TurnUi.userTyped(message)
        typed.add(message)
        player?.flush() // like barge-in: stop talking at once
        if (responseInFlight) {
            dropAudio = true
            client?.cancelResponse() // onResponseDone sends the message
        } else {
            speaking = false
            flushTyped(turnId)
        }
        uiThinking()
        maybeDeterministicAction(context, message)
    }

    /** Deliver queued typed messages and ask for one reply, once the session is ready and idle. */
    @Synchronized
    private fun flushTyped(turn: Int) {
        if (!active || turnId != turn || !contextSent || responseInFlight) return
        val c = client ?: return
        var any = replyOwed
        replyOwed = false
        while (true) { c.sendUserText(typed.poll() ?: break); any = true }
        if (any) c.requestResponse()
    }

    /**
     * Give the live session a newer location than the one in its opening context, if there is one.
     * The server keeps only the latest system message, so the whole context goes again: the location
     * alone would wipe the session code and the user's instructions.
     * Held back while a response is streaming (retried from onResponseDone). Synchronized because
     * the location callback (main thread) and socket callbacks can both get here.
     */
    @Synchronized
    private fun sendLocationUpdate(context: Context, turn: Int) {
        if (!active || turnId != turn || !contextSent || responseInFlight) return
        val c = client ?: return
        if (DeviceLocation.hasUpdate(context)) {
            c.sendUserContext(buildTurnContext(context, ServerConfig(context).instructions))
        }
    }

    /**
     * Compose the per-turn context: the user's standing instructions plus — when device tools are
     * enabled — what Hermes needs to reach this phone. With a tools server that is only this turn's
     * session code. Otherwise it is this device's currently-reachable webhook endpoint and token, so
     * Hermes can call back regardless of which network (LAN / VPN) the phone is on. The endpoint is
     * resolved live (VPN-aware) every turn, so roaming is handled. Token is included per the homelab choice.
     */
    private fun buildTurnContext(context: Context, instructions: String): String {
        val parts = ArrayList<String>()
        if (instructions.isNotBlank()) parts.add(instructions)
        val wh = WebhookConfig(context)
        val code = sessionCode
        if (code != null) {
            parts.add("Phone session code for this conversation: $code")
        } else if (wh.enabled && !ToolsServerConfig(context).useServer) {
            WebhookEndpoint.baseUrl(context, wh.port)?.let { base ->
                parts.add(
                    "Phone device-tools endpoint for this session: $base " +
                        "(POST /tool/{${ToolRouter.TOOLS.joinToString("|")}}, " +
                        "header 'Authorization: Bearer ${wh.token}').",
                )
            }
        }
        DeviceLocation.contextLine(context)?.let { parts.add(it) } // opt-in "near me" origin
        return parts.joinToString("\n\n")
    }

    /**
     * Deterministic on-device intent shortcut: when the transcript is a clear one-shot "call X" /
     * "text X saying Y" and X resolves to exactly one contact, fire the action on-device instead of
     * waiting on the agent to emit the webhook (which has been unreliable). The agent keeps running
     * in parallel; [ToolRouter]'s dedupe guard stops a double call/text if it also fires. Ambiguous
     * or unresolvable names (and any non-one-shot request) fall through to the agent untouched.
     */
    private fun maybeDeterministicAction(context: Context, transcript: String) {
        if (!WebhookConfig(context).deterministicIntents) return
        val intent = VoiceIntentParser.parse(transcript) ?: return
        val app = context.applicationContext
        scope.launch {
            val router = ToolRouter(app)
            when (intent) {
                is VoiceIntent.Call -> {
                    val c = router.uniqueContact(intent.name)
                    if (c == null) {
                        Log.i(TAG, "deterministic call: '${intent.name}' not a unique contact — leaving to agent")
                        return@launch
                    }
                    Log.i(TAG, "deterministic place_call: '${intent.name}' -> ${c.name}")
                    router.handle("place_call", buildJsonObject { put("number", c.number) })
                }
                is VoiceIntent.Sms -> {
                    val c = router.uniqueContact(intent.name)
                    if (c == null) {
                        Log.i(TAG, "deterministic send_sms: '${intent.name}' not a unique contact — leaving to agent")
                        return@launch
                    }
                    Log.i(TAG, "deterministic send_sms: '${intent.name}' -> ${c.name}")
                    router.handle("send_sms", buildJsonObject { put("to", c.number); put("body", intent.body) })
                }
            }
        }
    }

    /** Spoken closers that end a turn immediately (matched case-insensitively in the transcript). */
    private val CLOSERS = listOf("goodbye", "good bye", "good-bye")

    private fun isCloserPhrase(text: String): Boolean {
        val t = text.lowercase()
        return CLOSERS.any { t.contains(it) }
    }

    /**
     * Communication mode keeps the platform AEC engaged. In this mode [setCommunicationDevice]
     * picks BOTH the mic input and the audio output for the route, so selecting the right device
     * handles capture and playback together. We follow whatever device is actually connected:
     * a Bluetooth / wired / USB headset when present, otherwise the built-in loudspeaker (so the
     * assistant is heard hands-free rather than on the earpiece, which is the platform default).
     *
     * A device callback re-runs the selection if something is plugged/unplugged mid-turn, so the
     * route follows the user moving on/off their headset without dropping the conversation.
     */
    private fun routeAudio(context: Context) {
        val am = context.getSystemService(AudioManager::class.java)
        audioManager = am
        // Note whether media is playing (gates the earcon settle), then pause it for the turn via
        // transient audio focus — before the comm-mode switch and the earcon, so the cue is heard.
        mediaWasActive = am.isMusicActive
        acquireMediaPause(am)
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        selectBestRoute(am)

        // Re-evaluate when devices come and go during the turn (BT headset connect/disconnect, etc.).
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = selectBestRoute(am)
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = selectBestRoute(am)
        }
        deviceCallback = cb
        am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
    }

    /** Choose the highest-priority connected communication device and route to it (mic + output). */
    private fun selectBestRoute(am: AudioManager) {
        val devices = am.availableCommunicationDevices
        var best: AudioDeviceInfo? = null
        for (type in COMM_DEVICE_PRIORITY) {
            best = devices.firstOrNull { it.type == type }
            if (best != null) break
        }
        if (best == null) best = devices.firstOrNull()
        if (best == null) {
            Log.w(TAG, "no communication device available to route to")
            return
        }
        if (am.communicationDevice?.id == best.id) return // already on the best route
        val ok = runCatching { am.setCommunicationDevice(best) }.getOrDefault(false)
        Log.i(TAG, "route audio -> ${deviceTypeName(best.type)} (ok=$ok)")
    }

    private fun restoreAudioRoute() {
        audioManager?.let { am ->
            deviceCallback?.let { runCatching { am.unregisterAudioDeviceCallback(it) } }
            runCatching { am.clearCommunicationDevice() }
            am.mode = AudioManager.MODE_NORMAL
            // Abandon focus last, after restoring NORMAL mode, so paused media resumes cleanly.
            abandonMediaPause(am)
        }
        deviceCallback = null
        audioManager = null
        mediaWasActive = false
    }

    /**
     * Pause other media for the turn via transient audio focus. GAIN_TRANSIENT (not MAY_DUCK) asks
     * well-behaved media apps to **pause** (not duck); they resume when we abandon it at [endTurn].
     * On a hard focus loss (e.g. an incoming call grabs audio) we end the turn rather than talk over it.
     */
    private fun acquireMediaPause(am: AudioManager) {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS) {
                    Log.i(TAG, "audio focus lost (interrupted) — ending turn")
                    endTurn()
                }
            }
            .build()
        focusRequest = req
        val res = am.requestAudioFocus(req)
        Log.i(TAG, "media pause requested (focus res=$res, media was active=$mediaWasActive)")
    }

    private fun abandonMediaPause(am: AudioManager) {
        focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    private fun deviceTypeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE headset"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE speaker"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired headphones"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB device"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "built-in speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        else -> "type $type"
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
