# GrapheneOS Voice Assistant Implementation Plan

A Google-free, on-device-triggered voice assistant that streams speech-to-speech to your
OpenAI-Realtime-compliant server (`winoiknow/encadence-speech2speech`) and executes phone actions via
the model's function-calling.

> **Targeting note:** Your server emulates the **GA** Realtime interface. Everywhere below that
> references `api.openai.com` / `gpt-realtime`, substitute your host + model string. The wire
> protocol (events, audio framing) is what matters — keep the client tolerant and align event
> names to whatever your server actually emits, since you own both ends.

---

## 1. Architecture (no Google services anywhere in the path)

```
┌─────────────────────────────────────────────────────────────────────┐
│  GrapheneOS (Pixel, no Play Services, no sandboxed Play required)     │
│                                                                       │
│  Assist gesture / wake word  ─┐                                       │
│   (long-press power, nav      │                                       │
│    gesture, KEYCODE_ASSIST)   ▼                                       │
│                       VoiceInteractionService  ◄── default "Digital   │
│                              │                      assistant app"    │
│                              ▼                                         │
│   WakeWordService (FGS:mic) ─► AudioRecord (PCM16 mono)               │
│        Porcupine / openWakeWord       │                               │
│                                       ▼                               │
│                          RealtimeClient (OkHttp WebSocket)            │
│                          ├─ input_audio_buffer.append (base64)        │
│                          ├─ response.output_audio.delta ─► AudioTrack │
│                          └─ response.function_call_arguments.done     │
│                                       │                               │
│                                       ▼                               │
│                          ToolRouter ─► Telephony / SMS / Contacts /   │
│                                        geo: intents / MediaController │
└──────────────────────────────────────┼──────────────────────────────┘
                                        ▼
                            wss://YOUR-HOST/v1/realtime   (your s2s server)
```

Two independent triggers, both Google-free:
1. **Assist invocation** — registering as the system *digital assistant* so the OS gesture/power
   long-press/`KEYCODE_ASSIST` launches you (same mechanism Google Assistant uses; the slot is
   empty on GrapheneOS).
2. **Wake word** — your own always-listening keyword spotter in a foreground service, fully
   on-device.

---

## 2. GrapheneOS-specific realities

- **The assistant role is unclaimed.** GrapheneOS ships no Google Assistant, so
  `android.app.role.ASSISTANT` is free. Settings path: **Settings → Apps → Default apps →
  Digital assistant app**.
- **No `SpeechRecognizer` from Google.** GrapheneOS has no Google on-device recognizer. You don't
  need it — STT happens server-side in your s2s pipeline. Don't depend on `SpeechRecognizer`.
- **Per-app Network & Sensors toggles.** GrapheneOS adds a per-app **Network** permission
  (granted by default) and a **Sensors** permission. Confirm Network is on for the app; mic is the
  standard `RECORD_AUDIO`.
- **Always-on mic is the genuinely hard part.** GrapheneOS follows AOSP's Android 14+ rule: you
  can't freely start a microphone foreground service from the background. Realistic paths:
  - Start the mic FGS from the **VoiceInteractionService** context (a permitted starter), or from
    an Activity the user opened, then keep it alive with a persistent notification.
  - Ask the user for **battery: Unrestricted** and (optionally)
    `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` so the OS doesn't kill the listener.
  - Expect the persistent privacy indicator (green mic dot) while listening — that's by design and
    can't be hidden.
- **Installation:** plain `adb install` / Android Studio Run. No Play, no signing gymnastics.
- **Maps:** install **Organic Maps** or **OsmAnd** from F-Droid to handle `geo:` /
  `google.navigation:` intents (details in §9).

---

## 3. Project setup & dependencies

`build.gradle.kts` (module):

```kotlin
android {
    compileSdk = 35
    defaultConfig {
        minSdk = 33            // Pixels on current GrapheneOS are 33+; 34/35 fine
        targetSdk = 35
    }
}

dependencies {
    // WebSocket + HTTP (there is NO official OpenAI Realtime SDK for Android/Kotlin —
    // you implement the GA event protocol over a raw socket)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // JSON for the event protocol
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Wake word — pick ONE:
    // (A) Porcupine: easiest, custom .ppn in seconds, needs a free AccessKey (periodic
    //     online license check). Official Android SDK.
    implementation("ai.picovoice:porcupine-android:3.0.2")
    // (B) openWakeWord: fully FOSS, no key, no network — but you ship ONNX/TFLite models
    //     and run them via onnxruntime-android. More ML legwork.
    // implementation("com.microsoft.onnxruntime:onnxruntime-android:1.19.0")
}
```

> **Wake-word choice for a Google-free *and* cloud-free device:** Porcupine is fastest to ship but
> phones home for license validation. If you want zero external dependencies (consistent with the
> homelab/self-hosted posture), go **openWakeWord** with onnxruntime — train the keyword once,
> run inference fully offline. I'd prototype with Porcupine, then swap to openWakeWord if the
> license callout bothers you.

There is **no first-party OpenAI Realtime client library for Kotlin/Android.** The official SDKs
(JS/Python) don't cover Android. You implement the socket directly — which is what you want anyway,
since you're talking to your own server.

---

## 4. AndroidManifest.xml — exact pieces

### 4.1 Permissions

```xml
<!-- Mic + foreground service -->
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" /> <!-- API 34+ -->
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />        <!-- restart listener -->
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />

<!-- Network -->
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />

<!-- Notifications (Android 13+) for the FGS + assistant UI -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<!-- Telephony -->
<uses-permission android:name="android.permission.CALL_PHONE" />
<uses-permission android:name="android.permission.READ_PHONE_STATE" />
<uses-permission android:name="android.permission.READ_PHONE_NUMBERS" />
<uses-permission android:name="android.permission.ANSWER_PHONE_CALLS" />     <!-- answer/reject -->
<!-- <uses-permission android:name="android.permission.MANAGE_OWN_CALLS" />   only if self-managed ConnectionService -->

<!-- SMS -->
<uses-permission android:name="android.permission.SEND_SMS" />
<uses-permission android:name="android.permission.READ_SMS" />
<uses-permission android:name="android.permission.RECEIVE_SMS" />

<!-- Contacts -->
<uses-permission android:name="android.permission.READ_CONTACTS" />
<uses-permission android:name="android.permission.WRITE_CONTACTS" />

<!-- Location (for "navigate from here" / "where am I") -->
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />

<!-- Launch other apps via intents (Android 11+ package visibility) -->
<queries>
    <intent><action android:name="android.intent.action.VIEW"/><data android:scheme="geo"/></intent>
    <intent><action android:name="android.intent.action.DIAL"/></intent>
    <intent><action android:name="android.intent.action.SENDTO"/><data android:scheme="smsto"/></intent>
</queries>
```

Notes:
- `SEND_SMS`, `CALL_PHONE`, `READ_SMS`, etc. are **runtime** permissions — request at first use.
- `BIND_VOICE_INTERACTION`, `BIND_NOTIFICATION_LISTENER_SERVICE`, `BIND_RECOGNITION_SERVICE` are
  **not** requested as `uses-permission`; they guard *your* services so only the system can bind
  them (see below).

### 4.2 The VoiceInteractionService (makes you the selectable assistant)

```xml
<!-- Bound by the system; guarded so only the system can bind it -->
<service
    android:name=".voice.AvaInteractionService"
    android:permission="android.permission.BIND_VOICE_INTERACTION"
    android:exported="true">
    <meta-data
        android:name="android.voice_interaction"
        android:resource="@xml/interaction_service" />
    <intent-filter>
        <action android:name="android.service.voice.VoiceInteractionService" />
    </intent-filter>
</service>

<service
    android:name=".voice.AvaSessionService"
    android:permission="android.permission.BIND_VOICE_INTERACTION"
    android:exported="true" />

<!-- Minimal recognition service is required for the assistant to be selectable -->
<service
    android:name=".voice.AvaRecognitionService"
    android:permission="android.permission.BIND_RECOGNITION_SERVICE"
    android:exported="true">
    <intent-filter>
        <action android:name="android.speech.RecognitionService" />
    </intent-filter>
    <meta-data
        android:name="android.speech"
        android:resource="@xml/recognition_service" />
</service>
```

`res/xml/interaction_service.xml`:

```xml
<voice-interaction-service
    xmlns:android="http://schemas.android.com/apk/res/android"
    android:sessionService=".voice.AvaSessionService"
    android:recognitionService=".voice.AvaRecognitionService"
    android:settingsActivity="com.you.ava.SettingsActivity"
    android:supportsAssist="true"
    android:supportsLaunchVoiceAssistFromKeyguard="true" />
```

`res/xml/recognition_service.xml`:

```xml
<recognition-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:settingsActivity="com.you.ava.SettingsActivity" />
```

### 4.3 Wake-word foreground service

```xml
<service
    android:name=".wake.WakeWordService"
    android:foregroundServiceType="microphone"
    android:exported="false" />

<receiver
    android:name=".wake.BootReceiver"
    android:exported="true">
    <intent-filter>
        <action android:name="android.intent.action.BOOT_COMPLETED" />
    </intent-filter>
</receiver>
```

### 4.4 (Optional) Notification listener for rich music control

```xml
<service
    android:name=".media.AvaNotificationListener"
    android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
    android:exported="false">
    <intent-filter>
        <action android:name="android.service.notification.NotificationListenerService" />
    </intent-filter>
</service>
```

### 4.5 (Optional, lightweight fallback) ACTION_ASSIST activity

If you don't want the full VoiceInteractionService at first, an Activity that handles
`ACTION_ASSIST` will still launch on the assist gesture once selected, but you lose lockscreen
launch and proper "default assistant" status. Prefer the VoiceInteractionService route.

```xml
<activity android:name=".AssistActivity" android:exported="true">
    <intent-filter>
        <action android:name="android.intent.action.ASSIST" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>
```

---

## 5. Assistant invocation flow

`AvaInteractionService extends VoiceInteractionService` — entry point the system binds when you're
the default assistant. On the assist trigger, the system calls into your
`VoiceInteractionSessionService`, which returns a `VoiceInteractionSession`:

```kotlin
class AvaSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?) = AvaSession(this)
}

class AvaSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Show a thin overlay UI, then start a realtime turn immediately:
        ConversationController.startTurn(reason = Reason.ASSIST_GESTURE)
    }
}
```

`VoiceInteractionService.onReady()` is also where you can kick off the persistent wake-word
service — it's a permitted starter context for a mic FGS.

Triggers that reach this on GrapheneOS, all Google-free:
- Long-press power (if mapped to assist), nav-bar/gesture assist, and `KEYCODE_ASSIST` (219).
- `supportsLaunchVoiceAssistFromKeyguard` lets it come up over the lockscreen.

---

## 6. Wake word service

```kotlin
class WakeWordService : Service() {
    private lateinit var porcupine: PorcupineManager

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        startForeground(NOTIF_ID, buildMicNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        porcupine = PorcupineManager.Builder()
            .setAccessKey(BuildConfig.PV_KEY)
            .setKeywordPath("ava.ppn")          // custom keyword in src/main/assets
            .setSensitivity(0.6f)
            .build(applicationContext) { _ ->   // keyword index callback
                ConversationController.startTurn(reason = Reason.WAKE_WORD)
            }
        porcupine.start()
        return START_STICKY
    }
}
```

**openWakeWord variant:** run your own `AudioRecord` loop, feed 16 kHz frames through the ONNX
model with onnxruntime-android, threshold the score, and call `startTurn()` on detection. No key,
no network, but you own the melspectrogram preprocessing + model files in `assets/`.

> Don't run wake-word capture and the realtime mic capture simultaneously on the same
> `AudioRecord`. Pause Porcupine (`porcupine.stop()`) the moment a turn starts, hand the mic to the
> RealtimeClient, and resume after the turn ends.

---

## 7. Realtime client (OkHttp WebSocket → your s2s server)

No SDK — a `WebSocketListener` plus the GA event protocol.

```kotlin
class RealtimeClient(
    private val host: String,         // wss://YOUR-HOST/v1/realtime
    private val model: String,        // your server's model id
    private val token: String,
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)   // keep the socket warm
        .build()
    private var ws: WebSocket? = null

    fun connect() {
        val req = Request.Builder()
            .url("$host?model=$model")
            .addHeader("Authorization", "Bearer $token")  // match your server's auth
            .build()
        ws = client.newWebSocket(req, listener)
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(ws: WebSocket, r: Response) = configureSession()
        override fun onMessage(ws: WebSocket, text: String) = handleEvent(text)
        override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = reconnectWithBackoff()
    }
}
```

### 7.1 Session config (GA: `session.type` is required)

```jsonc
{
  "type": "session.update",
  "session": {
    "type": "realtime",
    "instructions": "You are AVA, an on-device phone assistant. Use the provided tools to place calls, send SMS, look up contacts, start navigation, and control music. Confirm destructive actions verbally before calling the tool.",
    "audio": {
      "input":  { "format": "pcm16", "turn_detection": { "type": "server_vad" } },
      "output": { "format": "pcm16", "voice": "your-voice-id" }
    },
    "tools": [ /* §8 */ ],
    "tool_choice": "auto"
  }
}
```

> GA moved audio config under `session.audio.input/output` and renamed several streaming events
> (e.g. audio output deltas live under `response.output_audio.*`). Since you control the server,
> set the client to whatever names your s2s actually emits — log the first session in
> `onMessage` and pin to that.

### 7.2 Audio capture → send

Realtime defaults to **PCM16, mono, 24 kHz** base64 frames. Pixel mics are typically native
48 kHz — either request 24 kHz from `AudioRecord` directly (works on most Pixels) or downsample.
Your server is configurable, so you can also negotiate 16 kHz to avoid resampling.

```kotlin
val rec = AudioRecord(
    MediaRecorder.AudioSource.VOICE_RECOGNITION,
    24_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)

rec.startRecording()
val buf = ByteArray(chunk)
while (active) {
    val n = rec.read(buf, 0, buf.size)
    val b64 = Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
    ws?.send("""{"type":"input_audio_buffer.append","audio":"$b64"}""")
}
// With server_vad you don't manually commit; otherwise:
// ws?.send("""{"type":"input_audio_buffer.commit"}""")
```

### 7.3 Audio playback (assistant speaking)

```kotlin
val track = AudioTrack.Builder()
    .setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    .setAudioFormat(AudioFormat.Builder()
        .setSampleRate(24_000)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
    .setTransferMode(AudioTrack.MODE_STREAM).build()
track.play()

// in handleEvent(), on an output-audio delta:
val pcm = Base64.decode(deltaB64, Base64.NO_WRAP)
track.write(pcm, 0, pcm.size)
```

Handle barge-in: on `input_audio_buffer.speech_started` (or your server's equivalent), flush the
`AudioTrack` so the user can interrupt.

---

## 8. Phone functions as model tools (function-calling → Android)

Declare tools in `session.update`. The model emits
`response.function_call_arguments.done` with `name` + JSON `arguments`; your `ToolRouter` runs the
Android action and replies with a `conversation.item.create` of type `function_call_output`, then
`response.create` to let the model speak the result.

Tool schema (abridged):

```jsonc
"tools": [
  {"type":"function","name":"place_call","description":"Call a contact or number",
   "parameters":{"type":"object","properties":{"name":{"type":"string"},"number":{"type":"string"}}}},
  {"type":"function","name":"send_sms","description":"Send a text message",
   "parameters":{"type":"object","properties":{"to":{"type":"string"},"body":{"type":"string"}},"required":["to","body"]}},
  {"type":"function","name":"lookup_contact","description":"Resolve a name to phone numbers",
   "parameters":{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}},
  {"type":"function","name":"navigate","description":"Start turn-by-turn navigation",
   "parameters":{"type":"object","properties":{"destination":{"type":"string"}},"required":["destination"]}},
  {"type":"function","name":"music_control","description":"Control media playback",
   "parameters":{"type":"object","properties":{"action":{"enum":["play","pause","next","previous"]}},"required":["action"]}}
]
```

Reply pattern after running a tool:

```kotlin
ws.send(Json.encodeToString(mapOf(
  "type" to "conversation.item.create",
  "item" to mapOf(
    "type" to "function_call_output",
    "call_id" to callId,
    "output" to resultJson)
)))
ws.send("""{"type":"response.create"}""")
```

### 8.1 Calls

```kotlin
// Place (CALL_PHONE):
startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:$number"))
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

// Answer/reject (ANSWER_PHONE_CALLS, API 26+):
telecomManager.acceptRingingCall()
telecomManager.endCall()
```
For full call lifecycle/state, add a `CallScreeningService` or become the **default dialer** (role
`android.app.role.DIALER`). For simple "call Mom," `ACTION_CALL` is enough.

### 8.2 SMS

```kotlin
val sms = getSystemService(SmsManager::class.java)
sms.sendTextMessage(to, null, body, sentPI, deliveredPI)   // SEND_SMS
```
Reading threads uses `Telephony.Sms` content provider (`READ_SMS`). To send MMS or be the
canonical messenger, take the **default SMS** role (`android.app.role.SMS`).

### 8.3 Contacts

```kotlin
// Resolve name -> numbers (READ_CONTACTS) via ContactsContract.CommonDataKinds.Phone
val cur = contentResolver.query(
    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
    arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER),
    "${Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$query%"), null)
```
Return the candidates to the model as `function_call_output` so it can disambiguate verbally
("two matches — mobile or work?").

### 8.4 Maps / directions (no Google Maps)

Use intent URIs handled by Organic Maps / OsmAnd / Magic Earth (install from F-Droid):

```kotlin
// Show a place:
Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(destination)}"))

// Turn-by-turn (OsmAnd / Magic Earth handle google.navigation:):
Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(destination)}"))
// Fallback to geo: if no handler resolves.
```
"Navigate from here" / "where am I" needs `ACCESS_FINE_LOCATION` via `FusedLocation`-free
`LocationManager` (GrapheneOS uses the OS network/GPS providers, not Google's).

### 8.5 Music control

Two tiers:

- **Simple (no special access):** dispatch media keys — works for whatever player is active.
  ```kotlin
  val am = getSystemService(AudioManager::class.java)
  am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
  am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP,   KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
  // also KEYCODE_MEDIA_NEXT / _PREVIOUS
  ```
- **Rich (metadata, target a specific session):** enable your `NotificationListenerService`
  (user grants **Notification access**), then:
  ```kotlin
  val msm = getSystemService(MediaSessionManager::class.java)
  val controllers = msm.getActiveSessions(
      ComponentName(this, AvaNotificationListener::class.java))   // requires the listener
  controllers.firstOrNull()?.transportControls?.pause()
  ```
  `MediaSessionManager.getActiveSessions` needs either the notification-listener grant or the
  system-only `MEDIA_CONTENT_CONTROL` — for a user app the listener route is the one that works.

---

## 9. Permissions summary

| Capability | Permission(s) | Type | When requested |
|---|---|---|---|
| Wake word / mic capture | `RECORD_AUDIO` | runtime | first listen |
| Background listening | `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE` | normal | manifest |
| Survive reboot/doze | `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | normal/special | onboarding |
| Network to s2s | `INTERNET`, `ACCESS_NETWORK_STATE` + GrapheneOS Network toggle | normal | manifest |
| Notifications | `POST_NOTIFICATIONS` | runtime | onboarding |
| Place calls | `CALL_PHONE`, `READ_PHONE_STATE`, `READ_PHONE_NUMBERS` | runtime | first call |
| Answer/reject | `ANSWER_PHONE_CALLS` | runtime | first answer |
| SMS | `SEND_SMS`, `READ_SMS`, `RECEIVE_SMS` | runtime | first text |
| Contacts | `READ_CONTACTS`, `WRITE_CONTACTS` | runtime | first lookup |
| Navigation / location | `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | runtime | first nav |
| Be the assistant | `android.app.role.ASSISTANT` | **role** (Settings) | onboarding |
| Rich music control | Notification access (`BIND_NOTIFICATION_LISTENER_SERVICE` on service) | **special access** | optional |
| Default dialer/SMS (optional) | `android.app.role.DIALER` / `.SMS` | **role** | optional |

Roles and special-access grants are set through Settings/`RoleManager`, **not** as runtime
permission prompts.

---

## 10. Testing assistant invocation without Google services

```bash
# 1. Install
adb install -r app-debug.apk

# 2. Confirm the assistant role is available / who holds it
adb shell cmd role get-role-holders android.app.role.ASSISTANT

# 3. Set AVA as digital assistant (or do it in Settings → Apps → Default apps →
#    Digital assistant app). On userdebug builds:
adb shell cmd role add-role-holder android.app.role.ASSISTANT com.you.ava
#    On a production GrapheneOS build, set it via the Settings UI.

# 4. Verify the system sees your VoiceInteractionService
adb shell dumpsys voiceinteraction | grep -i ava

# 5. Trigger the assist pathway (no gesture hardware needed)
adb shell am start -a android.intent.action.ASSIST
adb shell input keyevent 219          # KEYCODE_ASSIST

# 6. Confirm the mic foreground service is actually running
adb shell dumpsys activity services com.you.ava | grep -iE "Wake|foreground|microphone"

# 7. Watch the realtime socket + events
adb logcat | grep -iE "Realtime|WakeWord|ToolRouter"
```

Per-capability checks:
- **Wake word:** say the keyword with the screen off; confirm `startTurn(WAKE_WORD)` in logcat and
  the green mic indicator.
- **Socket:** point the client at your s2s host; log `session.created` / `session.updated` on open.
- **Each tool in isolation:** add a hidden debug Activity (or `adb shell am broadcast`) that calls
  `ToolRouter.handle("place_call", {...})` directly, so you can validate Telephony/SMS/Contacts/geo
  without round-tripping the model.
- **End-to-end:** "Hey AVA, call <contact>" → wake → socket turn → `lookup_contact` →
  `place_call` → `ACTION_CALL`.

What you deliberately do **not** test/need: `SpeechRecognizer`, Play Services availability,
SafetyNet/Play Integrity, FCM. None are in the path.

---

## 11. Build order (suggested)

1. **Skeleton + assistant role.** VoiceInteractionService/Session/Recognition trio, get AVA into
   the Digital-assistant picker, prove the gesture/`am start ASSIST` lands in `onShow`.
2. **Realtime socket.** OkHttp client against your s2s; mic → `input_audio_buffer.append`;
   playback of output-audio deltas. Get a clean spoken round-trip with no tools.
3. **Wake word FGS.** Porcupine first; confirm screen-off trigger; reconcile mic ownership with §6.
4. **Tools, one at a time.** Contacts → calls → SMS → music (media keys) → navigation. Add the
   notification listener only when you want rich media state.
5. **Hardening.** Reconnect/backoff on socket drop, barge-in flush, battery-unrestricted
   onboarding, boot-restart of the listener.

---

### Loose ends worth deciding early
- **Wake-word vendor:** Porcupine (fast, license callout) vs openWakeWord (fully offline, more
  work). Affects whether the device is *truly* network-free at rest.
- **Audio sample rate:** negotiate 16 kHz with your server to skip 48→24 kHz resampling on Pixel
  mics, or confirm 24 kHz capture works on your specific model.
- **Call/SMS depth:** intents (`ACTION_CALL`, `SmsManager`) cover "call/text X" today; only take
  the default dialer/SMS roles if you need call screening, in-call UI, or MMS.
