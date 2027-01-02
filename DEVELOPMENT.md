# Development

How the app works inside, and how to build it. For using it, see the [README](README.md).

## How it works

```
 Phone                                               Your server
 wake word / assist gesture
   -> mic -> echo cancel -> 24 kHz audio -- WSS -->  speech2speech -> agent
 speaker  <----------- 24 kHz audio ------- WSS ---       |
 phone actions, one of:                                   |  calls, texts, music, ...
   connection out ------------------ WSS -->  tools server <- MCP -+
   webhook server :8767  <---------- HTTP + token --------+
```

There are no Play Services, FCM, Google `SpeechRecognizer` or Play Integrity anywhere in the path. The wake word is found by
openWakeWord and the end of speech by Silero VAD, both on the phone.

- **How actions run:** the server's agent reaches the phone either through a **tools server** that the
  phone connects out to, which works anywhere without a VPN, or through a token-protected webhook on
  the phone, which needs the same LAN or a VPN. You choose in Settings. Clear
  "call…" and "text… saying…" requests that match exactly one contact are also handled directly on
  the phone, with duplicates suppressed.

The agent must be set up for the one you choose. For the tools server, see
[Connect Hermes](https://github.com/winoiknow/enCadence-voice/wiki/Connect-Hermes) in the wiki. For webhooks, see [DEVICE_TOOLS.md](DEVICE_TOOLS.md).

**What leaves the phone:** during a conversation, your server receives the audio, your standing
instructions, your location (if sharing is on), and what the agent needs to reach the phone: a code
that is new for each conversation with a tools server, or the webhook address and token. Contact
matches are returned when the agent looks someone up. Webhooks use plain HTTP, so keep them to a
trusted LAN or the WireGuard tunnel. The camera is used only while you scan a pairing code.

## Keep running

- Wake-word listening and device tools restart after a reboot, once you unlock the phone.
- Dropped connections are retried automatically during a conversation.
- With a tools server, the phone keeps one connection open and reconnects when it changes networks.
- With webhooks, the phone tells the server its current address each time, so actions work on home
  Wi-Fi or over WireGuard. The app must be included in the tunnel's per-app list.

## Certificates

If the tools server uses phone certificates, the app gets and renews one by itself. The key is made in the
phone's secure hardware and can't be copied off it, so a stolen token is useless without the phone.
The conversation server can ask for the same certificate. For that, the phone needs its own key for that server, not one
it shares with other devices.
On its start screen, the app shows the certificate's CN and serial number, so an admin can find it at the CA.

## Build from source

1. Open the project in Android Studio, which supplies the JDK and SDK and writes the SDK path to
   `local.properties`.
2. Optionally, add `s2s.host`, `s2s.model`, and `s2s.token` to `local.properties` to pre-fill the
   server settings in debug builds. See `local.properties.example`. The file is git-ignored, but the
   values are compiled into debug APKs, so don't share those. Release builds leave them blank.
3. Run the `app` configuration on a connected phone, or use the command line (needs JDK 17):

   ```
   ./gradlew :app:installDebug
   ```

## Project layout

```
app/src/main/java/com/homelab/voiceassistant/
  MainActivity.kt    Start screen: connecting, connection status, settings menu
  settings/          The settings pages
  BootReceiver.kt    Restarts device tools after a reboot
  audio/             Capture, resampling, playback, chime, voice detection
  config/            On-device settings
  location/          Optional location sharing
  realtime/          Server connection, conversation control, on-device call/text commands
  tools/             Phone actions, tools server connection, pairing, webhook server
  ui/                Full view, floating orb, cancel window
  voice/             Digital assistant integration
  wake/              Wake-word detection and microphone hand-off
  media/             Placeholder for richer media control (not implemented)
```

## Documents

| File | What it is |
|---|---|
| [INSTALL.md](INSTALL.md) | Setting up a phone by hand, and tuning |
| [DEVICE_TOOLS.md](DEVICE_TOOLS.md) | Webhook contract for the server's agent |
| [CHANGELOG.md](CHANGELOG.md) | Release notes |
| [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md) | Development phases, status, and findings |
| [DECISIONS.md](DECISIONS.md) | Key design decisions |
| [TEST_MATRIX.md](TEST_MATRIX.md) | Acceptance tests |
| [graphene-assistant-plan.md](graphene-assistant-plan.md) | Original technical reference |
| [REVERSE_CHANNEL_SPEC.md](REVERSE_CHANNEL_SPEC.md) | Earlier design for a phone-initiated channel, replaced by the tools server |
