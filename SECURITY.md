# Security model

DroidPilot gives a remote AI the ability to operate your phone. The design goal is that only **your** Claude account, after **you** pair it from the phone, can send commands, and that risky commands need you physically present.

## Trust boundaries

```
[Claude cloud] --(1) OAuth bearer, TLS--> [Relay] <--(2) device credential, WSS-- [Phone app] --(3) policy + approval--> [Android APIs]
```

1. **Claude → relay**: OAuth 2.1 authorization code + PKCE S256. The authorization step requires a single-use pairing code shown only in the phone app. Tokens are bound to one device (`dev` claim) and to the `/mcp` resource.
2. **Phone → relay**: a per-device credential issued at registration. Registration requires `RELAY_SETUP_KEY`, which never appears in the APK. The credential is stored encrypted with an AES-256-GCM key held in the Android Keystore. The phone only makes outbound connections; it never listens on a port.
3. **On the phone**: every call passes category policy (read / normal / sensitive / destructive), device-side escalation and, where required, explicit approval.

## Controls

| Requirement | Implementation |
|---|---|
| HTTPS / WSS | Relay is served behind TLS (Render). The app's network security config forbids cleartext except to localhost and the emulator host |
| Per-device credentials | `device` token signed with HMAC-SHA256, containing device id and version; rotated weekly (auto) or on demand |
| Short-lived pairing codes | 8 characters from a 31-symbol alphabet (~39.6 bits), 5-minute TTL, single use, one live code per device, 10 attempts per IP per 10 minutes, 100 globally |
| Token rotation | Access tokens 1 h; refresh tokens 30 d, rotated on every use; reuse after a 60 s grace window revokes every grant for the device |
| Keystore storage | `SecureStore`: AES/GCM/NoPadding, non-exportable key, prefs excluded from backup |
| Request authentication | `requireBearerAuth` (MCP SDK) with audience check; WebSocket upgrade requires the device credential |
| Authorization | Tokens carry the device id; the relay routes only to that device. DCR redirect URIs are restricted to `claude.ai`, `claude.com` and loopback (`ALLOWED_REDIRECT_HOSTS`) |
| Rate limiting | Registration 10/h/IP; pairing 10/10 min/IP; WebSocket connects 30/min/IP; MCP 240/min/device; SDK limits on OAuth endpoints |
| Replay protection | Authorization codes single-use (jti), refresh-token jti tracking, device ignores duplicate call ids, results for unknown ids are discarded |
| Audit logs | Relay: JSON lines to stdout plus a ring in the state file (tool, category, outcome, duration, never arguments). Phone: Activity log plus `audit.log` in app-private storage, with password text masked |
| Session expiration | Access 1 h, refresh 30 d, pairing 5 min, authorization code 2 min, pairing page request 10 min |
| Device revocation | Phone: "Revoke all Claude sessions" (bumps the OAuth version), "Unregister" (marks the device revoked). Global: rotate `RELAY_SECRET` |
| Explicit permissions | Accessibility, notifications, screen capture (switch off by default), folders (SAF, picked individually) |
| User confirmation | `ConfirmationActivity` with `FLAG_SECURE`, 1.2 s arming delay, approval only on an unlocked phone; the notification can only deny; auto-deny on timeout |

## Action categories

| Category | Default | Examples | Notes |
|---|---|---|---|
| READ | allow | UI tree, screenshots*, DOM, console, list/read files | *screenshots also need "Allow screen capture" |
| NORMAL | allow | tap, type, scroll, navigate, run JS in DroidPilot's browser, launch apps, create files | |
| SENSITIVE | ask | clear browser data, overwrite files, **escalations** | Can be set to allow or deny |
| DESTRUCTIVE | ask | delete files | Can't be set to allow, only ask or deny |

Device-side escalation to SENSITIVE: taps or long-presses on elements whose text or description matches send, pay, buy, order, transfer, delete, remove, uninstall, install, update, confirm, approve, accept, allow, grant, submit, post, publish, reply, call, share, sign in, log in/out, reset, wipe, block or report; typing into password fields; any gesture while a payment app (GPay, PhonePe, Paytm, BHIM, Samsung Wallet, Google Wallet), a package name containing "bank" or "wallet", Settings, a package installer, Play Store / Galaxy Store, the permission controller or System UI is in the foreground. `execute_ui_sequence` runs every step through the same gate.

The heuristics are deliberately conservative but not perfect. An app can label a payment button "Continue". Set NORMAL to **ask** if you want approval for every interaction.

## Never

- No ADB, no shell, no listening socket on the phone, no root.
- No `addJavascriptInterface`: the WebView exposes no native bridge. Console capture uses `onConsoleMessage`, network metadata uses `shouldInterceptRequest` plus in-page hooks read by `evaluateJavascript`, and async eval results are polled.
- No Claude credentials or passwords stored. The relay never sees your Claude login; it only sees its own tokens.
- No broad file access. No storage permissions are requested.
- No external-scheme navigation from web pages (`intent:`, `tel:`, `market:` are blocked), and no background downloads when the browser isn't on screen.
- The embedded browser denies file and content access and mixed content, and has Safe Browsing on.

## Known limitations and residual risks

- **Ephemeral relay disk (Render Free)**: tokens are stateless and survive restarts. A revocation stored only in the state file is forgotten if the disk is wiped. Mitigations: rotate `RELAY_SECRET` (revokes everything), or use a host with a persistent disk.
- **Prompt injection**: web pages or app content Claude reads can try to steer it. Keep Claude's per-tool confirmations on for write actions, and keep SENSITIVE on ask.
- **Pages you open in DroidPilot's browser can see the in-page network hook data** (it lives in the page's own JS context) and can tamper with what `browser_network_requests` reports for that page. Native interception data can't be altered by the page.
- **Accessibility is powerful**. Anyone with your Claude account and an active session can read what is on screen when screen capture is allowed. Stop the agent when you don't need it.
- **Debug builds** enable WebView remote debugging (`chrome://inspect` over USB). Release builds don't.

## Reporting

Open a private security advisory on the repository.
