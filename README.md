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

## Status

**Phase 1 — Assistant role skeleton: complete.** The VoiceInteractionService trio
(`AssistantInteractionService` / `AssistantSessionService` + `AssistantSession` /
`AssistantRecognitionService`) is in place, so the app is selectable as the **Digital assistant
app**. Verified on a GrapheneOS Pixel 8 Pro: role set, `dumpsys voiceinteraction` sees the
service, and the assist trigger (`am start ASSIST`) lands in `AssistantSession.onShow`, shows a
"Listening…" overlay, and calls `ConversationController.startTurn(ASSIST_GESTURE)` (a stub until
Phase 2). No realtime socket / wake word / tools yet.

Phase 0 (foundations: build + secret wiring + package layout) is also complete. Next:
Phase 2 (realtime speech-to-speech socket).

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
