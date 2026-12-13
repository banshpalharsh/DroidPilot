# Architecture

## Components

```
┌────────────────────────┐   MCP Streamable HTTP (POST /mcp, JSON responses)   ┌──────────────────────────────┐
│ Claude (Anthropic      │ ──────────────────────────────────────────────────▶ │ DroidPilot relay (Node 22)   │
│ cloud; web/desktop/    │   OAuth 2.1: DCR, /authorize + pairing, PKCE S256,  │ - MCP SDK 1.32 McpServer     │
│ Android app)           │   rotating refresh tokens                           │ - OAuth provider (stateless) │
└────────────────────────┘                                                     │ - DeviceHub (ws)             │
                                                                               │ - rate limits, audit         │
                                                                               └──────────────┬───────────────┘
                                                        WSS /device/ws, Bearer device token ▲ │ call / cancel
                                                        hello, hb, result, pair_request ────┘ ▼
┌───────────────────────────────────────────────────────────────────────────────────────────────────────────┐
│ DroidPilot app (Kotlin, minSdk 30 / target 35)                                                            │
│ AgentService (FGS specialUse) → RelayClient (OkHttp WS, backoff, heartbeat, network callback)             │
│   → ToolExecutor: catalog category → escalation → policy → ConfirmationManager → handler                  │
│        DeviceTools · UiTools (PilotAccessibilityService, UiTree) · BrowserTools (BrowserEngine + Eruda)   │
│        ScreenTools (a11y takeScreenshot / ScreenCaptureService MediaProjection) · FileTools (SAF)         │
│ Compose UI: Dashboard · Connect (relay + Claude connector + pairing) · Inspect (console/network/UI tree)  │
│             Activity log · Settings (permissions, policy, files, browser) · BrowserActivity · Approvals   │
└───────────────────────────────────────────────────────────────────────────────────────────────────────────┘
```

## Why a relay

Claude connects to remote MCP servers from Anthropic's infrastructure, and only to public HTTPS on port 443. A phone behind carrier NAT can't accept inbound connections, and exposing one would be unsafe anyway. So the phone dials out and the relay bridges the two.

The MCP server lives in the relay, not on the phone:

- The tool list (`tools/list`) is available even when the phone is offline, and `device_status` reports the truth instead of timing out.
- The phone needs no MCP stack, only a small JSON protocol over WebSocket. That removes the Kotlin MCP SDK and Ktor server from the APK.
- Schemas are validated (zod) before anything reaches the phone.

## Request lifecycle

1. Claude `POST /mcp` with a bearer token → `requireBearerAuth` verifies the signature, expiry, audience (`/mcp`), device revocation and grant version.
2. A fresh stateless `McpServer` + `StreamableHTTPServerTransport` handles the JSON-RPC message; tool input is validated against zod schemas.
3. `DeviceHub.call` sends `{t:"call", id, tool, args, category, deadline}` to the device's socket and arms a timer (30 s by default, 90 s for sensitive and destructive calls, longer for waits).
4. The phone's `ToolExecutor` dedupes the id, applies category → escalation → policy → approval, runs the handler, and replies `{t:"result", id, ok, content[] | error}`.
5. The relay sanitises the content (text, and images in png/jpeg/webp only), enforces a 6 MB cap, and returns an MCP result (`isError` on failure).
6. If the deadline passes, or the client aborts: the relay answers `timeout`/`cancelled` and sends `{t:"cancel", id}`; the phone cancels the coroutine. If the socket drops: every pending call fails with `device_offline`.

## Device protocol (v1)

| Direction | Message | Purpose |
|---|---|---|
| phone → relay | `hello {proto, app, info, tools[]}` | Identify build and capabilities |
| phone → relay | `hb {ts}` every 25 s | Liveness, latency, keeps free hosts awake |
| phone → relay | `result {id, ok, content, error}` | Tool result |
| phone → relay | `pair_request`, `revoke_sessions`, `rotate_request`, `unregister`, `status_request` | Owner actions |
| relay → phone | `welcome`, `hb_ack`, `call`, `cancel`, `pair_code`, `rotated`, `sessions_revoked`, `status` | |
| relay → phone | close `4003` revoked, `4009` replaced by newer connection | |

The relay pings every 20 s and terminates sockets that miss a full interval. OkHttp pings every 20 s on the phone side, and the phone reconnects if it hears nothing for 80 s. Reconnect delay is 1, 2, 4 … 64 s (capped at 60 s) plus up to 1 s of jitter, and network-available events wake it immediately.

## OAuth design (stateless)

All artefacts are HMAC-SHA256-signed JSON with distinct purposes (`client`, `pairreq`, `code`, `access`, `refresh`, `device`):

- **client_id** = `dp.` + signed {redirect_uris, name, auth method}. DCR needs no storage. Confidential client secrets are HMAC-derived from the client_id.
- **pairreq**: the authorize parameters, signed into the pairing page (10 min).
- **code**: {client, redirect_uri, PKCE challenge, device, grant version} (2 min, single use).
- **access**: {client, device, grant version, scope} (1 h). **refresh**: plus jti (30 d), rotated.

Restarting the relay or wiping its disk does not log anyone out. Device records are re-created from valid signed credentials. Revocation state (device revoked flag, grant version) lives in the state file; rotating `RELAY_SECRET` is the stateless global kill switch.

## Embedded browser

`BrowserEngine` owns `WebView` tabs created on a `MutableContextWrapper`. With no Activity on screen they're laid out manually at screen size, so pages load and JS runs headless. `BrowserActivity` re-parents the active tab and swaps the wrapper's base context to the Activity.

| Data | Source | Limits |
|---|---|---|
| Console | `WebChromeClient.onConsoleMessage`; the hook routes `error`/`unhandledrejection` to `console.error` | 1000 entries per tab |
| Network (native) | `shouldInterceptRequest` (every request: URL, method, headers, main frame), `onReceivedHttpError` (status ≥ 400), `onReceivedError` | No status for successful subresources, no bodies |
| Network (page) | Document-start hook wraps `fetch`/`XMLHttpRequest`; Resource Timing (`responseStatus` where Chromium provides it) | Page-controlled; misses service workers and WebSockets |
| Network (Eruda) | `eruda.get('network').requests()` | Only after Eruda is injected |
| JS eval | `evaluateJavascript` of an async wrapper that parks the result under a random `window` key; polled | Promise-aware; falls back to plain program evaluation for statements |

Eruda 3.4.3 is loaded from APK assets with UMD globals shadowed, so pages using AMD/CommonJS loaders still get `window.eruda`. Only public APIs are used: `init`, `show(name)`, `get('console'|'elements'|'network')`, `elements.select(el)`, `network.requests()`.

## Screen capture

`ScreenCapture.capture` prefers an active MediaProjection session (`ScreenCaptureService`: FGS type mediaProjection started before `getMediaProjection`, callback registered before `createVirtualDisplay`, full-display config on API 34+, latest frame held from `ImageReader`). Otherwise it uses `AccessibilityService.takeScreenshot` (API 30+, hardware buffer → software bitmap). Images are downscaled (longest side 1280 by default) and JPEG-encoded to keep MCP results small.

## Threading

Tool calls run on `Dispatchers.Default` under a per-call `withTimeout` derived from the relay's deadline. WebView access always goes through `Dispatchers.Main.immediate`, accessibility gestures through `dispatchGesture` callbacks, and file I/O through `Dispatchers.IO`.
