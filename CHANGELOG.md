# Changelog

All notable changes to the GrapheneOS voice assistant app are documented here.

---

## [Unreleased]

### Changed

- **A start screen and a settings menu** instead of one long page. The start screen shows the version, connects the phone with a code,
  and shows the server, the model and the phone's certificate. **☰ Settings** opens Permissions, Server configuration, Wake word, Tuning and
  Device tools.
- Wake word and tuning changes apply at once, without a Save button. Leaving the server page with changes asks whether to save them.

### Fixed

- Changing wake word settings before the microphone was allowed closed the app.

### Added

- The start screen shows whether the server, token, model and certificate work: green for connected, red with the reason if not. It connects for a
  moment to find out, and doesn't listen.
- Turning on Autopilot shows a warning first, and it stays off until you agree.
- New phone actions: open an app by name, set alarms and timers, change the volume, switch the flashlight, read the
  calendar and add events, read notifications, and answer messages from them. They need an updated tools server.
- Two optional permissions: **Calendar**, and **Read and answer notifications**. Both are off until you
  allow them.
- What notifications say is read only when you ask. Sign-in codes are left out, and while the phone is locked it follows
  Android's own setting for showing notifications on the lock screen.
- **Control apps (experimental, use at your own risk)**: the assistant can go back or home, scroll, tap and type in apps you choose, such as adding a contact. It is
  off until you allow it in Android's accessibility settings, and no app is chosen at first. It never works in Settings,
  while the phone is locked or outside a conversation. Apps that look like banking, payment, password or sign-in code apps
  can't be chosen. Before it taps anything that could buy or delete, it asks you on the screen. Before it sends a message
  it reads it aloud and waits for your spoken yes; say nothing for 3 seconds and it isn't sent: the text is taken out again and
  the conversation ends.
- **Autopilot (experimental, use at your own risk)**: say "on autopilot", and a small model on your own server does all the steps in an app you
  chose, so the assistant only passes on what you want and gets the result. Pictures of that app go to your server while it
  works, without notifications or other apps. Talk, or hold the orb, to stop it. Off by default; it needs a tools server with
  that model.
- "What does this say?" The assistant can read the text of the app you're looking at, once you turn on **Read the screen
  when asked** under Permissions. It shrinks to its orb and asks Android for the text once.
  It doesn't work while the phone is locked, and apps that forbid screenshots stay hidden from it. Many apps
  share little or nothing, so the phone then reads the text from a picture of the screen. That happens on the phone, and
  the picture never leaves it. For a page in Firefox the assistant can also open the address itself, if it's public.

---

## [0.12.2] — 2026-12-31

### Fixed

- On Android 13 and 14, the assistant view had no margins, and the bar at the bottom of the screen was white.

---

## [0.12.1] — 2026-12-31

### Added

- A banner at the top of the app's settings.

### Changed

- The setup checklist is easier to read: what's done is green, what's left is amber, and the first row says
  "Active ✓".

### Fixed

- The top of the settings is no longer hidden under the status bar.
- "Set" now opens Android's settings page for the digital assistant. Android doesn't let an app ask to become
  the assistant, so the button did nothing before.
- "Set" is off when the assistant is chosen but Android hasn't started it. It did nothing there; a restart of the
  phone helps.

---

## [0.12.0] — 2026-12-31

### Added

- **One setup code from the enCadence console.** "Scan setup code" gets the server address, a key and the
  models, and pairs the phone for phone actions. The code can be typed too. If the pairing part fails,
  talking still works, and pairing can be tried again without a new code.
- **The phone's certificate also protects conversations.** If the conversation server uses certificates, the
  app presents the one it already has, and the badge turns green when both servers checked it. If the server
  refuses the phone, the app says why.

### Changed

- New app icon, including a version for themed icons.

### Fixed

- The app now notices when the server ends a conversation.
- After an app update, the wake word and phone actions could stay off. Phone actions now start again by
  themselves, and opening the app starts the wake word. The checklist says so if Android hasn't started the
  assistant.

---

## [0.11.0] — 2026-12-29

### Added

- **Phone certificates (mTLS).** If the tools server uses them, the app gets its own certificate and renews it
  by itself. The key is made in the phone's secure hardware and can't be copied off, so a stolen token is
  useless without the phone. Nothing to install or set up on the phone.
- **Certificate details** in Settings, under Device tools: CN, serial number, issuer and expiry, so an admin
  can find it at the CA.
- If the server refuses the certificate, Settings says so. The phone keeps trying, and comes back by itself once an
  admin has reset it.
- The phone tells the tools server its model, such as "Google Pixel 8 Pro", so an admin can check that a
  name belongs to the right phone.

---

## [0.10.0] — 2026-12-28

### Added

- **Device tools through a tools server.** The phone connects out over an encrypted connection, so
  actions work away from home without a VPN. Pair by scanning a QR code or typing a code, in Settings
  under Device tools. The webhook stays the default.
- **Protection badge** in the assistant view, showing how the conversation and phone actions are
  protected. Tap it for details.
- **Texts must be yours.** If a text shares no words with what you said, the phone refuses it and has the
  agent ask you first. Once you've answered, it goes through.
- Unit tests for the tools server connection, pairing, the badge and the text check.

### Changed

- With a tools server, the agent gets a code that is new for each conversation instead of the phone's
  address and token.
- New camera permission, asked for only when scanning a pairing code.

### Fixed

- After a wake word, Android sometimes refused to open the assistant view, leaving a conversation with
  nothing on screen. The app now notices, shows the orb and tries again.
- Tapping Save in Settings could crash the app while the wake word was listening.
- A location fix that arrived during a conversation made the agent forget how to reach the phone, and
  your standing instructions, for the rest of it. The app now sends those again with the new location.

---

## [0.9.0] — 2026-12-26

Includes everything in 0.9.0-rc1 below.

### Added

- **Full-screen assistant view** with a live waveform, the conversation text, and Stop, used for both
  the wake word and the assist gesture. The text is hidden while the phone is locked.
- **Floating orb:** shrink the assistant and keep talking while using another app. Tap to expand, hold
  to end, drag to move. A bubble shows the reply, and a ring counts down 20 s of quiet before it ends.
- **Type instead of talking** from the full view. The mic pauses while you type, a message sent during
  a reply cuts it off, and the answer is spoken and shown.
- **`show_map` and `open_url` device tools.** These and `navigate` announce the app with a cancel
  countdown and then shrink the assistant to the orb. On a locked phone they wait for an unlock.

### Changed

- The waveform follows audible playback, and gets taller, tighter and faster with louder audio.
- "Speaking" now lasts until the reply finishes playing, not until the server finishes sending it.
- Thinking is purple instead of amber.
- A conversation ends if the server closes the connection, instead of appearing to keep listening.
- Rejected webhook requests are logged with the reason, never the token. The `Bearer` prefix is now
  accepted in any capitalization.

---

## [0.9.0-rc1] — 2026-12-26

### Added

- **Optional location sharing** for "near me" requests: off by default, rounded to ~1 km unless
  precise is on, platform location providers only.
- **On-device call/text commands:** clear "call NAME" and "text NAME saying …" requests run directly
  on the phone when the name matches exactly one contact; duplicates from the agent are suppressed.
- **Better contact matching:** calls and texts accept names with labels ("Mom's mobile"), texts accept
  a contact name, and `lookup_contact` tolerates misheard names.
- **Lock-screen turn card and Thinking state:** a locked or screen-off wake now lights the screen and
  shows the turn card.
- **Media pause/resume:** playing media pauses during a conversation and resumes afterwards.
- **Custom wake model details** (name, size, load date) in Settings.

### Fixed

- **Speaker-ID scores collapsing on-device (~0.10–0.28 vs ~0.5+ from the Linux agent).**
  The app streamed 24 kHz PCM to the s2s `/realtime` server but never advertised the rate, so the
  server fell back to its 16 kHz pipeline default and read our audio ~1.5× pitch/speed-shifted —
  wrecking the ECAPA voiceprint (and degrading STT/VAD). The client now sends a `session.update`
  declaring `audio/pcm @ 24000` on connect, before any audio
  (`RealtimeClient.sendSessionUpdate` → `ConversationController.onConnected`), mirroring the Linux
  agent's non-native path; the server deep-merges it and ACKs `session.updated`. Speaker-ID now
  scores ~0.5–0.6 on-device, matching the Linux agent. Removed the incorrect "server rejects a
  client session.update" assumption that had left the rate unadvertised.

### Changed

- **Location sharing no longer misses the first turn after idle.** A fresh fix that lands after the
  opening context is now sent to the live session (held until any streaming reply finishes), and a
  last-known fix up to 4 h old is sent flagged as possibly outdated; previously anything older than
  15 min was dropped and late fixes only helped the next turn.
- **Capture DSP is now configurable.** `AudioCapture` gained `enableNoiseSuppressor` /
  `enableAutomaticGainControl` flags (driven by `VOICE_EFFECTS_NS` / `VOICE_EFFECTS_AGC` in
  `ConversationController`) so the platform voice effects can be A/B'd against speaker-ID.
  `AcousticEchoCanceler` remains unconditional (the barge-in echo reference). With the rate fix in
  place, NoiseSuppressor + AGC do not measurably degrade the voiceprint (~0.56 / ~0.48 with them on),
  so both stay enabled. Capture now logs the active effect set each turn.

### Security

- Release builds no longer compile in the `s2s.*` values from the builder's `local.properties`.

### Internal

- Per-connection user-context injection is deduped (`contextSent`): `onSessionReady` now fires on
  both `session.created` and the new `session.updated` ACK, but context is sent once per connection
  and still re-injected on each reconnect (LAN ↔ VPN roam).
