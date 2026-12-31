# GrapheneOS Voice Assistant — Phased Development Plan

A delivery plan for the GrapheneOS, Google-free, on-device-triggered voice assistant
described in [graphene-assistant-plan.md](graphene-assistant-plan.md). That document is the
technical reference (architecture, manifest, code shapes). This document is the **execution
plan**: ordered phases, each with a concrete objective, scope, deliverables, and a measurable
exit criterion you can demo before moving on.

- **Target:** GrapheneOS on Pixel, `minSdk = 33`, `targetSdk = 35`, Kotlin.
- **Backend:** your OpenAI-Realtime-GA-compatible s2s server (`winoiknow/encadence-speech2speech`) at
  `wss://YOUR-HOST/v1/realtime`. You own both ends of the wire protocol.
- **Guiding constraint:** no Google services anywhere in the path — no Play Services, no FCM,
  no Google `SpeechRecognizer`, no SafetyNet/Play Integrity.

---

## Status

Phases 0–8 are delivered (v0.8.0), and v0.9.0 to v0.12.1 add the features listed under
[v0.9 additions](#v09-additions). Open items, all optional or verification-only: a clean-device
walkthrough of onboarding and the test matrix, `ToolRouter` unit tests, "test connection" buttons,
token-at-rest encryption, and Bluetooth car-mode verification.

---

## How to read this plan

Each phase is independently demoable and de-risks the next one. Phases 0–5 are the critical
path to a working assistant; 6–8 are productization and optional depth. The ordering mirrors
the source document's §11 build order but front-loads the decisions and environment work that
otherwise stall you mid-phase.

| Phase | Title | Outcome you can demo |
|---|---|---|
| 0 | Foundations & decisions | Project builds, device flashed, key choices locked |
| 1 | Assistant role skeleton | Assist gesture lands in your `onShow` |
| 2 | Realtime speech-to-speech | Spoken round-trip with the server, no tools |
| 3 | Wake word (openWakeWord) | wake word with screen off starts a turn, fully offline |
| 4 | Phone tools | "Call Mom", "text X", "navigate to Y" work end-to-end |
| 5 | Hardening & reliability | Survives reboot, drops, barge-in, doze |
| 6 | Onboarding & settings | First-run flow grants every permission/role cleanly |
| 7 | Wake-word tuning (optional) | Tuned accuracy/latency, documented numbers |
| 8 | Test, package, release | Signed build, test matrix green, install docs |

---

## Phase 0 — Foundations & decisions (do this before writing feature code)

**Objective:** remove every "we'll decide later" that would force a rewrite, and get a buildable
skeleton onto a real GrapheneOS device.

The source document flags three decisions as "loose ends worth deciding early." Treat them as
Phase 0 gates because each one changes code you'd otherwise write twice.

### Decisions to lock
1. **Wake-word vendor — LOCKED: openWakeWord.** Fully FOSS, no AccessKey, no license callout,
   no network at rest — consistent with the self-hosted/Google-free posture. Runs ONNX/TFLite
   models via `onnxruntime-android` with our own melspectrogram preprocessing (§6 openWakeWord
   variant). We accept the extra ML legwork (preprocessing + bundled model files) and drop
   Porcupine entirely. Still build the detector behind a `WakeWordDetector` interface so the
   keyword model and thresholds can change without touching the mic arbiter.
2. **Audio sample rate — LOCKED: capture 48 kHz, resample to 24 kHz on send.** Pixel mics
   capture at **48 kHz** per the Android standard; speech2speech expects **24 kHz PCM16** as the
   OpenAI Realtime standard. The app therefore owns a **48→24 kHz downsample** on the capture
   path before `input_audio_buffer.append`, and plays back the server's **24 kHz** output
   directly (no resample on the playback path — the `AudioTrack` runs at 24 kHz). Build the
   resampler as a small, testable DSP component (integer 2:1 decimation with an anti-alias
   low-pass is the simplest correct approach for 48→24). Note the separate rate need in
   decision 1's wake path: openWakeWord operates on **16 kHz**, so the wake detector consumes a
   48→16 kHz downsample of the same capture stream — two independent resample targets off one
   48 kHz `AudioRecord` source.
3. **Call/SMS depth — LOCKED: intents now, roles deferred to Phase 4 (stretch).** Ship with
   intents (`ACTION_CALL`, `SmsManager`) — they cover "call/text X" without taking on the
   default dialer/SMS roles. Taking the `android.app.role.DIALER` / `android.app.role.SMS` roles
   (needed only for call screening, in-call UI, or MMS) is explicitly **deferred to a Phase 4
   stretch item**, evaluated only if a concrete need surfaces. Phases 0–3 assume the intent path.

### Scope / tasks
- Create the Android Studio project, Kotlin, module `build.gradle.kts` per §3 (OkHttp,
  kotlinx-serialization, coroutines, `onnxruntime-android` for openWakeWord — **not** the
  Porcupine SDK).
- Establish package id (e.g. `com.you.assistant`), app module layout matching the source's component
  names (`.voice`, `.wake`, `.media`, `ToolRouter`, `RealtimeClient`).
- Wire `BuildConfig` fields for s2s host, model id, and auth token — injected from
  `local.properties`/gradle, never committed. (No Porcupine AccessKey: openWakeWord needs none.)
- Prepare the device: flash/confirm GrapheneOS, confirm the **Network** per-app toggle behavior,
  install **Organic Maps** or **OsmAnd** from F-Droid (for `geo:` / `google.navigation:` later).
- Verify toolchain end to end: `adb install -r app-debug.apk` runs an empty launcher Activity.
- Set up source control, `.gitignore` for secrets/keys, and a short `README` pointing at this
  plan and the reference doc.

### Deliverables
- Buildable, installable empty app on the GrapheneOS device.
- A short `DECISIONS.md` (or section in README) recording the three locked choices + rationale.

### Exit criteria
- `adb install -r` succeeds and the app launches on-device.
- The three Phase-0 decisions are written down and the s2s server is reachable from the device's
  network (a manual `wscat`/curl probe from any host on the same network is enough).

---

## Phase 1 — Assistant role skeleton

**Objective:** become a selectable "Digital assistant app" and prove the OS assist trigger lands
in your code. No audio, no socket yet.

### Scope / tasks
- Implement the trio from §4.2 / §5:
  - `AssistantInteractionService : VoiceInteractionService` (manifest-guarded by
    `BIND_VOICE_INTERACTION`, with `android.voice_interaction` meta-data).
  - `AssistantSessionService : VoiceInteractionSessionService` returning `AssistantSession`.
  - `AssistantRecognitionService : RecognitionService` (minimal — required for selectability).
- Add `res/xml/interaction_service.xml` and `res/xml/recognition_service.xml`
  (`supportsAssist=true`, `supportsLaunchVoiceAssistFromKeyguard=true`).
- In `AssistantSession.onShow`, render a thin overlay and log the trigger reason
  (`ASSIST_GESTURE`). Stub `ConversationController.startTurn(reason)`.
- Add a `SettingsActivity` (can be empty) since the XML references it.
- Declare manifest permissions from §4.1 (only those needed now; runtime ones are requested
  later at first use).

### Deliverables
- App appears under **Settings → Apps → Default apps → Digital assistant app** and can be
  selected.
- `onShow` overlay visible on trigger.

### Exit criteria (from §10)
- `adb shell cmd role get-role-holders android.app.role.ASSISTANT` shows the app after selection.
- `adb shell dumpsys voiceinteraction | grep -i assistant` finds the service.
- `adb shell am start -a android.intent.action.ASSIST` **and** `adb shell input keyevent 219`
  both land in `onShow` (confirmed in logcat), including over the lockscreen.

---

## Phase 2 — Realtime speech-to-speech socket

**Objective:** a clean spoken round-trip to the s2s server with **no tools** — you speak, the
model speaks back. This is the heart of the app; everything else hangs off it.

### Scope / tasks
- **On-device server configuration (not baked into the APK).** The s2s endpoint, model id, and
  auth token are **per-user runtime data**, entered on-device via a Settings UI and persisted in
  app storage (`ServerConfig` over SharedPreferences) — so one APK works for any user/server.
  `RealtimeClient` reads its host/model/token from `ServerConfig` at turn start. `BuildConfig.S2S_*`
  (from `local.properties`) is a **developer-only default** that seeds the fields on first run; it
  is never the shipping mechanism. A fuller Settings/onboarding surface still lands in Phase 6 —
  this is the minimal editor needed to talk to a server. (Token-at-rest encryption is a Phase 5
  hardening item.)
- `RealtimeClient` over OkHttp `WebSocket` per §7: connect with auth header, `pingInterval`
  to keep the socket warm, `WebSocketListener` for open/message/failure.
- On `onOpen`, send `session.update` per §7.1 (GA shape: `session.type = "realtime"`,
  `session.audio.input/output`, instructions, `tool_choice` but empty `tools`).
- **Pin the wire dialect:** log the first session's events in `onMessage` and align client event
  names to what the server actually emits (`session.created`/`updated`, output-audio delta event
  name, speech-started event). The source warns GA renamed several streaming events.
- Audio capture (§7.2): `AudioRecord` (`VOICE_RECOGNITION` source) at **48 kHz** PCM16 mono,
  **downsample 48→24 kHz** (the resampler from Phase 0), base64-encode the 24 kHz frames →
  `input_audio_buffer.append`. Use `server_vad` so you don't manually commit.
- Audio playback (§7.3): `AudioTrack` (`USAGE_ASSISTANT`, `CONTENT_TYPE_SPEECH`, MODE_STREAM) at
  **24 kHz** — decode the server's 24 kHz output-audio deltas and write them straight to the
  track (no playback-path resample).
- Request `RECORD_AUDIO` at first listen.
- Wire `ConversationController.startTurn` (stubbed in Phase 1) to open the socket, stream mic,
  and play responses; end the turn cleanly.

**Observed event dialect (pinned):** `session.created`, `session.updated` (ACK to our audio-format
`session.update`), `input_audio_buffer.speech_started/stopped`,
`conversation.item.input_audio_transcription.completed`, `response.created`,
`response.output_audio.delta` (audio payload in `delta`), `response.output_audio.done`,
`response.output_audio_transcript.done`, `response.done`. Persona, voice, and tools are configured
server-side; the client's `session.update` declares only its 24 kHz PCM format (see v0.9 additions).

### Deliverables
- Trigger assist (Phase 1 path) → speak → hear the model respond, full duplex over the socket.

### Exit criteria
- `session.created`/`session.updated` logged on open.
- A spoken question gets a spoken answer with acceptable latency; the 48→24 kHz capture
  downsample and 24 kHz playback are clean — no aliasing, pitch shift, or glitches.
- Socket and audio teardown leave no orphaned mic capture (green dot clears).

---

## Phase 3 — Wake word foreground service

**Objective:** hands-free, screen-off activation via the wake word, with clean microphone ownership
handoff between the detector and the realtime turn.

### Scope / tasks
- `WakeWordService : Service` with `foregroundServiceType="microphone"` (§4.3), started from a
  **permitted starter** — `VoiceInteractionService.onReady()` or an Activity the user opened
  (§2: you can't freely start a mic FGS from the background on Android 14+).
- **Prerequisite — onnxruntime 16 KB page alignment.** GrapheneOS flagged (Phase 2) that
  `onnxruntime-android` 1.19.0's native libs (`libonnxruntime.so`, `libonnxruntime4j_jni.so`)
  are **not 16 KB-aligned**; on a 16 KB-page device they won't load at all. Before wiring the
  detector, bump to an onnxruntime release that ships 16 KB-aligned libs (1.20+) and re-verify on
  device.
- openWakeWord integration per §6 (openWakeWord variant): run the **48 kHz** `AudioRecord` loop,
  **downsample 48→16 kHz** (openWakeWord operates on 16 kHz), feed those frames through the ONNX
  pipeline via `onnxruntime-android`, threshold the detection score, and call
  `ConversationController.startTurn(reason = WAKE_WORD)` on detection. openWakeWord runs **three**
  ONNX models: a shared `melspectrogram.onnx` and `embedding_model.onnx` (framework models, always
  bundled in `assets/`), plus the **wakeword classifier** model (built-in or custom, below).
- Expose the detector behind a `WakeWordDetector` interface so the keyword model, score
  threshold, and preprocessing can be tuned without touching the mic arbiter.

- **Wake-word model management (built-in default + custom, configured on-device).** Mirrors the
  server-config approach — the active wake model is **per-user runtime data**, set in the same
  on-device Settings, never hard-baked as the only option.
  - **Built-in (testing & shipping default):** ship one or more pretrained openWakeWord
    classifiers in `assets/wakeword/` (default: `hey_jarvis`, swappable). Selectable by name.
  - **Custom `.onnx`:** the user supplies their own classifier two ways, for ease of use:
    1. **Point to a local file** — Storage Access Framework (`ACTION_OPEN_DOCUMENT`, content URI;
       no storage permission needed).
    2. **Download from a URL** — fetched via OkHttp (`INTERNET` already declared).
  - **Copy-on-configure:** whichever path is used, the model is **copied/downloaded into
    app-private storage** (`filesDir/wakeword/<name>.onnx`) and the detector loads it from there at
    runtime — never directly from the external location (survives source moves; no runtime URI/SAF
    or network dependency; consistent with network-free-at-rest).
  - **Validation:** accept **`.onnx` only**; a `.tflite` (or non-ONNX) file triggers an explicit
    error (the ONNX runtime path can't load TFLite). Validate the model **loads in onnxruntime at
    configure time** before activating it, and report success/failure in the UI.
  - **Config storage:** extend the on-device config (`WakeConfig`, alongside `ServerConfig`) with
    `mode` (built-in name vs. custom), the active model id/path, and the detection threshold.
    Settings UI: a model picker (built-ins + "Custom…"), a file-pick button and a URL field for
    custom, and a sensitivity control (tuned in Phase 7).
- **Mic ownership rule (§6):** never run wake-word capture and realtime capture on the same
  `AudioRecord` simultaneously. On detection, stop the detector's capture loop, hand the mic to
  `RealtimeClient`, and resume detection after the turn ends. Implement this as a single arbiter
  so the two paths can't both hold the mic.
- Persistent notification for the FGS; `POST_NOTIFICATIONS` requested.
- `BootReceiver` (§4.3) registered (full boot-restart behavior is finished in Phase 5).

### Deliverables
- Say the **built-in** keyword with the screen off → a turn starts and connects to the socket.
- Configure a **custom `.onnx`** (via file pick **and** via URL) in Settings → it copies into app
  storage, validates, and becomes the active detector.

### Exit criteria (from §10)
- `startTurn(WAKE_WORD)` appears in logcat on keyword, screen off.
- A custom `.onnx` supplied by file-pick or URL is copied to app storage, loads, and detects; a
  `.tflite`/invalid file is rejected with a clear error and does not become active.
- Green mic indicator behaves correctly: present while listening, no double-capture.
- `adb shell dumpsys activity services com.you.assistant` shows the microphone FGS running.
- Mic cleanly returns to the wake-word detector after a realtime turn ends.
- **No outbound network traffic from the wake detector at idle** (openWakeWord runs fully
  offline) — verify with a network monitor while the device sits idle listening.

---

## Phase 4 — Phone functions as device-tool webhooks

**Objective:** the model drives real Android actions. **Architecture (revised from source §8):**
the realtime harness can't forward function calls to the client, so device actions are delivered
as **webhooks from the Hermes agent to a token-secured HTTP server on the phone** — contract in
[DEVICE_TOOLS.md](DEVICE_TOOLS.md). Build the `ToolRouter` once, expose it over the webhook
server, then implement tools **one at a time**.

### Scope / tasks

**Framework first:**
- **Webhook server on the device:** a small embedded HTTP server (NanoHTTPD) bound to the LAN on
  a configurable port (default 8767), running in a foreground service so Hermes can reach it.
  Routes `POST /tool/<name>` → `ToolRouter`, plus `GET /health`.
- **Token security:** generate a random device token on first run; require
  `Authorization: Bearer <token>` on every tool call (401 otherwise). Shown in Settings so the
  user can paste it into the Hermes skill config.
- **`ToolRouter`:** parse JSON args, run the Android action, return the JSON result shape from the
  contract. Each tool requests/uses its runtime permission.
- **Config UI:** show the device's webhook base URL (IP:port), the token (copyable), and an
  enable toggle. Hermes side (the skill that POSTs these webhooks) is the user's to wire from
  [DEVICE_TOOLS.md](DEVICE_TOOLS.md).
- **`curl` is the test harness:** the dev PC is on the same LAN, so each endpoint is verified by
  curling it with the token — no Hermes round-trip needed to validate the device side.

**Tools in build order (§11):**
1. **`lookup_contact`** (`READ_CONTACTS`) — resolve name → numbers via
   `ContactsContract.CommonDataKinds.Phone`; return candidates so the model can disambiguate
   verbally (§8.3).
2. **`place_call`** (`CALL_PHONE`) — `ACTION_CALL` to `tel:`. Optionally answer/reject with
   `TelecomManager` (`ANSWER_PHONE_CALLS`) (§8.1).
3. **`send_sms`** (`SEND_SMS`) — `SmsManager.sendTextMessage`; reading threads via
   `Telephony.Sms` (`READ_SMS`) if needed (§8.2).
4. **`music_control`** — Tier 1: `AudioManager.dispatchMediaKeyEvent` (no special access).
   Add the `NotificationListenerService` + `MediaSessionManager` rich path (§8.5) only when you
   want metadata / to target a specific session.
5. **`navigate`** — `geo:` and `google.navigation:` intents to Organic Maps/OsmAnd (§8.4);
   `ACCESS_FINE_LOCATION` for "navigate from here"/"where am I" via OS `LocationManager`
   (no fused/Google location).
- Destructive-action confirmation (call/SMS) was originally **Hermes-side** (verbal). Superseded in
  Phase 7 by the on-device cancel window.

**Stretch (deferred from Phase 0 decision 3 — build only if a concrete need surfaces):**
- Take the **default dialer** role (`android.app.role.DIALER`) for call screening / in-call UI,
  and/or the **default SMS** role (`android.app.role.SMS`) for MMS or canonical-messenger
  behavior (§8.1, §8.2). These are role grants via Settings/`RoleManager`, not runtime prompts.
  The intent path above is the baseline; only escalate to roles when screening, in-call UI, or
  MMS is actually required.

### Deliverables
- Token-secured webhook server on the device implementing the [DEVICE_TOOLS.md](DEVICE_TOOLS.md)
  contract; each tool demoable by `curl` from the LAN.
- Settings shows the webhook URL + token; once the Hermes skill is wired, end-to-end:
  "call &lt;contact&gt;" → Hermes → `POST /tool/lookup_contact` → `POST /tool/place_call` → call placed.

### Exit criteria
- Each `POST /tool/<name>` with a valid token performs the Android action and returns the
  contract's JSON; a missing/wrong token returns 401.
- `navigate` opens the F-Droid maps app with the correct destination; graceful fallback from
  `google.navigation:` to `geo:` when no handler resolves.
- The webhook server is reachable on the LAN while running and is gated by the enable toggle.

---

## Phase 5 — Hardening & reliability

**Objective:** the assistant survives real-world conditions — dropped sockets, interruptions,
reboots, and battery optimization.

### Scope / tasks (from §11 step 5)
- **Reconnect/backoff (DONE):** `RealtimeClient.onFailure` → bounded exponential backoff reconnect
  (500 ms → 8 s cap, 5 attempts) on a single-thread scheduler, transparent to the turn — a
  deliberate `close()` or a clean server close stays terminal; only failures retry. The retry
  ladder resets on a healthy `session.created`. Each reconnect is a fresh server session, so the
  controller re-injects the user context on every `onSessionReady`; in-flight audio across the gap
  is dropped. `onError` surfaces (ending the turn) only after the cap is hit.
- **Barge-in:** on `input_audio_buffer.speech_started` (or the server's equivalent), flush the
  `AudioTrack` so the user can interrupt the assistant mid-utterance (§7.3).
- **Echo cancellation + turn-taking (deferred from Phase 3).** Observed in Phase 3: with no AEC,
  the mic captures the assistant's own playback, which fires `speech_started` and keeps a wake
  turn from auto-closing (it ran to the 60 s max-duration cap instead of the ~6 s follow-up
  window). Fix needs acoustic echo cancellation (e.g. `AudioRecord` with
  `VOICE_COMMUNICATION` source + `AcousticEchoCanceler`, or server-side AEC) and/or gating mic
  input during playback. Until then the turn lifecycle is functional but "wonky".
- **Boot restart (DONE — verified on a real reboot):** two paths, because Android 14+ forbids
  starting a **microphone** FGS from a background context like a `BOOT_COMPLETED` receiver.
  - *Wake mic FGS:* restored by the **assistant role** — at boot (after first unlock) the system
    re-binds `AssistantInteractionService`, whose `onReady()` starts `WakeWordService` from that
    permitted-starter context (logcat confirms `Background started FGS: Allowed … ACTIVITY_STARTER`).
  - *Webhook server (`specialUse`):* restored by `BootReceiver` (`RECEIVE_BOOT_COMPLETED`), which
    *can* legally start a non-while-in-use FGS from boot. The receiver deliberately does **not**
    touch the mic FGS.
  - **Critical finding for Phase 6:** the onboarding must make the app the **VoiceInteractionService**
    (sets `secure voice_interaction_service`), not merely the assist-role holder (`secure assistant`).
    Granting only the role (e.g. `cmd role add-role-holder`) leaves `voice_interaction_service`
    empty, so the system never binds the VIS at boot and the wake listener does **not** auto-restart.
    Selecting the app via **Settings → Apps → Default apps → Digital assistant app** sets both.
- **Battery survival (DONE):** Settings exposes an **"Allow unrestricted battery use"** control
  (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, with `PowerManager.isIgnoringBatteryOptimizations`
  status), so the OS doesn't Doze-kill the always-on listener (§2). Folded into Phase 6 onboarding.
- **Mic arbiter robustness (DONE):** the whole `startTurn` setup runs under a try/catch that calls
  `endTurn()` on any throwable, and `endTurn()` isolates each teardown step in `runCatching` so a
  failure can't skip `MicArbiter.endExclusive()` — the wake-word loop can always reacquire the mic.
- **Network resilience (DONE):** `startTurn` pre-checks for an INTERNET-capable active network
  (`ConnectivityManager`); with the GrapheneOS per-app Network toggle off / airplane mode it logs a
  clear message and aborts before lighting the mic or churning reconnects — no crash. Verified
  on-device (airplane mode + assist trigger → "no usable network — not starting turn").

**UX / visibility (added — addressed before Phase 6 onboarding):**
- **App icon (DONE):** adaptive launcher icon shipped in the APK (`mipmap-anydpi-v26` + vector
  `ic_launcher_background`/`ic_launcher_foreground`, with a `monochrome` layer for themed icons) —
  a microphone-and-soundwaves mark. Replaces the placeholder `@android:drawable/sym_def_app_icon`.
- **Turn visualization (DONE):** a floating bar-waveform overlay (`ui/TurnOverlay` +
  `ui/WaveformView`, `TYPE_APPLICATION_OVERLAY`) shown over any app for the duration of a turn,
  driven by `ConversationController`. **Green** while the assistant is hearing the user, **blue**
  while it speaks; bar heights track live audio RMS (`PcmUtil.rms`). Needs the "Display over other
  apps" grant (`SYSTEM_ALERT_WINDOW`) — exposed in Settings and folded into Phase 6 onboarding;
  silently skipped (turn still works) if not granted.
- **Standing instructions injection (DONE):** a multi-line "Standing instructions" field in
  Settings (`ServerConfig.instructions`) holding the user's need-to-know context. Injected at the
  start of every turn as a `conversation.item.create` **system** message
  (`RealtimeClient.sendUserContext`) — *not* `session.update`, since the server owns the persona.
  Layers per-user context on top of the server-side persona; tolerant if the server ignores it.

### Deliverables
- Demo: pull Wi-Fi mid-turn → reconnects; interrupt the assistant → it stops; reboot → wake
  word works again without opening the app.

### Exit criteria
- Socket drop recovers automatically with bounded backoff.
- Barge-in flushes playback within one audio buffer.
- After reboot, keyword detection works with no manual app launch (given battery-unrestricted).
- 12+ hour idle soak: listener still alive, no runaway battery.

---

## Phase 6 — Onboarding, permissions & settings

**Objective:** a first-run flow that gets a non-developer through every grant, role, and special
access without `adb`.

**Status: core flow DONE.** Implemented as a **"Setup & permissions" checklist** at the top of the
settings screen (`MainActivity`) — it serves as both the first-run onboarding and the ongoing
status surface. Each row shows granted (✓, button disabled) vs. missing (button enabled) and does a
one-tap fix: Digital assistant (role picker, with the `voice_interaction_service` binding check
below), Microphone, Notifications, Phone actions (contacts·calls·SMS, pre-granted because the
webhook tools have no Activity to prompt from), Display over other apps, Unrestricted battery.
Runtime perms via `RequestMultiplePermissions`; role via `RoleManager.createRequestRoleIntent`;
overlay/battery via their Settings intents. Verified on-device: the checklist accurately reflects
real grant state (e.g. correctly flags battery as the one outstanding item). Retires the adb grants.

### Scope / tasks
- Guided onboarding requesting, in order: notifications, mic, then per-feature runtime perms
  (calls, SMS, contacts) — DONE via the checklist (each row requests on tap). Location is requested
  separately, only when the user turns on location sharing (v0.9); `navigate` itself doesn't need it.
- **Role/special-access steps that aren't runtime prompts** (§9): deep-link the user to set the app
  as **Digital assistant app**, grant **Notification access** (if using rich music), grant
  **"Display over other apps"** (turn overlay), and set **battery: Unrestricted**. Use `RoleManager`
  where available; otherwise open the right Settings screen with instructions.
  - **Must set `voice_interaction_service`, not just the assist role** (Phase 5 finding): the
    Digital-assistant selection has to bind our `VoiceInteractionService` (which sets
    `secure voice_interaction_service`), or the wake listener won't auto-restart at boot. Selecting
    via **Settings → Default apps → Digital assistant app** does this; granting only the
    `android.app.role.ASSISTANT` role does not. Onboarding should verify `voice_interaction_service`
    points at us and re-route the user to the correct Settings screen if only the role is set.
  - The overlay (`SYSTEM_ALERT_WINDOW`) and battery (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) grants
    already have status+grant controls in Settings (Phase 5) — onboarding just sequences them.
- `SettingsActivity` (already referenced since Phase 1): s2s host/model/token — DONE; wake-word
  sensitivity + model selection — DONE (Phase 3); standing instructions — DONE (Phase 5). Optional
  niceties not yet built: "test connection"/"test my voice" buttons, enable/disable rich music
  control. (Sample rates are fixed per Phase 0 — not user-configurable.)
- A status surface showing what's granted vs. missing, with one-tap fixes — DONE (the checklist).
- **Notification access** (`NotificationListenerService`) is only needed for the *rich* music path
  (metadata / targeting a session); the shipped `music_control` uses `dispatchMediaKeyEvent` (no
  special access), so it's deferred until/if rich media control is added.

### Deliverables
- Fresh install → onboarding → fully functional assistant with no terminal commands. **DONE** — the
  checklist grants every permission/role from the UI; no `adb` needed.

### Exit criteria
- A clean device reaches a working "&lt;wake-word&gt;, call X" purely through in-app UI — checklist
  + existing wake/server/tools sections cover every grant; **pending a clean-device walkthrough** to
  confirm end to end.
- Settings changes (host, voice, sensitivity) take effect without reinstall — met (saved to prefs,
  detector reloads on save).

---

## Phase 7 — Wake-word accuracy & latency tuning (DONE)

**Objective:** the openWakeWord detector (built in Phase 3) is good enough for daily use —
acceptable false-accept / false-reject rates and low wake→turn latency. This is now a tuning
phase, not a vendor swap (openWakeWord was locked in Phase 0).

**Status:** complete and validated in real use. Turn-control safety, false-accept hardening, the
pre-roll/connect-gap buffer, and on-device Silero VAD turn-taking are all done and verified on a
real Pixel. The threshold/debounce knobs were validated through live wake testing (consistent
real-wake hits at the defaults, no observed false-accept loops) rather than a formal logged sweep;
the knobs remain on-device tunable if conditions change.

### Immediate turn-control safety (DONE — prompted by a live false-wake loop)

A false wake on background noise left a turn with no manual escape, and the hot mic kept feeding
the LLM from ambient sound. Fixed before tuning:
- **Modal, centered cancel UI — on both surfaces.** A dimmed scrim + centered card (status label +
  animated waveform + a large red **Stop** button) replaces the old bottom strip. Crucially, it's
  rendered on **whichever window is on top for the turn type**, because they differ:
  - *Wake-word turns* have no session window → the `TurnOverlay` (`TYPE_APPLICATION_OVERLAY`,
    touchable) is topmost; its Stop button cancels.
  - *Assist-gesture turns* put the **VoiceInteractionSession** window on top (it greys the whole
    screen), which sat *above* `TurnOverlay` and blocked its Stop button (observed live: "can't tap
    stop"). Fixed by hosting the same card **inside the session content view** (`voice_session.xml`
    + `AssistantSession`): Stop → `hide()` → `onHide` → `endTurn`. `TurnOverlay` is now shown for
    wake turns only; `ConversationController.attachTurnUi` feeds the session card's waveform.
  - Verified on-device: tapping Stop in the assist card fires `Stop tapped → onHide → endTurn`.
- **Spoken "goodbye" closer:** `RealtimeClient` surfaces `input_audio_transcription.completed`;
  `ConversationController.onUserTranscript` matches a closer phrase ("goodbye"/"good bye"/"good-bye")
  and calls `endTurn()` immediately — closing the socket and returning the mic to the wake detector
  instead of leaving it hot through the 6 s follow-up window (where background noise can re-loop).
  Transcript plumbing verified live (transcripts logged); the socket recycles on the next wake.
- *Follow-up:* consider making the closer phrase(s) user-configurable and shortening or adapting
  the follow-up window under sustained ambient noise.
- **On-device VAD turn-taking (DONE — Silero v5).** Replaced the blind 6 s hot-mic follow-up with
  on-device voice-activity detection (`audio/SileroVad` — official Silero v5 ONNX in
  `assets/vad/silero_vad.onnx`, reuses the openWakeWord ONNX runtime; ~1 % of a core, single-thread
  no-spin). `AudioCapture` exposes a live 48→16 kHz tap (built only when VAD is on). Behaviors:
  - **End-of-turn anchored to playout, not `response.done`.** `AudioPlayer.isDrained()` (queue empty
    *and* the playout head has reached every written frame) gates the grace start, so the window
    counts real post-reply silence instead of starting while buffered audio is still playing.
  - **VAD-driven close:** after a reply the wake turn closes once the user has been locally silent
    for `WakeConfig.followupGraceMs` (default **4 s**); a live follow-up keeps pushing it out, and
    non-speech noise (which Silero scores ~0) never extends it.
  - **Wire-gating in the idle phase:** between a reply and the next real utterance, only
    VAD-confirmed speech reaches the server (300 ms pre-roll so onsets aren't clipped, 1 s hangover
    so the server still endpoints normally), so background noise can't reach the server to loop.
    The initial post-wake utterance is never gated.
  - Tunables in `WakeConfig`: `vadEnabled`, `vadThreshold` (0.35), `vadHangoverMs` (1000),
    `followupGraceMs` (4000). VAD off → exact legacy blind-window behavior.
  - **Silero v5 gotcha (fixed):** the model input is `[1, 576]` — 512 new samples **plus the
    previous step's 64-sample context prepended**; feeding bare `[1, 512]` returns ~0 for all audio.
    Verified live: `speech START p=0.95` on follow-ups, multi-turn held open, "Goodbye" closed at once.
  - *Limit:* mid-utterance patience past the server's ~700 ms endpoint is a server-side
    `silence_duration_ms` knob — the server owns VAD configuration.
- **Destructive-action cancel window (DONE):** `place_call`/`send_sms` fire immediately but pop a
  brief modal countdown ("Calling Mom… ✕ Cancel", `ui/ActionConfirm`, default 3 s via
  `WebhookConfig.confirmDestructiveMs`) and proceed unless cancelled — so the agent can dial without
  a verbal confirmation round trip (which cost a full second cold session). Cancelling returns
  `{ok:false, error:"cancelled by user"}` and does not place the call/SMS. Verified on-device via a
  USB-forwarded webhook: overlay renders, blocks the call, and Cancel aborts cleanly.

### False-accept hardening (DONE — first tuning pass)

Three knobs now reduce false wakes and the re-trigger loop, all on-device tunable in Settings:
- **Consecutive-frame debounce** (`WakeConfig.triggerFrames`, default 2): the score must clear the
  threshold for N consecutive 80 ms steps before firing (`OpenWakeWordDetector`), rejecting
  single-frame transients (TV/clatter) at a small latency cost.
- **Post-turn refractory/settle** (`WakeConfig.refractoryMs`, default 1500 ms): on `endTurn` the
  `MicArbiter` records a settle deadline; the wake loop reacquires the mic but **discards audio and
  resets the detector** until it passes, so trailing conversation/background can't immediately
  re-trigger. Verified live: `endTurn → post-turn settle — wake suppressed → wake re-armed (~1.5 s)`.
- **Detection threshold** slider (existing) — the primary sensitivity lever.

**Pre-roll / connect-gap buffer (DONE).** Capture now starts at turn start and **buffers locally
until the socket is ready** (`AudioCapture` ring, capped at 6 s), then flushes the buffer in order
on `session.created` before streaming live (`goLive`). This covers the socket-connect gap so words
spoken right after the wake word in one breath ("Hey Jarvis, what's the weather") aren't clipped.
Verified live: `capture started (buffering) → session.created → going live — flushed N bytes`. The
acknowledge chime + "listening" cue moved to turn start (mic is hot/buffering then; AEC cancels the
chime from the buffer). Trade-off: the mic now lights at turn start rather than at `session.created`
— fine for a user-initiated turn. *Residual:* the ~mic-handoff latency between the wake firing and
capture acquiring the mic (~0.5–0.7 s, while the wake loop releases) is still uncaptured; covering
it would require the wake loop to buffer and hand off — a follow-up if one-breath openings still clip.

### Scope / tasks
- ~~Train or refine the custom keyword model; evaluate against built-in baselines.~~ Built-in
  `hey_jarvis` locked in; custom-model import (file/URL) shipped in Phase 6.
- ~~Sweep the detection score threshold~~ — validated in live wake testing at the defaults
  (threshold 0.5, `triggerFrames` 2); on-device tunable. No formal logged sweep performed.
- Tune the melspectrogram preprocessing and frame/window sizing for the Pixel mic — *not needed*;
  the stock openWakeWord front-end performs well on the Pixel mic in testing.
- ~~Measure and reduce wake→turn latency~~ — pre-roll/connect-gap buffer shipped (no clipped
  opening words); on-device Silero VAD makes follow-ups seamless.
- ~~Expose threshold and model selection in Settings~~ — done in Phase 6 Settings. *(VAD tunables
  `vadThreshold`/`followupGraceMs`/`vadHangoverMs` are config-backed at sensible defaults; surfacing
  them in the Settings UI is an optional follow-up.)*

### Deliverables
- A tuned keyword model + threshold validated in real use (defaults), on-device tunable. **Met.**

### Exit criteria
- ✅ False-accept/false-reject acceptable in realistic conditions (real-wake hits consistent at the
  defaults; no false-accept loops observed; VAD wire-gating prevents ambient-noise turn-keepalive).
- ✅ Wake→turn latency feels responsive; no clipped opening words (pre-roll buffer).
- ✅ Already-confirmed in Phase 3: no outbound network traffic at idle.

---

## Phase 8 — Test, package & release

**Objective:** a repeatable test matrix and a clean, documented install.

**Status (v0.8.0):** test matrix ([TEST_MATRIX.md](TEST_MATRIX.md)), signed release APK (release
`signingConfig` from git-ignored `local.properties`; `CN=winoiknow`, RSA v2), and install guide
([INSTALL.md](INSTALL.md)) are **done**. Release published at the `v0.8.0` tag with the APK attached.
Outstanding (optional): Robolectric unit tests for `ToolRouter`, and a physical walk of the full
matrix on a freshly-wiped device by a second person.

### Scope / tasks
- **Test matrix** consolidating §10:
  - Wake word (screen off, indicator), socket (session events on open), each tool in isolation
    (debug entry point), full end-to-end voice flow.
  - Explicitly confirm the non-dependencies: no `SpeechRecognizer`, no Play Services, no
    SafetyNet/Play Integrity, no FCM in the path.
- Unit tests for `ToolRouter` dispatch, contact resolution, intent construction; instrumented
  tests for the audio pipeline where feasible.
- Build a signed release APK (plain `adb install` / Android Studio Run — no Play, no signing
  gymnastics, §2).
- Installation + setup docs for a new GrapheneOS device (F-Droid maps apps, assistant role,
  battery settings, s2s host config).

### Deliverables
- Green test matrix, signed APK, install guide.

### Exit criteria
- Every row of the test matrix passes on a real GrapheneOS Pixel.
- A second person can install and configure from the docs alone.

### Android Auto — feasibility finding (investigated; NOT in the Phase 8 matrix)

**Question:** can the wake/assist + realtime path run under Android Auto on a Google-free
GrapheneOS phone? **Finding: deep Android Auto integration is blocked, and what *is* possible
contradicts the project's Google-free constraint. Recommendation: do not target Android Auto;
support the car via plain Bluetooth/USB "car mode" instead.** Rationale:

1. **The Auto voice slot is reserved for Google Assistant.** Android Auto routes the
   steering-wheel/voice button and "Hey Google" to Assistant; there is **no public API to register
   a third-party voice assistant** as the Auto voice handler. The phone `RoleManager` ASSISTANT
   grant we use is honored on the phone UI, **not** in the projected Auto surface.
2. **No "assistant" app category exists for Auto.** Apps for Android Auto are limited to approved
   categories (media, messaging, navigation/POI, IoT) built on the **Car App Library**
   (`CarAppService` + templates). There is no template/category for a general voice assistant, and
   distribution requires Google review — sideloading an Auto app needs Android Auto **developer
   mode** (fine for testing, not for normal users).
3. **Android Auto itself needs Google.** The Android Auto app depends on Google Play Services.
   Running it on GrapheneOS means sandboxed Play Services + the Auto app — i.e. **reintroducing
   the exact Google dependency the project exists to avoid**, with mixed reliability (esp.
   wireless projection).
4. **Mic/audio-focus contention.** While projected, Auto contends for the mic and audio focus; an
   always-on wake FGS would fight Auto's own voice stack.

**The path that fits the project (no Android Auto):** the realtime path is just network + audio
and is independent of Auto. With the phone paired to the car over **Bluetooth (HFP/A2DP) or USB**,
the existing wake-word FGS can trigger a turn and route playback to the car speakers / mic to the
car mic — **bypassing Android Auto entirely**. This is a "car mode over Bluetooth" story, testable
on-device with the actual vehicle, and keeps the Google-free posture intact. If pursued, add as a
small follow-on: verify wake detection + turn audio routing while connected to car Bluetooth
(audio-focus behavior). Turn audio routing is **already dynamic** — `ConversationController.routeAudio`
picks the best connected communication device (BT/wired/USB headset → built-in speaker) at turn
start and re-routes on hot-plug, so a paired car's BT SCO is selected automatically.

*Decision pending user sign-off (investigate-first outcome): treat Android Auto as out of scope;
optionally schedule the Bluetooth car-mode verification as a follow-on item.*

---

## v0.9 additions

Delivered after v0.8.0, outside the original phases:

- **Media pause/resume:** transient audio focus pauses other media for the turn.
- **Thinking state + lock-screen indicator:** `TurnActivity` shows the turn card over the keyguard
  and lights the screen on a locked wake, where the plain overlay can't draw.
- **Location sharing (opt-in):** `DeviceLocation` adds the user's position to the session context
  using platform providers only, rounded to ~1 km unless precise is on. A last-known fix up to 4 h
  old is used (flagged as possibly outdated past 15 min), and a fresh fix that lands mid-turn is
  forwarded to the live session.
- **Contact resolution:** `place_call`/`send_sms` accept contact names, number-type labels, and
  possessives; `lookup_contact` falls back to fuzzy/phonetic matching (never used to auto-act).
- **Deterministic call/text intents:** `VoiceIntentParser` runs clear one-shot commands on-device
  when the name matches exactly one contact; a dedupe guard absorbs the agent's duplicate webhook.
- **Speaker-ID fix:** the client declares its 24 kHz input rate via `session.update`. Left unset, the
  server assumed 16 kHz and misread the audio, which collapsed speaker-ID scores.
- **Custom wake model details:** Settings shows the loaded model's name, size, and load date.

### After v0.9.0-rc1

- **Turn UI rebuilt around `TurnUi`:** one full view (`TurnActivity`) and one floating orb
  (`OrbOverlay`) replace the Phase 5/7 `TurnOverlay`, `WaveformView` and in-session card. The assist
  session now only starts the turn and closes, so a turn outlives it and can shrink over other apps.
- **Silence window:** 20 s while shrunk or while an app is waiting to open; the normal follow-up
  window otherwise.
- **`show_map` / `open_url`**, with `navigate` moved to the same announce, open and shrink flow.
- **Typing:** a user `conversation.item.create` plus `response.create`. Measured server behaviour: a
  `response.create` during a reply is refused (`conversation_already_has_active_response`), and one
  sent right after `response.cancel` completes empty. So the client cancels, waits for
  `response.done`, pauses 750 ms (500 ms was reliable), then sends.

### Device tools server (v0.10.0)

`DeviceChannel` keeps a WebSocket open to the separate Device-Tools-Server project, whose
`PROTOCOL.md` is the contract. `WebhookService` hosts either it or the webhook server. Pairing, the
yellow badge and voice requests (map, directions, text, call, website) work on a Pixel 8 Pro over Wi-Fi
and 5G without a VPN, across network changes and after a night asleep. Still to do: a certificate check on
the realtime connection, without which the badge can't turn green.

**Phone certificates (mTLS, v0.11.0):** `DeviceChannel` asks for one when the server says so, and `PhoneCertificate` holds
it. The P-256 key is in StrongBox if there is one, and needs `DIGEST_NONE` as well as SHA-256 because TLS hashes first and
signs after. It isn't tied to unlocking, since the connection must come back while locked. A new certificate waits for the
conversation to end before the channel reconnects. Checked on a Pixel 8 Pro against step-ca and nginx over TLS 1.2 and
1.3: about 0.2 s to make a key and 0.12 s more per connection. Settings shows its CN, serial number, issuer and expiry.

**Background launch refused:** on Android 17 one wake-word turn got `BAL_BLOCK` for `TurnActivity`
although "Display over other apps" was granted and an earlier launch had been allowed for that reason.
The cause is unknown. `startActivity` reports nothing, so `TurnUi` checks that the view appeared.

---

## Cross-cutting concerns (apply across all phases)

- **Wire-protocol tolerance:** you own both ends — keep the client tolerant and pin event names
  to what your server actually emits; log the first session whenever the protocol might have
  shifted (§ targeting note, §7.1).
- **Mic ownership:** a single arbiter mediates wake-word vs. realtime capture at all times (§6).
- **Privacy posture:** the green mic indicator is by design and can't be hidden — surface it in
  onboarding so it isn't alarming (§2).
- **Secrets / server config:** the s2s host/model/token are entered on-device and persisted in
  app preferences (`ServerConfig`) — the runtime source of truth. `BuildConfig.S2S_*` from
  `local.properties` is only a developer default that seeds the fields; nothing is committed and
  no server config is hard-baked into a shipping APK. (openWakeWord needs no key, so there is no
  wake-word secret to manage.)
- **Permission timing:** normal perms in the manifest; runtime perms at first use; roles and
  special access via Settings/`RoleManager`, never as runtime prompts (§9).

## Critical-path summary

Phase 0 → 1 → 2 → 3 → 4 → 5 gives a working, resilient assistant that is already network-free at
rest (openWakeWord runs offline from Phase 3). Phase 6 makes it usable by a non-developer;
Phase 7 tunes wake-word accuracy/latency; Phase 8 makes it shippable. Phases 2–4 carry the most
technical risk (wire-protocol alignment and mic ownership in 2–3; per-tool Android permission
behavior in 4) — budget accordingly.
