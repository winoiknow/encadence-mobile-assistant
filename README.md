<p align="center"><img src="docs/banner.png" alt="enCadence Voice assistant for Android" width="100%"></p>

# GrapheneOS Voice Assistant

A Google-free voice assistant for GrapheneOS. Say the wake word and talk: the phone streams your
speech to a self-hosted, OpenAI-Realtime-compatible speech-to-speech server
(`winoiknow/encadence-speech2speech`), plays back the spoken reply, and carries out phone actions such as
calls, texts, music, and navigation.

There are no Play Services, FCM, Google `SpeechRecognizer`, or SafetyNet/Play Integrity anywhere in
the path.

## What it does

### Start a conversation

- **Wake word:** say "Hey Jarvis", even with the screen off or the phone locked. Detection runs
  entirely on the phone (openWakeWord), so no audio leaves it until the wake word fires.
- **Custom wake word:** import your own openWakeWord `.onnx` model from a file or URL.
- **Assist gesture:** as the system's Digital assistant app, it also opens from the power-button
  long-press or whichever assist gesture the phone uses.

A chime tells you the mic is live. You can say the wake word and your request in one breath; speech
is buffered while the server connection opens.

### Talk naturally

- **Follow-ups:** after a reply it keeps listening for about 4 seconds, so you can continue without
  repeating the wake word. On-device voice detection (Silero VAD) keeps background noise from
  holding the conversation open.
- **Interruptions:** start talking and the assistant stops speaking. Echo cancellation keeps it from
  hearing itself.
- **Ending:** say "goodbye", tap **Stop**, or just stay quiet.
- **Full view:** shows a waveform that reacts to both voices, and the text of the conversation. Green
  means listening, purple thinking, and blue speaking. The text is hidden on the lock screen.
- **Typing:** tap the keyboard button to type a message instead. The mic pauses while you type, and
  the answer is still spoken.
- **Floating orb:** shrink the assistant and keep talking while you use another app. Tap the orb to
  expand it, hold it to end, or drag it aside. After 20 seconds of quiet it stops listening.
- **Audio routing:** it uses a connected Bluetooth, wired, or USB headset, otherwise the loudspeaker,
  and switches if you plug in or disconnect mid-conversation. Playing media pauses and then resumes.

### Control the phone

| Say something like | What happens |
|---|---|
| "Call Mom" / "Call Mom's mobile" | Finds the contact and places the call |
| "Text Alex saying I'm running late" | Sends an SMS (never RCS) |
| "What's Dr. Lee's number?" | Looks up the contact, tolerating misheard names |
| "Pause the music" / "Next track" | Controls whichever media app is active |
| "Navigate to 123 Main St" | Opens directions in your maps app |
| "Show me coffee shops nearby" | Shows a place or search in your maps app |
| "Open the GrapheneOS website" | Opens the page in your browser |

- **Cancel window:** calls, texts, and opening an app show a 3-second countdown with a **Cancel** button
  first.
- **How actions run:** the server's agent reaches the phone either through a **tools server** that the
  phone connects out to, which works anywhere without a VPN, or through a token-protected webhook on
  the phone, which needs the same LAN or a VPN. You choose in Settings. Clear
  "call…" and "text… saying…" requests that match exactly one contact are also handled directly on
  the phone, with duplicates suppressed.

The agent must be set up for the one you choose. For webhooks, see [DEVICE_TOOLS.md](DEVICE_TOOLS.md).
The tools server is a separate project.

### See how you're protected

A badge in the assistant view shows the weaker of the two connections, conversation and phone actions.
Tap it to see both.

| Badge | Meaning |
|---|---|
| Green, "Encrypted · Phone verified" | Encrypted, and both servers checked this phone's certificate. |
| Yellow, "Encrypted" | Encrypted; the phone signs in with a token |
| Red, "Not encrypted" | At least one connection isn't encrypted by the app, such as the webhook |
| Gray, "Tools offline" | The phone isn't connected to the tools server |

If the tools server uses phone certificates, the app gets and renews one by itself. The key is made in the
phone's secure hardware and can't be copied off it, so a stolen token is useless without the phone.
The conversation server can ask for the same certificate. For that, the phone needs its own key for that server, not one
it shares with other devices.
Under **Device tools**, the app shows the certificate's CN and serial number, so an admin can find it at the CA.

### Know your context

- **Standing instructions:** facts and preferences you write once (your name, home, how you like
  answers), sent at the start of every conversation.
- **Location (optional, off by default):** shares your position for "near me" and "where am I"
  requests, rounded to about 1 km unless you turn on precise location. Older positions are marked as
  possibly outdated, and a fresh one is sent mid-conversation if it arrives.

General knowledge, web lookups, home control, and the assistant's voice and personality all come from
your server and its agent, not this app.

### Keep running

- Wake-word listening and device tools restart after a reboot, once you unlock the phone.
- Dropped connections are retried automatically during a conversation.
- With a tools server, the phone keeps one connection open and reconnects when it changes networks.
- With webhooks, the phone tells the server its current address each time, so actions work on home
  Wi-Fi or over WireGuard. The app must be included in the tunnel's per-app list.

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

**What leaves the phone:** during a conversation, your server receives the audio, your standing
instructions, your location (if sharing is on), and what the agent needs to reach the phone: a code
that is new for each conversation with a tools server, or the webhook address and token. Contact
matches are returned when the agent looks someone up. Webhooks use plain HTTP, so keep them to a
trusted LAN or the WireGuard tunnel. The camera is used only while you scan a pairing code.

## Get started

You need a Pixel running GrapheneOS (Android 13 / API 33 or later; also tested on a Samsung with Android 14), a reachable speech2speech server,
and, for navigation, a maps app such as Organic Maps or OsmAnd.

Follow [INSTALL.md](INSTALL.md) to install the APK and set it up. A checklist in the app's settings
walks through each permission. Server details are entered on the phone, not built into the APK.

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
  MainActivity.kt    Settings screen and setup checklist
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
| [INSTALL.md](INSTALL.md) | Installation, setup, and tuning |
| [DEVICE_TOOLS.md](DEVICE_TOOLS.md) | Webhook contract for the server's agent |
| [CHANGELOG.md](CHANGELOG.md) | Release notes |
| [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md) | Development phases, status, and findings |
| [DECISIONS.md](DECISIONS.md) | Key design decisions |
| [TEST_MATRIX.md](TEST_MATRIX.md) | Acceptance tests |
| [graphene-assistant-plan.md](graphene-assistant-plan.md) | Original technical reference |
| [REVERSE_CHANNEL_SPEC.md](REVERSE_CHANNEL_SPEC.md) | Earlier design for a phone-initiated channel, replaced by the tools server |

## License

Apache 2.0, see [LICENSE](LICENSE). © 2026 winoiknow (Eric Alborn, Anteon Group). The included wake word models are for
non-commercial use only, see [THIRD_PARTY.md](THIRD_PARTY.md).
