# Verification record

This file separates what was **executed and passed** from what is **implemented but not yet observed** on the target phone. Nothing below is simulated or assumed to work.

## Build environment used for this version

A cloud Linux workspace with Node 22, JDK 21 and Gradle 8.14.3. Network access was limited to package registries and GitHub: **Google Maven, Maven Central, the Android SDK repository and services.gradle.org were unreachable**. Consequences:

- The APK could **not** be assembled here. It is built by `.github/workflows/android.yml` on GitHub's runners.
- The **non-Compose Kotlin** (agent, relay client, accessibility, capture, browser engine and tools, files, settings, secure store) was compiled with kotlinc 2.0.21 against the real `android-35/android.jar`. Small signature stubs stood in for AndroidX core/webkit/documentfile/lifecycle/activity and OkHttp: `evidence/typecheck-android-offline.sh`, result `evidence/android-typecheck.txt`, exit 0, no errors or warnings. The stubs mirror the documented APIs, so any mismatch with the real libraries would only show up in the CI build.
- The **Compose UI files** (`ui/**`, `ConfirmationActivity`, `BrowserActivity`) were reviewed by hand but not compiled here, because Compose artifacts only exist on Google Maven. The first CI build is their first compile.

## Executed evidence

| Check | Result | Log |
|---|---|---|
| Relay TypeScript strict type-check | pass | `evidence/relay-typecheck.txt` |
| Relay end-to-end tests (real HTTP server, real MCP SDK client, simulated phone over WebSocket) | 12/12 pass | `evidence/relay-e2e-tests.txt` |
| Android JVM unit tests (policy, escalation regexes, selectors, password masking, catalog) | 8/8 pass | `evidence/android-jvm-unit-tests.txt` |
| Android non-Compose sources vs android-35 | compile OK | `evidence/android-typecheck.txt` |
| Relay ↔ Android tool catalog consistency (48 tools, categories) | pass (test 12) | relay e2e |
| Built relay boots, `/healthz`, protected-resource metadata, 401 + `WWW-Authenticate` | observed | INSTALLATION.md §1 shows the commands |

The relay tests cover: setup-key enforcement; WebSocket auth; 401 discovery pointer; authorization-server metadata (S256, registration endpoint); DCR redirect allow-list; confidential and public clients; auth-method substitution; loopback port relaxation; pairing-code validation, single use and case-insensitivity; PKCE failure; authorization-code reuse; `tools/list` (48 tools, annotations); relay-local `device_status`; routed calls with arguments and categories; image results; dropping unknown content types; device-reported denial; schema rejection before reaching the device; timeout with a cancel frame sent to the device; honest `device_offline` with `offline_since`; reconnection; refresh rotation, the 60 s grace window and reuse revocation (`invalid_grant`); phone-initiated session revocation; and recovery after the relay restarts with a wiped state file.

## Definition of Done

| # | Requirement | Status | Evidence / what remains |
|---|---|---|---|
| 1 | Install on Galaxy S25 Ultra | **Pending** | Needs the CI-built APK; Auto Blocker steps in INSTALLATION.md §3 |
| 2 | Grant Android permissions | **Pending** | Flows implemented (restricted settings, notifications, battery, SAF, MediaProjection) |
| 3 | Pair phone with relay | Relay side **verified** (tests 1, 2, 5); phone side **pending** | `RelayClient.register` + Connect screen |
| 4 | Phone connects without a laptop | Design **verified** (outbound WSS, heartbeat, backoff); device run **pending** | |
| 5 | Configure connector in Claude | **Pending** (needs your deployed relay and account) | Server meets Claude's documented OAuth requirements (RESEARCH.md); tests 3, 4, 5, 11 exercise the same flow Claude uses |
| 6 | Claude discovers tools | Verified with the MCP SDK client (test 6); Claude itself **pending** | |
| 7 | Screenshot | **Pending** on device | a11y `takeScreenshot` and MediaProjection paths implemented; relay image path verified (test 6) |
| 8 | Inspect accessible UI | **Pending** on device | `UiTree` compiled against android-35 |
| 9 | Interact with supported UIs | **Pending** on device | Gestures, `ACTION_*`, escalation, own-UI block |
| 10 | Open embedded browser | **Pending** on device | |
| 11 | Execute JavaScript there | **Pending** on device | Promise-aware eval |
| 12 | DOM and console | **Pending** on device | |
| 13 | Network information | **Pending** on device | Three sources merged; limitations documented |
| 14 | Accurate results and errors | Relay side **verified** (tests 6, 7) | Device error codes documented in TROUBLESHOOTING.md |
| 15 | Safe disconnect/reconnect | Relay side **verified** (tests 7, 10) | Phone backoff and network callback implemented; device run pending |

## Physical-device test checklist (fill in after the first run)

| Test | Steps | Expected | Result |
|---|---|---|---|
| Install | CI artifact → install with Auto Blocker off | App opens | |
| Register | Connect → URL + setup key | Dashboard "Online"; relay log `device.registered`, `device.connected` | |
| Accessibility | Restricted-settings flow | Dashboard row green | |
| Pair Claude | Add connector → code | Connector connected; relay log `oauth.authorized` | |
| Tool discovery | Claude: "list DroidPilot tools" | 48 tools | |
| device_status | Claude | `online: true` | |
| App launch | "open Settings" | Settings in front | |
| UI tree | "what's on screen" | Tree with ids | |
| Tap / type / scroll | Settings search → type "battery" | Typed, results visible | |
| Sensitive escalation | Ask Claude to tap "Send" in a messaging app | Approval prompt on phone | |
| Own-UI block | Ask Claude to tap Approve | `own_ui_blocked` | |
| Browser navigate | example.com | Title "Example Domain" | |
| JS eval (async) | `await fetch('/').then(r=>r.status)` | 200 | |
| Console | Page with an error | Error listed | |
| Network | Any page | Requests with sources | |
| Eruda | `eruda_open_console` | Console visible on phone | |
| Screenshot | `capture_screen` | Image in Claude | |
| Secure window | Screenshot inside a banking app | `secure_window` error | |
| Disconnect | Airplane mode 2 min | `device_offline` in Claude | |
| Reconnect | Airplane off | Online within about 60 s | |
| Relay restart | Render → Manual deploy | Phone reconnects; Claude keeps working | |
| Expired auth | Revoke sessions | Claude asks to reconnect | |
| Unauthorized | `curl` POST /mcp without a token | 401 | |
| Background | Screen off 30 min, then a call | Works (with Never sleeping apps) | |
