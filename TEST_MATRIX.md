# Test Matrix — GrapheneOS Voice Assistant (Phase 8)

A repeatable acceptance pass for the app on a real GrapheneOS Pixel. Run top to bottom on a clean
install; every row should pass before cutting a release. Fill the **Result** column (✅/❌ + notes).

**Conventions**
- `PKG=com.homelab.voiceassistant`
- `ADB` = your platform-tools `adb` (here: `/c/Users/ealbo/AppData/Local/Android/Sdk/platform-tools/adb.exe`).
- Filtered logcat used throughout:
  `adb logcat -v time SileroVad:* ConversationController:* AudioCapture:* OpenWakeWord:* WakeWordService:* RealtimeClient:* WebhookServer:* "*:S"`
- Device under test: ___________  GrapheneOS build: ___________  App versionName: ___________  Date: ___________

---

## A. Install & setup (onboarding)

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| A1 | Clean install | `adb install -r app-release.apk` (or debug) | `Success`; launcher icon present (adaptive icon renders) | |
| A2 | Server config on-device | Open app → Settings → Server configuration → enter s2s host/model/token | Saved; **not** baked into APK (BuildConfig is only a dev default) | |
| A3 | Standing instructions | Settings → enter context instructions | Persisted; injected at session start (see C-block) | |
| A4 | Assistant role + VIS | Settings → Permissions → Digital assistant app → select this app | Its row shows assistant **bound**; `settings get secure voice_interaction_service` returns this app's component (not empty) | |
| A5 | Mic/contacts/phone/SMS permissions | Grant via in-app flow | All required runtime permissions granted; no adb grants needed | |
| A6 | Battery unrestricted | Settings → "Allow unrestricted battery use" | `dumpsys deviceidle whitelist \| grep $PKG` present / `isIgnoringBatteryOptimizations` true | |
| A7 | Overlay permission | Grant "Display over other apps" | `Settings.canDrawOverlays` true (needed for the full view, orb + cancel window) | |

---

## B. Wake word & mic arbiter

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| B1 | Wake detects (screen on) | Say "Hey Jarvis" | Log: `WAKE (score=… >= 0.70, 2/2 frames)` → `startTurn(reason=WAKE_WORD)` | |
| B2 | Wake detects (screen off) | Lock screen, say "Hey Jarvis" | Same as B1; turn starts with screen off | |
| B3 | Debounce rejects transients | Play a TV/clatter burst | No wake (single-frame spikes rejected by `triggerFrames=2`) | |
| B4 | Acknowledge cue | On wake | Earcon chime + "listening" UI at turn start | |
| B5 | Mic FGS foreground | During wake idle | `dumpsys media_session`/notification shows mic FGS; `WakeWordService: wake mic listening (48000Hz -> 16kHz)` | |
| B6 | Idle CPU sane | Leave idle several minutes | No CPU pegging (ONNX single-thread, `allow_spinning=0`) | |
| B7 | Detection toggle | Settings → turn wake detection off | Service stops; no mic FGS; toggling on restarts listener | |

---

## C. Realtime socket & session

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| C1 | Socket opens on wake | Wake → speak | `RealtimeClient` connects; `session.created` received | |
| C2 | Context injected | After `session.created` | `sendUserContext` posts standing instructions + device webhook base/token (if device tools enabled) | |
| C3 | Pre-roll not clipped | "Hey Jarvis, what's the weather" in one breath | Log: `going live — flushed N bytes of pre-roll`; opening words present in transcript | |
| C4 | Reconnect/backoff | Briefly drop network mid-turn | Bounded retry (500ms→8s, 5x); resumes on `session.created`; only failures retry | |
| C5 | No-network fast-fail | Airplane mode / per-app Network off, then wake | `no usable network — not starting turn`; no churn | |

---

## D. Audio I/O & routing

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| D1 | Playback audible (hands-free) | Ask a question | Reply plays on **built-in speaker** (not earpiece); `route audio -> built-in speaker (ok=true)` | |
| D2 | AEC engaged | During reply | `AcousticEchoCanceler enabled`; assistant's own voice doesn't self-trigger the VAD | |
| D3 | Follows BT headset | Pair a BT headset, then wake | `route audio -> Bluetooth…`; mic+output on the headset | |
| D4 | Re-route on hot-plug | Connect/disconnect headset mid-turn | Route follows the device without dropping the turn | |
| D5 | Route restored on end | After `endTurn` | `clearCommunicationDevice()`; mode back to NORMAL | |

---

## E. Turn-taking (Silero VAD)

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| E1 | VAD loads | First wake turn | `Silero VAD loaded`; no `failed to load` | |
| E2 | VAD detects speech | Speak during a turn | `speech START p=0.NN` (p climbs ~1.0 on clear speech) | |
| E3 | Seamless follow-up | Ask → hear reply → ask again **without re-waking** within ~4s | Turn stays open; follow-up transcribed and answered | |
| E4 | Silent close ~4s after playout | Ask → hear reply → stay quiet | `…ms local silence after playout — closing` ~4s after the **voice stops** (not after `response.done`) | |
| E5 | Noise doesn't keep alive | After reply, make non-speech noise (fan, clatter) | Turn still closes ~4s; noise gated off the wire (no spurious server response) | |
| E6 | "Goodbye" closes immediately | Say "goodbye" | `closer phrase detected — ending turn now` → immediate `endTurn` | |
| E7 | Barge-in | Talk over the assistant mid-reply | Playback flushes (`playback flushed (barge-in)`); your speech taken | |
| E8 | Mic handed back | After any close | `post-turn settle — wake suppressed` → `wake re-armed (~1.5s)`; next "Hey Jarvis" works | |

---

## F. Device tools (webhooks)

Setup: device tools enabled; note base URL + token from Settings. For LAN test use the phone's IP;
for off-LAN use the WireGuard overlay IP. USB shortcut: `adb forward tcp:18767 tcp:8767` then hit `http://127.0.0.1:18767`.

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| F1 | Health (no auth) | `GET /health` | `200 {"ok":true,"tools":[…5 tools…]}` | |
| F2 | Auth enforced | `POST /tool/place_call` with no/bad token | `401` | |
| F3 | lookup_contact | `POST /tool/lookup_contact {"query":"mom"}` | `{"ok":true,"matches":[…]}` | |
| F4 | place_call (by name) | `POST /tool/place_call {"name":"Mom"}` | Cancel window appears; proceed → dials; `{"ok":true,"dialed":…}` | |
| F5 | place_call cancel | F4 but tap ✕ Cancel | `{"ok":false,"error":"cancelled by user"}`; **no** call placed | |
| F6 | send_sms | `POST /tool/send_sms {"to":"+1…","body":"test"}` | Cancel window → proceed → sent; `{"ok":true}` | |
| F7 | music_control | `POST /tool/music_control {"action":"pause"}` | Media key dispatched; `{"ok":true}` | |
| F8 | navigate | `POST /tool/navigate {"destination":"…"}` | Maps app (Organic Maps/OsmAnd) opens to route; `{"ok":true}` | |
| F9 | Bad tool / JSON | unknown tool / malformed body | `404` / `400` | |
| F10 | Dynamic endpoint | Roam LAN↔VPN, start a turn | Injected base URL reflects the reachable IP (`(via LAN)`/`(via VPN)`) | |
| F11 | Open map / web page | `show_map` / `open_url` during a conversation | Card counts down 3 s; app opens; assistant shrinks to the orb and the conversation continues | |
| F12 | Orb gestures | Tap, hold, drag the orb | Expands; ends the turn; moves. The app beneath stays usable | |
| F13 | Orb quiet limit | Shrink, then stay silent after a reply | White ring empties and the turn ends after 20 s | |
| F14 | Open while locked | `show_map` / `open_url` on a locked phone | Returns `waiting_for_unlock`; card opens the app after unlocking; conversation text stays hidden | |
| F15 | Unsafe link | `open_url` with `intent://x` or `https://user@host` | `ok:false`, nothing opens | |

---

## G. Resilience & lifecycle

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| G1 | Boot restart (mic) | Reboot, unlock once | Assistant role re-binds → `WakeWordService` starts; "Hey Jarvis" works without opening the app | |
| G2 | Boot restart (webhook) | Reboot | `BootReceiver` restarts the webhook server; `/health` reachable | |
| G3 | Turn teardown safety | Force an error mid-setup (e.g. kill network at wake) | `endTurn` runs; `MicArbiter.endExclusive` always called; wake loop recovers | |
| G4 | Watchdog (idle) | Start a turn, abandon it silent | Closes on idle backstop; never cut mid-response | |
| G5 | Long tool reply not cut | Trigger a slow tool-driven reply | Turn stays open while `responseInFlight`; not truncated | |

---

## H. Non-dependencies (Google-free invariant)

The defining constraint: **no Google services anywhere in the path.** Verify by build inspection and runtime.

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| H1 | No GMS/Firebase deps | `./gradlew :app:dependencies --configuration releaseRuntimeClasspath \| grep -iE "play-services\|firebase\|gms\|safetynet\|integrity"` | **no matches** (deps are okhttp, kotlinx, onnxruntime, nanohttpd, androidx only) | |
| H2 | No Google `SpeechRecognizer` in path | Code review: STT happens server-side over the realtime socket; the app does not call `android.speech.SpeechRecognizer` | confirmed; realtime path bypasses on-device Google STT | |
| H3 | No FCM | grep deps + manifest for `firebase`/`FCM`/`messaging` | none | |
| H4 | No SafetyNet/Play Integrity | grep deps for `safetynet`/`play-integrity` | none | |
| H5 | Runs without Play Services | Device has **no** sandboxed Play Services installed | App fully functional (wake, socket, tools) | |
| H6 | No idle outbound traffic | Idle the app; watch connections (e.g. per-app network stats / `dumpsys`) | No outbound at idle (confirmed Phase 3) | |
| H7 | APK manifest sanity | `aapt dump badging app-release.apk` / manifest review | Only declared perms: INTERNET, ACCESS_NETWORK_STATE, RECORD_AUDIO, MODIFY_AUDIO_SETTINGS, FOREGROUND_SERVICE(+MICROPHONE/+SPECIAL_USE), POST_NOTIFICATIONS, RECEIVE_BOOT_COMPLETED, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, CALL_PHONE, SEND_SMS, READ_CONTACTS, SYSTEM_ALERT_WINDOW; no GMS components | |

---

## I. Packaging

| # | Test | How | Expected | Result |
|---|------|-----|----------|--------|
| I1 | Release build | `./gradlew assembleRelease` | `BUILD SUCCESSFUL`; signed release APK produced | |
| I2 | Release signature | `apksigner verify --print-certs app-release.apk` | Signed by the release key (not debug) | |
| I3 | ABI | `aapt dump badging` / unzip `lib/` | arm64-v8a only (intended slimming) | |
| I4 | Install over debug | Uninstall debug, install release | Clean install + first-run setup works | |
| I5 | Fresh-device doc walk | Follow `INSTALL.md` on a second device/person | Installs & configures from docs alone | |

---

## Sign-off

- All rows pass on a real GrapheneOS Pixel: ☐
- Release APK signed & archived (keystore backed up off-device): ☐
- `INSTALL.md` validated by a second person: ☐

Tester: ___________  Build: ___________  Date: ___________
