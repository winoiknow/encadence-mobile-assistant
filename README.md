# GrapheneOS Voice Assistant

A Google-free, on-device-triggered voice assistant for GrapheneOS that streams
speech-to-speech to a self-hosted OpenAI-Realtime-compatible server
(`winoiknow/speech2speech`) and executes phone actions via the model's function-calling.

No Play Services, no FCM, no Google `SpeechRecognizer`, no SafetyNet/Play Integrity anywhere
in the path.

## Documents

| File | What it is |
|---|---|
| [graphene-assistant-plan.md](graphene-assistant-plan.md) | Technical reference — architecture, manifest, code shapes |
| [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md) | Phased delivery plan (Phases 0–8) with exit criteria |
| [DECISIONS.md](DECISIONS.md) | Locked decisions (wake engine, audio rate, call/SMS depth, identity) |
| [DEVICE_TOOLS.md](DEVICE_TOOLS.md) | Webhook contract for the Hermes skill (device-tool endpoints + auth) |
| [REVERSE_CHANNEL_SPEC.md](REVERSE_CHANNEL_SPEC.md) | Shelved design: phone-initiated outbound control channel (alternative to WG inbound webhooks) |

## Status

**Phase 3 — Wake word (openWakeWord): complete.** Hands-free "Hey Jarvis" on a GrapheneOS
Pixel 8 Pro starts a realtime turn fully offline at rest. `WakeWordService` (mic FGS, started
from `onReady`) captures 48 kHz → 48→16 kHz → `OpenWakeWordDetector` (mel → embedding →
classifier ONNX chain on onnxruntime 1.26, 16 KB-aligned). A `MicArbiter` hands the mic between
wake and realtime capture so they never collide. The wake model is the bundled built-in
(`hey_jarvis`) or a **custom `.onnx`** imported on-device by **file pick or URL** (validated,
copied into app storage), selectable in Settings with a detection-threshold slider.

Phases 0 (foundations), 1 (assistant role), and 2 (realtime s2s socket; on-device server config)
are also complete.

**Phase 4 — Device tools (webhooks): device side complete.** Because the realtime harness can't
forward function calls to the client, device actions arrive as **token-secured webhooks** from the
Hermes agent to an on-device HTTP server (`WebhookService`/NanoHTTPD on port 8767). `ToolRouter`
implements `lookup_contact`, `place_call`, `send_sms`, `music_control`, `navigate` per
[DEVICE_TOOLS.md](DEVICE_TOOLS.md). Verified live over the LAN via `curl` (health, 401 on bad
token, `lookup_contact`, `music_control`). The Hermes-side skill that calls these webhooks is the
remaining integration (user-owned; build against [DEVICE_TOOLS.md](DEVICE_TOOLS.md)). Next: Phase 5
(hardening).

**Roaming-aware endpoint:** because a phone is only inbound-reachable over a routable overlay, the
app resolves its webhook address **VPN-aware** (`WebhookEndpoint`): the WireGuard overlay IP when
away (`via VPN`), the LAN IP at home (`via LAN`). It shows this in Settings (refreshing on network
change) and **injects the current base URL + token into the session context each turn**, so Hermes
always calls back the right device at its current address — multi-device safe.

**Phase 5 (in progress) — AEC / turn-taking + UX visibility: done.** The realtime turn is now a
full-duplex VoIP path: capture on `VOICE_COMMUNICATION` with
`AcousticEchoCanceler`/`NoiseSuppressor`/`AGC`, playback on the `VOICE_COMMUNICATION` usage (the AEC
far-end reference). The assistant's own audio is cancelled before the server's VAD sees it
(verified: `speech_started: 0` during playback), so turns auto-close ~6 s after the last response —
staying open through tool-driven multi-response turns. A watchdog ends a turn only on prolonged
**inactivity** (60 s idle backstop) or an absolute runaway guard (15 min), and **never while a
response is streaming**, so long tool-driven replies are not cut off mid-sentence. An **acknowledge
chime** fires as the mic goes hot and audio routes to the **loudspeaker** (not the earpiece).

UX visibility added before onboarding: an **adaptive launcher icon** (mic + soundwaves) ships in
the APK; a floating **turn-status overlay** (`TurnOverlay`/`WaveformView`,
`TYPE_APPLICATION_OVERLAY`) shows a waveform over any app — **green** while hearing the user, **blue**
while the assistant speaks (needs "Display over other apps", offered in Settings); and a **Standing
instructions** field injects per-user need-to-know context at turn start via
`conversation.item.create` (system message — not `session.update`, which the server rejects).

**Phase 5 hardening — complete.** `RealtimeClient` now reconnects on a transient socket drop with
bounded exponential backoff (500 ms→8 s, 5 tries) transparently to the turn; a clean/server close
stays terminal. Boot-restart is verified on a real reboot: the wake **microphone** FGS is restored
by the assistant role's `onReady` (the only legal mic-FGS start at boot), and the `specialUse`
webhook server by a `BootReceiver`. A **battery-unrestricted** control
(`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) is in Settings. **Key onboarding finding:** the app must be
bound as the system **VoiceInteractionService** (`secure voice_interaction_service`), not merely the
assist-role holder, or the wake listener won't auto-restart at boot — Phase 6 must route the user
through *Settings → Default apps → Digital assistant app* (which sets both).

**Android Auto** was investigated and ruled out of scope (Google-dependent, no third-party voice
slot — see [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md) Phase 8); a Bluetooth "car mode" is the
fitting alternative.

**Phase 6 — onboarding & permissions: core flow done.** A **"Setup & permissions" checklist** at
the top of the settings screen is both the first-run onboarding and the ongoing status surface:
Digital assistant (role picker + `voice_interaction_service` binding check), Microphone,
Notifications, Phone actions (contacts·calls·SMS, pre-granted for the webhook tools), Display over
other apps, and Unrestricted battery. Each row shows ✓/required with a one-tap fix
(`RequestMultiplePermissions`, `RoleManager`, or the relevant Settings intent) — **no more adb
grants**. Verified on-device that the checklist mirrors real grant state. Remaining: a clean-device
end-to-end walkthrough and optional "test connection" buttons.

**Phase 7 — turn-control safety (in progress).** Prompted by a live false-wake loop: the turn UI is
now a **centered modal** — dimmed scrim + a card with status, animated waveform, and a large red
**Stop** button that hard-cancels the turn. The card is hosted on whichever window is on top:
`TurnOverlay` (`TYPE_APPLICATION_OVERLAY`) for wake-word turns, and **inside the VoiceInteractionSession
content view** for assist-gesture turns (that session window greys the screen and sits above the
overlay, so the Stop button must live in it — fixing an observed "can't tap stop"). A spoken
**"goodbye"** closer (matched from the server's `input_audio_transcription.completed`) ends the turn
immediately and recycles the socket instead of leaving the mic hot through the 6 s follow-up window.

False-accept hardening: a **consecutive-frame debounce** (reject single-frame spikes) and a
**post-turn refractory/settle** window (discard + reset detection briefly after a turn so trailing
audio can't re-trigger), both tunable in Settings alongside the threshold. A **pre-roll buffer**
captures from turn start and flushes the connect-gap audio on `session.created`, so one-breath
openings ("Hey Jarvis, what's the weather") aren't clipped. Remaining Phase 7: an empirical
threshold/debounce sweep with documented numbers.

**Observed s2s event dialect** (pinned during Phase 2; the client is tolerant but for reference):
the server emits `session.created` (no `session.updated`), `input_audio_buffer.speech_started/stopped`,
`conversation.item.input_audio_transcription.completed`, `response.created`,
`response.output_audio.delta` (audio payload in `delta`), `response.output_audio.done`,
`response.output_audio_transcript.done`, `response.done`. It **rejects** a client `session.update`
(`unknown_or_invalid_event`) — the session is configured server-side.

## Build & run

Requires Android Studio (2026.1.1 verified; bundles JDK 17 + Gradle). On a non-rooted machine you
do not need a separate JDK/SDK install.

1. **Open the project** in Android Studio (`File → Open` → this folder). On first sync, Android
   Studio generates the Gradle wrapper jar (`gradle/wrapper/gradle-wrapper.jar`) and writes the
   SDK path into `local.properties`.
2. **Configure secrets:** copy `local.properties.example` to `local.properties` and fill in
   `s2s.host` / `s2s.model` / `s2s.token`. (`local.properties` is git-ignored.) These are
   surfaced as `BuildConfig.S2S_HOST/MODEL/TOKEN`. They are unused until Phase 2 — an empty
   value still builds.
3. **Run** the `app` configuration on a connected GrapheneOS device, or build and sideload:
   ```
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

### Phase 0 device-side prerequisites (one-time, your hands)

- A Pixel running **GrapheneOS** (SDK 33+), USB debugging on; confirm the per-app **Network**
  toggle is granted (default).
- Install **Organic Maps** or **OsmAnd** from **F-Droid** (used for `geo:` / `google.navigation:`
  intents starting in Phase 4).

## Project layout

```
app/src/main/java/com/homelab/voiceassistant/
  MainActivity.kt        Phase 0 launcher (toolchain proof)
  audio/                 Phase 2 — 48 kHz capture + 48→24 / 48→16 resamplers, 24 kHz playback
  voice/                 Phase 1 — VoiceInteractionService trio (Digital assistant role)
  realtime/              Phase 2 — RealtimeClient (OkHttp WS) + ConversationController
  wake/                  Phase 3 — openWakeWord detector + mic FGS
  tools/                 Phase 4 — ToolRouter + phone-action tools
  media/                 Phase 4 (optional) — NotificationListener rich media control
```
