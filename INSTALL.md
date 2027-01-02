# Install & Setup — GrapheneOS Voice Assistant

A from-scratch guide to install and configure the assistant on a **GrapheneOS Pixel**. No Google
services are used or required. Plan ~15 minutes for a first device.

> **Using enCadence?** The [README](README.md#get-started) and the
> [Family guide](https://github.com/winoiknow/enCadence-voice/wiki/Family-guide) are shorter. This guide is for setting up a phone by
> hand, without a console, and for tuning.

> The app is a thin on-device front end: wake word, mic capture, the realtime audio socket to your
> **speech2speech (s2s) server**, and device-action webhooks. The server (and any agent/skills) is
> separate — see your s2s deployment. Nothing here talks to Google.

---

## 1. Prerequisites

- A **GrapheneOS** Pixel (this build targets API 33–35, arm64). Other Android phones can work too: it was
  tested on a Samsung Galaxy Z Fold3 with Android 14. GrapheneOS-only steps, such as §3e, don't apply there.
- Your **s2s server** reachable from the phone — on the LAN, or over a **WireGuard** tunnel when
  away from home (cell / foreign Wi-Fi are NAT'd and not directly reachable; the VPN overlay is what
  makes both inbound webhooks and the audio socket work in the field).
- The s2s **host**, **model**, and **token** values.
- (For navigation actions) a maps app from **F-Droid**: **Organic Maps** or **OsmAnd**.
- On a workstation, for sideloading: `adb` (Android platform-tools).

---

## 2. Install the APK

**Option A — sideload over USB**
1. On the phone: Settings → System → Developer options → **USB debugging** on. (Enable Developer
   options by tapping Build number 7×.)
2. Connect USB, accept the debugging prompt, then:
   ```
   adb install -r app-release.apk
   ```

**Option B — copy & install on-device**
1. Transfer `app-release.apk` to the phone (USB, Nextcloud, etc.).
2. Open it in the file manager and confirm the install (allow "install unknown apps" for that app
   if prompted).

> **Release vs debug signature.** The published release APK is signed with the release key. It will
> **not** install over a debug build (different signature). If a debug build is present, uninstall
> it first — note that uninstalling **wipes the on-device config** (server host, token, wake/VAD
> settings), so you'll redo the setup below.

Launch the app once installed; it opens the start screen. Everything else is under **☰ Settings** at the bottom left.

---

## 3. First-run setup (in-app)

Each row under **Settings → Permissions** shows when it's done.

**With an enCadence console:** tap **Scan setup code** on the start screen and scan the code from the console's **Devices** page. That fills in
the server connection (3a) and pairs the phone for phone actions, so continue at 3b.

### 3a. Server connection

Under **Settings → Server configuration**:

- **Host / Model / Token** — enter your s2s values. (These live only on the device; nothing is
  baked into the APK.)
- **Instructions** *(optional)* — standing context for the assistant, injected at the start of
  every session (e.g. your name, preferences, "be concise").
- Tap **Save**. The start screen then shows **Connected** in green, or in red why it doesn't work.

### 3b. Digital assistant role  ⚠️ required for boot survival

This and 3c to 3d are under **Settings → Permissions**.

- Tap **Set**. Android's settings page for it opens: pick this app as the **Digital assistant app**.
- This sets both the assistant **role** *and* `voice_interaction_service`. The latter is what makes
  the always-listening wake service **auto-restart after a reboot** (after first unlock). Granting
  only the role (e.g. via `cmd role`) is **not enough** — the listener won't come back at boot.
- The row shows it as set only when `voice_interaction_service` is actually set.

### 3c. Permissions
- **Microphone** — required for wake + capture.
- **Notifications** — for the foreground-service notification (Android 13+).
- **Device-tools permissions** (Contacts / Phone / SMS) — only if you'll use the call/SMS/contact
  webhooks; granted up front because webhooks have no UI to prompt from.

### 3d. System grants
- **Display over other apps** (overlay) — needed for the centered "listening / Stop" turn overlay
  and the destructive-action cancel window.
- **Allow unrestricted battery use** — keeps the always-on listener from being Doze-killed.

### 3e. GrapheneOS per-app network  ⚠️ easy to miss
- Settings → Apps → **Voice Assistant** → **Mobile data & Wi-Fi** (or "Network") → ensure network
  access is **on**. With it off, the audio socket can't connect (the app fails the turn fast with a
  "no usable network" log).

---

## 4. Device tools (optional)

If your agent performs phone actions (call, SMS, music, navigate, contact lookup), choose one of these.

### 4a. Tools server (works anywhere, no VPN)

1. On the tools server, make a pairing code (`add-phone "My Pixel"`).
2. On the phone: Settings → **Device tools** on → **Tools server** → **Scan QR code**, or type the
   server address and code and tap **Pair**. The code works once and expires.
3. Check the server name in the prompt, then accept. The status should change to "Connected to …".

### 4b. Webhook (same LAN or VPN)

1. In Settings → **Device tools**, toggle it **on** and choose **Webhook on this phone**. Note the **base URL** (shown VPN-aware:
   `(via LAN)` on home Wi-Fi, `(via VPN)` on the tunnel) and **copy the token** (tap it).
2. Point your agent/skill at that base URL + token. The phone also **advertises its own current
   base URL + token in the session context each turn**, so a roaming device self-identifies.
3. **Over WireGuard:** the app must be a **member of the tunnel's per-app split tunnel** (routed
   apps) for inbound webhooks to reach it — a successful `ping` to the tunnel IP is *not* sufficient
   (ICMP is kernel-handled; the app's TCP socket only receives traffic if it's routed through the
   tunnel). Recommend `PersistentKeepalive = 25` on the tunnel to hold the NAT mapping open.
4. **Destructive actions** (call/SMS) show a brief on-screen **cancel window** before they run; the
   agent doesn't need a verbal "are you sure" round trip.
5. Verify: `GET http://<base>/health` → `{"ok":true,"tools":[…]}` (no auth required for health).

See [DEVICE_TOOLS.md](DEVICE_TOOLS.md) for the full webhook contract.

---

## 5. Wake word & turn-taking (optional tuning)

Defaults work well. To change them, use **Settings → Wake word** and **Settings → Tuning**. Changes apply at once.

- **Wake word** — built-in "Hey Jarvis", or import a custom openWakeWord `.onnx` (file or URL).
  Sliders: detection threshold, debounce (consecutive frames), post-turn settle.
- **Turn-taking**, under Tuning — on-device Silero VAD ends the turn on real silence and keeps
  follow-ups seamless. Sliders: VAD speech threshold, follow-up window, speech hangover. Turn VAD
  **off** to fall back to a fixed follow-up window.
- For navigation: install **Organic Maps** or **OsmAnd** from F-Droid (the `navigate` tool opens
  whichever handles the geo intent).

### Location sharing (optional, off by default)

Settings → Permissions → "Share my location with the assistant" lets the agent answer "near me",
nearby-place, and recommendation requests. When on (and the location permission is granted), the
app injects your current position into the session context **each turn**.

- **Privacy:** off by default; coordinates are sent to your s2s server only while the toggle is on.
  "Precise location" off (the default) rounds to **~1 km** before sending; on sends full precision.
  Coordinates are never written to disk or logs (logs show only precision/age/accuracy).
- **Google-free:** uses the platform location providers only (no Play Services). Indoors with GPS
  cold and network-location disabled, there may be no fix to share until you get one outdoors. Each
  turn starts with the last known position (up to 4 h old, flagged to the agent as possibly outdated
  past 15 min) and requests a fresh fix, which is sent mid-conversation if it arrives in time.
- Reverse-geocoding and place search happen **server-side** (on your agent), not on the phone.

---

## 6. Verify it works

1. Lock the screen (proves wake works screen-off), say **"Hey Jarvis"** — you should hear the
   acknowledge chime and see the listening overlay.
2. Ask a question; the reply plays on the speaker (or your connected Bluetooth/wired headset — audio
   follows the active device). Ask a follow-up without re-waking; say **"Goodbye"** to end at once.
3. Reboot, unlock once, and confirm "Hey Jarvis" works **without** opening the app (boot survival).

For a full acceptance pass, work through [TEST_MATRIX.md](TEST_MATRIX.md).

---

## 7. Troubleshooting

| Symptom | Likely cause / fix |
|---------|--------------------|
| After updating the app, the app says Android hasn't started the assistant | Restart the phone. Android 17 can fail to start it again during an update. Until then the wake word works once you've opened the app, but the assist gesture doesn't. |
| Wake doesn't survive reboot | `voice_interaction_service` not set — re-pick the app as **Digital assistant app** (§3b), not just the role. |
| "No usable network" / socket won't connect | GrapheneOS **per-app network** toggle is off (§3e), or airplane mode. |
| Webhooks unreachable over WireGuard (but ping works) | App isn't in the tunnel's **routed apps** (split tunnel). Add it (§4b). |
| Listener killed overnight / high battery after Doze | Grant **unrestricted battery use** (§3d). |
| No Stop button / can't cancel a turn | Grant **Display over other apps** (§3d). |
| `navigate` says no maps app | Install Organic Maps / OsmAnd from F-Droid. |
| Reply plays on earpiece, not speaker | Should auto-route to the loudspeaker; if a Bluetooth device is connected it follows that — disconnect it to use the phone speaker. |

---

## 8. Building from source (optional)

```
# JDK 17 (Android Studio's bundled JBR works), Android SDK installed.
./gradlew assembleDebug      # debug-signed APK
./gradlew assembleRelease    # release-signed APK (needs the keystore — see below)
```

Release signing reads from **git-ignored `local.properties`** (never commit it):
```properties
release.storeFile=/abs/path/to/your-release.jks
release.storePassword=********
release.keyAlias=your-alias
release.keyPassword=********
```
With no keystore configured, the release build is produced **unsigned** (so clones/CI still build).
Server defaults can likewise be supplied via `local.properties` (`s2s.host` / `s2s.model` /
`s2s.token`) or the matching env vars — but real values belong on-device, not in the APK.
