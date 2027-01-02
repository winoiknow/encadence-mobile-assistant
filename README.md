<p align="center"><img src="docs/banner.png" alt="enCadence Voice assistant for Android" width="100%"></p>

<h3 align="center">Say "Hey Jarvis" to an assistant that belongs to you.</h3>

<p align="center">
It listens for its wake word on your phone, talks with the AI on your own server,<br>and calls, texts, plays music and finds the way for you. It needs no Google services.
</p>

<p align="center">
<a href="https://github.com/winoiknow/encadence-mobile-assistant/releases/latest"><b>Download</b></a> &nbsp;·&nbsp;
<a href="#get-started"><b>Get started</b></a> &nbsp;·&nbsp;
<a href="https://github.com/winoiknow/enCadence-voice/wiki/Family-guide"><b>Family guide</b></a> &nbsp;·&nbsp;
<a href="https://github.com/winoiknow/enCadence-voice/wiki"><b>Wiki</b></a>
</p>

<table align="center">
<tr>
<td align="center" width="50%"><img src="docs/images/ask.webp" alt="Someone asks for coffee shops nearby. The assistant answers, counts down and opens a map, and keeps talking from a floating circle." width="280"></td>
<td align="center" width="50%"><img src="docs/images/text.webp" alt="Someone asks to text Alex. The assistant counts down with a Cancel button, sends the text and confirms it." width="280"></td>
</tr>
<tr>
<td align="center"><b>Ask, and keep talking over other apps</b></td>
<td align="center"><b>Texts and calls wait 3 seconds, so you can cancel</b></td>
</tr>
</table>

<p align="center"><sub>The app's own screens with an example conversation. The map is a drawing.</sub></p>

## What you can say

| Say something like | What happens |
|---|---|
| "Call Mom" or "Call Mom's mobile" | Finds the contact and calls |
| "Text Alex that I'm running late" | Sends a text message |
| "What's Dr. Lee's number?" | Looks up the contact, even if it misheard the name a little |
| "Pause the music" or "Next track" | Controls the music app that's playing |
| "Navigate to 123 Main St" | Opens directions in your maps app |
| "Show me coffee shops nearby" | Shows them in your maps app |
| "Open the GrapheneOS website" | Opens the page in your browser |
| "Open Signal" | Opens the app |
| "Wake me at 7" or "Ten-minute timer" | Sets it in the clock app |
| "Turn the music down" or "Flashlight on" | Does that |
| "What's on my calendar tomorrow?" | Reads it, and can add events too, if you allow it |
| "Any new messages?" | Reads your notifications and can answer for you, if you allow it |
| "Summarize this page" | Reads the text of the app you're looking at, if you allow it |

It can answer everything else that the AI on your server can, such as questions, web searches, or controlling your home.

## Get started

**You need:**

- **A phone with Android 13 or later.** It's made for Pixel phones with GrapheneOS, and also tested on a Samsung Galaxy Z Fold3 with Android 14.
- **An enCadence server.** Did someone invite you? Then they have one. Otherwise, [set one up](https://github.com/winoiknow/enCadence-voice/wiki/Before-you-start).
- **A maps app** for directions, such as Organic Maps, OsmAnd or Google Maps.

### 1. Install the app

On your phone, open the [newest release](https://github.com/winoiknow/encadence-mobile-assistant/releases/latest), download the `.apk` file, and tap it.
Android asks once whether to allow that. On GrapheneOS, leave **Network** allowed.

### 2. Connect it with one code

<img src="docs/images/connect.png" alt="The start screen, with the button Scan setup code" width="280" align="right">

In the enCadence console, open **My devices → Add device → Phone**. It shows a QR code. Or ask your admin to make one for you.

In the app, tap **Scan setup code** and scan it. That sets up everything: the conversation, the phone actions, and the phone's own key. The start screen then shows a green **Connected**.

A code works once, for 10 minutes. Can't scan it? Tap **Type setup code**.

*No console? You can also [enter the server yourself](INSTALL.md#3a-server-connection).*

<br clear="all">

### 3. Allow what it needs

<img src="docs/images/checklist.png" alt="The Permissions page, with a green check mark in every row" width="280" align="right">

Tap **☰ Settings → Permissions**, then the button in each row, until every row at the top has a green ✓.

- **Digital assistant app:** so that it listens, also after a restart. Choose **Voice Assistant** in the list.
- **Microphone:** to hear you.
- **Notifications:** Android shows one while the assistant is listening.
- **Phone actions:** for contacts, calls and texts. Skip it if you don't want those.
- **Display over other apps:** for the assistant itself, and the **Cancel** button.
- **Unrestricted battery:** so that Android doesn't stop it overnight.

Does Android say that a setting is *restricted*? In Android's settings for the app, tap **⋮**, then **Allow restricted settings**.

<br clear="all">

### 4. Say "Hey Jarvis"

Wait for the chime and ask something. It works with the screen off, too.

**Something doesn't work?** See the [Family guide](https://github.com/winoiknow/enCadence-voice/wiki/Family-guide#if-something-doesnt-work), or [Troubleshooting](https://github.com/winoiknow/enCadence-voice/wiki/Troubleshooting) for admins.

## Good to know

<img src="docs/images/typing.png" alt="Typing a message in the assistant" width="220" align="right">

- **Just keep talking.** It listens for about 4 seconds after each answer. To stop, say "goodbye", tap the red button, or stay quiet.
- **Interrupt it** by talking. It stops and listens.
- **Type instead** with the keyboard button. The microphone pauses meanwhile.
- **Use another app** by shrinking the assistant to a floating circle. Tap it to come back, hold it to stop, or drag it aside.
- **The colors:** green is listening, purple is thinking, blue is speaking.
- **Headphones and Bluetooth** work, also when you connect them during a conversation. Music pauses, then goes on.
- **On the lock screen** it hides the text of the conversation, and opens apps only once you unlock.
- **Tell it about yourself** under **Instructions**, such as your name or how you like answers.
- **Another wake word?** Import your own openWakeWord model (`.onnx`).

<br clear="all">

## Your privacy

- **Nothing you say leaves the phone before the wake word.** The phone recognizes it by itself.
- **During a conversation,** your server gets your voice, your instructions, and your location if you share it. It passes them to the AI and voice services that its admin chose.
- **Your location is off** until you turn it on, and then only accurate to about 1 km unless you choose **Precise location**.
- **Contacts stay on the phone.** Only matching entries go to the AI, when it looks someone up.
- **The camera** is used only while you scan a code.

The badge at the top shows how you're protected. Tap it for details:

| Badge | Meaning |
|---|---|
| 🟢 **Encrypted · Phone verified** | Encrypted, and both servers checked this phone's certificate. A copied key would be useless |
| 🟡 **Encrypted** | Encrypted, and the phone signs in with its key |
| 🔴 **Not encrypted** | At least one connection isn't encrypted by the app |
| ⚪ **Tools offline** | The phone isn't connected for calls, maps and so on |

## For admins and developers

| Page | What's in it |
|---|---|
| [The wiki](https://github.com/winoiknow/enCadence-voice/wiki) | The whole system: server, reverse proxy, certificates, troubleshooting |
| [INSTALL.md](INSTALL.md) | Setting up a phone by hand, tuning the wake word, and installing over USB |
| [DEVELOPMENT.md](DEVELOPMENT.md) | How it works, building it, and all other documents |
| [CHANGELOG.md](CHANGELOG.md) | What's new |

The rest of enCadence: [console and installer](https://github.com/winoiknow/enCadence-voice) ·
[speech2speech](https://github.com/winoiknow/encadence-speech2speech) ·
[Device Tools Server](https://github.com/winoiknow/encadence-device-tools) ·
[room speaker](https://github.com/winoiknow/encadence-smart-speaker)

## License

Apache 2.0, see [LICENSE](LICENSE). © 2026 winoiknow (Eric Alborn, Anteon Group). The included wake word models are for
non-commercial use only, see [THIRD_PARTY.md](THIRD_PARTY.md).
