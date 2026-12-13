# Research notes (December 2026)

Sources were inspected directly (cloned or fetched). Versions are the ones current at the time.

## AndroidAgentBridge — `pluginslab/android-agent-bridge` (MIT)

- v0.4.2, Kotlin, minSdk 29 / target 34. About 3,000 lines; 1,740 of them in a single `ToolRegistry.kt`.
- Runs **Ktor CIO + MCP Kotlin SDK 0.4.0 on the phone**, using **legacy HTTP+SSE**, bearer token, LAN only. Clients must reach the phone's IP. The official Claude apps can't, because they connect from Anthropic's cloud.
- Good, reusable ideas: multi-window accessibility snapshot with a numeric node registry; `ACTION_CLICK` with a gesture fallback; MediaProjection service registering its callback before `createVirtualDisplay`; headless WebView kept alive by manual `measure/layout`; `run_script` batching with per-step traces.
- Gaps for this project: no remote reachability, no OAuth, no per-action policy or approvals, a single tab, no network capture, no Eruda, no file scoping.

**Decision**: don't fork. The transport (on-device server, SSE) and the security model would both have to be replaced, and those are most of the code. DroidPilot reimplements the useful patterns with attribution (`UiTree`, `ScreenCaptureService`, the headless WebView idea, sequences), and the MCP server moves to the relay.

## Eruda — `liriliri/eruda` (MIT), npm `eruda@3.4.3`

- The npm build `eruda.js` (≈500 KB, UMD) is bundled unmodified in `assets/eruda/` with its LICENSE.
- Public API verified against `eruda.d.ts` and `src/`: `init(options)`, `show(name?)`, `hide()`, `get(name)`, `version`; `get('elements').select(el)` (`src/Elements/Elements.js`); `get('network').requests()` returns request objects with `url, method, status, type, subType, size, time, startTime, hasErr, resHeaders` (`src/Network/Network.js`); the console tool implements the standard console methods.
- Eruda inspects only the page it's injected into. It can't reach Chrome's or other apps' WebViews.
- The UMD wrapper picks AMD or CommonJS when `define`/`exports` exist. DroidPilot shadows them so `window.eruda` is always set.

## Eruda Android — `liriliri/eruda-android`

- A single-activity browser that injects Eruda into every page using OkHttp-based request interception of main-frame documents.
- Not reused: re-fetching documents through OkHttp breaks cookies and POST requests. DroidPilot injects via `evaluateJavascript` after `onPageFinished` instead, and uses `WebViewCompat.addDocumentStartJavaScript` for its own hook.

## Anthropic cookbook / MCP organisation

- `anthropics/anthropic-cookbook`: 726 files, none related to Android, ADB or mobile automation.
- `modelcontextprotocol/typescript-sdk` 1.32.2: Streamable HTTP server transport, an OAuth authorization-server router (`mcpAuthRouter`), bearer middleware, and zod v3/v4 support. Chosen for the relay.
- `modelcontextprotocol/kotlin-sdk` exists, but it isn't needed on the phone, since the device protocol is a small JSON message set.

## Claude remote MCP connectors (support.claude.com, claude.com/docs/connectors)

- Claude connects from Anthropic's cloud (egress `160.79.104.0/21`). The server must be public HTTPS on the default port.
- Custom connectors work on every plan; Free plans get one custom connector. Connectors added on the web are available in the mobile apps.
- OAuth: Claude needs a `401` with `WWW-Authenticate: Bearer resource_metadata=…`, uses the first `authorization_servers` entry, uses PKCE S256, and uses CIMD only when the server advertises `client_id_metadata_document_supported` plus `none` auth; otherwise DCR. DCR registers Claude as a **public client**. Callback `https://claude.ai/api/mcp/auth_callback` (and `claude.com` in future); Claude Code uses loopback redirects on any port.
- Token endpoint: form-encoded, `invalid_grant` for dead refresh tokens, rotate refresh tokens, respond within 10 s (30 s for refresh). Claude refreshes proactively and on a 401, so DroidPilot allows a 60 s grace window for a duplicate refresh.

## Android platform constraints

- **Accessibility**: `takeScreenshot` (API 30) is rate-limited and blank for secure windows. `ACTION_IME_ENTER` is API 30. A bound accessibility service exempts the app from background-activity-start limits, which `launch_app`, `browser_open` and approvals rely on.
- **Restricted settings** (Android 13+, expanded in 15): sideloaded apps must be granted "Allow restricted settings" before accessibility can be enabled.
- **Foreground services** (Android 14+): a type is mandatory. `specialUse` (with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`) is used for the agent: `dataSync` is time-limited on Android 15, and `connectedDevice` requires specific runtime permissions.
- **MediaProjection** (Android 14+): start the FGS with type `mediaProjection` before `getMediaProjection`; each consent token is single-use; register the callback before `createVirtualDisplay`; the default can be single-app sharing, so request `createConfigForDefaultDisplay()` for whole-screen capture.
- **WebView security** (developer.android.com, insecure native bridges): avoid `addJavascriptInterface` on pages with untrusted content. DroidPilot exposes no bridge at all.
- **Samsung One UI 7 (S25 Ultra, Android 15)**: Auto Blocker is on by default and blocks sideloading; aggressive app sleeping needs "Never sleeping apps".

## Hosting (relay)

- Render Free: 750 instance-hours per month; sleeps after 15 min without inbound HTTP requests **or WebSocket messages** (WebSocket messages count since a February 2026 change); ephemeral disk; about a minute to wake.
- Hence: an app-level heartbeat every 25 s from the phone, and stateless signed tokens so restarts don't log anyone out.

## Building APKs without a computer

- GitHub Actions (ubuntu-latest, JDK 17, Gradle 8.11.1, AGP 8.7.3) builds without a local toolchain: the supported path.
- Termux: possible with Termux's `aapt2` and an `android.aapt2FromMavenOverride` override, but AGP/aapt2 version skew makes it fragile. Documented as advanced in INSTALLATION.md.
