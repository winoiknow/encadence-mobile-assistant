# Locked Decisions

Decisions resolved in **Phase 0** (see [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md)). These are
the "decide early" items from the source [graphene-assistant-plan.md](graphene-assistant-plan.md)
plus the project identity choices made while scaffolding. Anything here is settled unless
explicitly revisited.

## 1. Wake-word engine — openWakeWord (ONNX path)

**Decision:** Use **openWakeWord**, running its models through `onnxruntime-android`. Porcupine
is dropped entirely.

**Why:** Fully FOSS, no AccessKey, no periodic online license check, no network at rest —
consistent with the self-hosted / Google-free posture of the whole device. We accept the extra
ML legwork (melspectrogram preprocessing + bundled model files).

**How to apply:** Keyword models ship in `app/src/main/assets` as **`.onnx`** only — a `.tflite`
model will not load on the ONNX runtime path and must trigger an explicit error. The detector
sits behind a `WakeWordDetector` interface so the model and thresholds can change without
touching the mic arbiter. (Built in Phase 3, tuned in Phase 7.)

## 2. Audio sample rate — capture 48 kHz, resample 48→24 kHz on send

**Decision:** Capture at **48 kHz** PCM16 mono (the Android/Pixel default). **Downsample 48→24
kHz** on the send path before `input_audio_buffer.append`. Play the server's **24 kHz** output
directly (no playback-path resample). The wake detector consumes a separate **48→16 kHz**
downsample of the same capture stream (openWakeWord operates on 16 kHz).

**Why:** speech2speech expects **24 kHz PCM16** as the OpenAI Realtime standard; the Pixel mic
captures at 48 kHz. Both targets are exact integer ratios off one 48 kHz source — 2:1 for 24 kHz,
3:1 for 16 kHz — so a simple decimator with an anti-alias low-pass suffices; no fractional
resampler, and one `AudioRecord` feeds both consumers.

**How to apply:** Build the resampler as a small, testable DSP component in the `audio` package.
Sample rates are fixed — **not** user-configurable in Settings. (Used in Phases 2 and 3.)

## 3. Call/SMS depth — intents now, default-role escalation deferred

**Decision:** Ship with **intents** (`ACTION_CALL`, `SmsManager`) for "call/text X". Taking the
default **dialer** (`android.app.role.DIALER`) or **SMS** (`android.app.role.SMS`) roles is a
**deferred Phase 4 stretch item**.

**Why:** Intents cover the core use cases without the weight of owning the dialer/messenger.
Roles are only needed for call screening, in-call UI, or MMS — escalate only if a concrete need
surfaces.

**How to apply:** Phases 0–3 assume the intent path. Roles, if ever taken, are granted via
Settings / `RoleManager`, never as runtime permission prompts.

## 4. Project identity & toolchain (set while scaffolding)

- **applicationId / namespace:** `com.homelab.voiceassistant` — neutral placeholder, decoupled
  from the separate AVA project. Rename before any public release if desired (touches the
  manifest, `app/build.gradle.kts`, and the package directory).
- **SDK levels:** `compileSdk = 35`, `minSdk = 33`, `targetSdk = 35` (per the source §3).
- **Toolchain:** AGP **8.7.2**, Kotlin **2.0.21**, Gradle **8.9**, JDK **17**. Versions are
  centralized in `gradle/libs.versions.toml`.
- **Server config — entered on-device, not baked into the APK.** The s2s host/model/token are
  per-user runtime data: a Settings UI writes them to app preferences (`ServerConfig`), which is
  the runtime source of truth read at turn start. `local.properties` → `BuildConfig.S2S_*` is a
  **developer-only default** that seeds the fields on first run (git-ignored, env-var fallback for
  CI); a shipping APK hard-codes no server config. No wake-word secret exists (openWakeWord needs
  no key). Template: `local.properties.example`. (Token-at-rest encryption is a Phase 5 hardening
  item.)
