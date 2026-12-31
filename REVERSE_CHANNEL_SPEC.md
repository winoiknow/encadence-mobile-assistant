# Reverse Device Channel — Design Spec (shelved)

> **Replaced** by the Device-Tools-Server project and `tools/DeviceChannel.kt`. Kept for background.

**Status: NOT implemented. Held for future use.** The shipping design reaches the phone via an
**inbound webhook over a WireGuard tunnel** (the phone has a stable overlay IP; Hermes POSTs to it —
see [DEVICE_TOOLS.md](DEVICE_TOOLS.md)). That works and is the current path. This document specs an
**alternative** transport — a phone-initiated, always-open control channel — for the day we want to
**remove the VPN dependency** entirely.

---

## 1. Why this exists

A phone behind carrier-grade NAT / arbitrary Wi-Fi is **not inbound-reachable** from the cloud. The
current design solves that with a VPN (the phone gets a routable overlay IP). The reverse channel
solves it a different way: the phone makes an **outbound** connection to the server and tool calls
are **pushed down that already-open socket**. Outbound is always allowed through NAT, so this works
on bare cell or any Wi-Fi with **no tunnel at all**.

**Adopt this if/when:** you want device tools to work without requiring WireGuard to be up, or you
want zero inbound exposure on the phone, or you're fanning out to many devices where managing VPN
membership per device is annoying.

**Don't bother while:** the WG path is acceptable (it is today). This is strictly an alternative,
not an upgrade — it trades client simplicity + a new server service for dropping the VPN.

---

## 2. The two "states" people conflate

- **NAT state** is held open by *traffic on the flow*. It's the **phone's** responsibility (the side
  behind NAT) to send periodic keepalives so the router's idle timer doesn't evict the mapping. A
  WebSocket PING every 20–30 s does this — the app's `RealtimeClient` already uses
  `pingInterval(20, SECONDS)`; reuse that.
- **Session/connection state** is held by a small **server-side gateway**: a registry of which
  device is currently connected, plus request/response correlation. This is *not* NAT state — it's a
  `Map<deviceId, liveSocket>` and a table of in-flight calls. Lightweight.

The server does **not** "keep NAT open." The phone does (keepalives). The server just accepts the
connection, answers pings, and routes tool calls.

---

## 3. Architecture

```
                         ┌─────────────────────── server side (winoiknow/encadence-speech2speech infra) ────────────┐
  ┌───────────┐  wss     │  ┌──────────────────┐         internal call          ┌───────────────┐                   │
  │  Phone    │─────────────▶│  Device Gateway  │◀───────────────────────────────│  Hermes skill │                   │
  │ DeviceCh. │  (outbound,  │  registry +      │   "run tool X on device Y" →   │ (tool caller) │                   │
  │  client   │◀─────────────│  correlation     │───────────────────────────────▶│               │                   │
  └─────┬─────┘  push tool   └──────────────────┘         result ↩               └───────────────┘                   │
        │ call               └──────────────────────────────────────────────────────────────────────────────────────┘
        ▼
  ToolRouter (unchanged) → Android action → result back up the socket
```

- **Phone (`DeviceChannel` client):** opens one persistent `wss://` to the gateway, authenticates,
  keeps it warm, executes pushed tool calls via the **existing `ToolRouter`**, sends results back.
- **Device Gateway (new server service):** accepts device sockets, registers them by device
  identity, and gives Hermes an internal "call tool on device" RPC that pushes over the right socket
  and awaits the reply.
- **Hermes skill:** instead of POSTing to the phone's IP, calls the gateway with a `device_id`. It
  no longer needs to know the phone's address at all — the gateway owns the live socket.

---

## 4. Connection lifecycle (phone side)

1. **When:** start the channel from the same permitted-starter context as the wake FGS
   (`AssistantInteractionService.onReady` / a foreground Activity). Run it inside a foreground
   service (reuse the `specialUse` pattern from `WebhookService`, or fold into it).
2. **Connect:** `wss://<gateway-host>/device` with `Authorization: Bearer <device-token>` (reuse
   `WebhookConfig.token`). Optionally send a `device.hello` frame with metadata.
3. **Keepalive:** WS PING every 20–30 s (OkHttp `pingInterval`). This is the NAT keepalive.
4. **Reconnect:** bounded exponential backoff on drop (mirror `RealtimeClient`'s 0.5→8 s ladder,
   but **no max-attempts cap** — this channel is meant to stay up indefinitely). Reconnect on
   network change (`ConnectivityManager` callback) so roaming re-establishes promptly.
5. **Lifecycle toggle:** gate behind the same "Device tools" switch in Settings.

---

## 5. Wire protocol (envelope)

JSON text frames. **Tool names and arg/result schemas are unchanged — reuse
[DEVICE_TOOLS.md](DEVICE_TOOLS.md).** Only the envelope is new.

**Phone → Gateway (on connect):**
```jsonc
{ "type": "device.hello", "device_id": "<stable-id>", "app_version": "1.0", "tools": ["lookup_contact","place_call","send_sms","music_control","navigate"] }
```
(Auth is the bearer header; `device_id` lets the gateway key the registry. `device_id` can be the
token's identity or a separate stable per-install UUID.)

**Gateway → Phone (tool call):**
```jsonc
{ "type": "tool.call", "id": "<correlation-uuid>", "tool": "place_call", "args": { "number": "+1555..." } }
```

**Phone → Gateway (result):**
```jsonc
{ "type": "tool.result", "id": "<correlation-uuid>", "result": { "ok": true, "dialed": "+1555..." } }
```
`result` is exactly what `ToolRouter.handle(tool, args)` returns today.

**Errors:** `{ "type": "error", "id": "<id|null>", "error": "<message>" }`
**App-level heartbeat (optional, if WS ping insufficient):** `{ "type": "ping" }` / `{ "type": "pong" }`.

---

## 6. Server gateway responsibilities

- **Registry:** `Map<deviceId, Connection>`. On connect, authenticate the bearer token → resolve
  `deviceId`; register. On disconnect, remove. If a device reconnects, replace the old entry
  (last-writer-wins; close the stale socket).
- **Hermes-facing RPC:** e.g. `POST /internal/device/{deviceId}/tool/{name}` (localhost / internal
  network only). Flow: look up the device's socket → send `tool.call` with a fresh correlation id →
  park a future keyed by that id → on matching `tool.result`, resolve and return the JSON to Hermes.
- **Timeouts:** per-call deadline (e.g. 10 s for fast tools; longer if a tool can block). On timeout
  return `{ "ok": false, "error": "device timeout" }` so Hermes can speak the failure.
- **Device offline:** if no live socket for `deviceId`, return `{ "ok": false, "error": "device offline" }`.
- **Auth:** validate the bearer token on connect; map token → device. The same token guards the
  channel that guards the webhooks today.
- **Concurrency:** allow N in-flight calls per device (correlation ids make this safe). Cap if needed.

The gateway is a small WebSocket server (FastAPI/Starlette `websockets`, or whatever the s2s stack
uses). It lives in the **server repo** (`winoiknow/encadence-speech2speech` or the Hermes service), not here.

---

## 7. Hermes integration

Today the skill POSTs `http://<phone>:8767/tool/<name>`. Under this design it instead calls the
gateway's internal RPC with a `device_id`. The skill no longer needs the phone's address or the
per-turn endpoint injection — it just needs to know **which device** the session belongs to
(derivable from the authenticated realtime session identity). The current per-turn address injection
(`ConversationController.buildTurnContext`) becomes unnecessary; a `device_id` marker is enough.

---

## 8. Security

- **Transport:** `wss://` terminated at the server edge with a real cert — no self-signed/pinning
  needed (unlike the inbound-to-phone case). The phone is the client, so standard CA validation
  applies.
- **Auth:** bearer token on connect (reuse `WebhookConfig.token`); rotate via the existing
  "Regenerate token" control. Consider binding token→deviceId server-side so a leaked token can't
  impersonate another device.
- **No inbound exposure on the phone** at all — strictly outbound. Eliminates the entire inbound /
  rp_filter / per-app-VPN class of problems we hit with the tunnel.

---

## 9. Reuse / what changes in the app

- **Reused unchanged:** `ToolRouter` (and all five tool handlers), `WebhookConfig.token`, the OkHttp
  WebSocket + ping pattern from `RealtimeClient`, the foreground-service pattern from
  `WebhookService`.
- **New:** a `DeviceChannel` class (OkHttp `WebSocketListener`) that connects, authenticates, parses
  the envelope, dispatches `tool.call` → `ToolRouter.handle` → sends `tool.result`; plus reconnect/
  keepalive. Wire it to start where `WebhookService` starts.
- **Retired (if fully switching):** the inbound `WebhookServer`/NanoHTTPD listener and the per-turn
  address injection. (Could keep both behind a setting — "LAN/VPN webhooks" vs "outbound channel" —
  since `ToolRouter` is shared.)

---

## 10. Alternative considered: multiplex over the realtime socket

Instead of a *second* always-on socket, tool calls could ride the **existing realtime WebSocket**
that's already open during a turn: the s2s server would relay Hermes' tool call to the client over
that socket, and the client would reply. Pros: no extra connection, no extra battery, no separate
gateway. Cons: only works *during* a turn (the realtime socket is recycled on close), and it
requires extending the s2s realtime protocol with tool-call/-result events the client and server
both honor. Reasonable if tool calls only ever happen inside an active turn (they do today). Keep as
a lighter-weight option if the always-on channel's battery cost is unwelcome.

---

## 11. Failure modes & notes

- **Battery:** an always-on socket + 20–30 s pings is cheap but non-zero; it's a foreground service.
  The multiplex option (§10) avoids this.
- **Duplicate connections:** handle reconnect races with last-writer-wins in the registry.
- **Ordering:** correlation ids make concurrent/out-of-order results safe; don't assume FIFO.
- **Offline device:** Hermes should degrade gracefully ("I can't reach your phone right now").

---

## 12. Decisions to make if/when implementing

1. Separate always-on channel (§3) vs multiplex over the realtime socket (§10).
2. `device_id` scheme: derive from token, or a separate stable per-install UUID surfaced in Settings.
3. Keep the inbound webhook path as a selectable fallback, or retire it.
4. Where the gateway lives (standalone service vs inside the Hermes service vs inside s2s).
