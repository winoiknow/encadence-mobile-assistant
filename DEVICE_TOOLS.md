# Device Tools — Webhook Contract (Hermes → Phone)

The phone runs a small **token-secured HTTP server** (the "device tools" webhook receiver).
Because the realtime harness can't forward tool calls to the client, the **Hermes agent** executes
device actions by POSTing webhooks to the phone. This file is the contract to build the Hermes
skill against; the Android side implements exactly these endpoints.

## Connection

- **Base URL:** `http://<phone-lan-ip>:<port>` — default port **8767**. The app shows its current
  IP:port in Settings. (Phone and Hermes/s2s are on the same LAN — `realtime.anteon.group`
  resolves to `192.168.1.24`.)
- **Transport:** plain HTTP on the LAN. The bearer token is the security boundary; treat the LAN
  as semi-trusted. (TLS with a device cert is a later hardening option.)
- **Auth:** every request must carry `Authorization: Bearer <device-token>`. The token is generated
  on-device and shown in Settings — copy it into the Hermes skill config. Missing/zero/wrong token
  → `401`.
- **Content type:** request and response bodies are JSON (`application/json`).
- **Session targeting:** Hermes should call these webhooks **only when the session is from the
  phone** (the phone identifies itself to Hermes out of band — e.g. a per-device marker in the
  realtime connection / system prompt). The token also scopes calls to the right device.

## Common responses

- `200` `{ "ok": true, ... }` on success (per-tool fields below).
- `200` `{ "ok": false, "error": "<message>" }` when the action ran but failed (e.g. permission
  not granted, no contact match) — so Hermes can speak the reason.
- `401` unauthorized (bad/missing token). `404` unknown tool. `400` malformed JSON.

## Tools

### 1. `lookup_contact` — resolve a name to phone numbers
`POST /tool/lookup_contact`
```jsonc
// request
{ "query": "mom" }
// response
{ "ok": true, "matches": [ { "name": "Mom", "number": "+15551234567", "type": "mobile" } ] }
```
Returns 0+ matches so Hermes can disambiguate verbally before calling.

### 2. `place_call` — start a phone call
`POST /tool/place_call`
```jsonc
// request — provide number (preferred) or name (resolved via contacts)
{ "number": "+15551234567" }      // or: { "name": "Mom" }
// response
{ "ok": true, "dialed": "+15551234567" }
```

### 3. `send_sms` — send a text message
`POST /tool/send_sms`
```jsonc
// request
{ "to": "+15551234567", "body": "On my way" }
// response
{ "ok": true }
```

### 4. `music_control` — control media playback
`POST /tool/music_control`
```jsonc
// request — action ∈ play | pause | next | previous
{ "action": "pause" }
// response
{ "ok": true }
```

### 5. `navigate` — start navigation to a destination
`POST /tool/navigate`
```jsonc
// request
{ "destination": "123 Main St" }
// response
{ "ok": true }
```

## Health

`GET /health` → `200 { "ok": true, "tools": ["lookup_contact","place_call","send_sms","music_control","navigate"] }`
(No auth required; for the Hermes skill / the app to confirm reachability.)

## Notes for the Hermes skill

- Define one tool per endpoint above with the same JSON argument shape; on a tool call, POST to the
  device base URL + path with the bearer token and the arguments as the JSON body, then feed the
  JSON response back to the model so it can confirm the result to the user verbally.
- Destructive actions (`place_call`, `send_sms`) should be confirmed with the user **before** the
  webhook is called (the model asks "Call Mom?" → user confirms → tool call).
