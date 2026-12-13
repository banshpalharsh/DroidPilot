# DroidPilot

Turn your Android phone into a permission-controlled device that the **official Claude app** can operate through a custom MCP connector, with no root, no ADB, no laptop and no Claude API key.

```
Claude (Anthropic cloud) ──HTTPS / MCP Streamable HTTP + OAuth 2.1──▶ DroidPilot relay (Render, free)
                                                                            ▲
                                       outbound, authenticated WSS ─────────┘
                                                                            │
                                                         DroidPilot app on your phone
                                         AccessibilityService · WebView + Eruda · MediaProjection · SAF
```

Claude never talks to the phone directly. The phone dials out to a small relay you deploy, the relay exposes the MCP endpoint that you add in Claude → Settings → Connectors, and every call is routed to your phone, executed there under your policy, and answered with real results or real errors.

## What works

| Area | Tools (48) | Notes |
|---|---|---|
| Device | `device_status`, `device_info`, `list_installed_apps`, `launch_app`, `open_url`, `get_active_window`, `get_screen_snapshot` | `device_status` is answered by the relay, so Claude can tell when the phone is offline |
| UI automation | `get_ui_tree`, `find_ui_elements`, `tap_element`, `tap_coordinates`, `long_press`, `swipe`, `scroll`, `type_text`, `press_back`, `press_home`, `wait_for_element`, `execute_ui_sequence` | AccessibilityService; selectors are re-resolved on each step |
| Embedded browser | `browser_open/navigate/go_back/reload/get_info/get_dom/get_html/query_selector/click/type/eval/console/network_requests/screenshot/clear_data` | DroidPilot's own WebView only; async `eval` with Promise support |
| Eruda | `eruda_status/open_console/inspect_dom/inspect_styles/inspect_network/execute_javascript` | Upstream Eruda 3.4.3, unmodified, public API only |
| Screen | `request_screen_capture_permission`, `capture_screen`, `get_screen_dimensions` | Accessibility screenshot (Android 11+) or MediaProjection with Android 14+ consent rules |
| Files | `list_accessible_files`, `read_file`, `create_file`, `write_file`, `delete_file` | Only folders you pick (Storage Access Framework); overwrite/delete need approval |

Sensitive actions (taps on "Send"/"Pay"/"Install"…, password fields, anything inside payment apps or Settings, overwriting/deleting files, clearing browser data) wait for your approval on the phone. Remote commands can't operate DroidPilot's own approval and settings screens.

## What it deliberately does not do

- Inspect Chrome or other apps' WebViews (no DevTools protocol access without root/ADB). Use `browser_open`; `open_url` only hands a link to another app.
- Bypass FLAG_SECURE screens, the lock screen, biometric prompts or permission dialogs.
- Run shell commands, expose ADB, or listen on any port on the phone.

## Start here (about 30 minutes, phone + browser only)

| # | Do this | Where | Done when |
|---|---|---|---|
| 1 | Check the first CI runs | [Actions](https://github.com/banshpalharsh/DroidPilot/actions) | **Relay** is green. **Android APK** is green, or red with a log to send back for a fix |
| 2 | Deploy the relay: New → **Blueprint** → this repo → set `RELAY_SETUP_KEY` | [Render dashboard](https://dashboard.render.com) | `https://<service>.onrender.com/healthz` returns `{"ok":true,...}` |
| 3 | Download the APK: Actions → Android APK → latest run → **droidpilot-apk** | GitHub (in the phone browser) | `app-debug.apk` is on the phone |
| 4 | Turn off Auto Blocker, install, open DroidPilot → **Connect** → relay URL + setup key | Phone | Dashboard shows **Online** |
| 5 | Enable accessibility: try the toggle → App info → ⋮ → **Allow restricted settings** → toggle on | Phone settings | Dashboard **Accessibility: enabled** |
| 6 | claude.ai → Settings → Connectors → **Add custom connector** → `https://<service>.onrender.com/mcp` → Connect | Browser | Pairing page opens |
| 7 | DroidPilot → Connect → **Generate pairing code** → type it on the page | Phone + browser | Claude shows the connector as connected |
| 8 | In a Claude chat: "Use DroidPilot: check device_status and take a screen snapshot" | Claude app | Real screen description returned |

Generate a setup key with `openssl rand -base64 24`, or any password generator (at least 12 characters).

Details for every step: [INSTALLATION.md](INSTALLATION.md), [ANDROID_PERMISSIONS.md](ANDROID_PERMISSIONS.md), [CLAUDE_SETUP.md](CLAUDE_SETUP.md). If a step fails: [TROUBLESHOOTING.md](TROUBLESHOOTING.md).

## Quick start

1. **Deploy the relay** (free, about 5 minutes): [INSTALLATION.md §1](INSTALLATION.md#1-deploy-the-relay-render-free).
2. **Build the APK** with GitHub Actions (no laptop needed): [INSTALLATION.md §2](INSTALLATION.md#2-build-the-apk-github-actions).
3. **Install and grant permissions** on the phone: [INSTALLATION.md §3](INSTALLATION.md#3-install-on-the-galaxy-s25-ultra) and [ANDROID_PERMISSIONS.md](ANDROID_PERMISSIONS.md).
4. **Connect Claude**: [CLAUDE_SETUP.md](CLAUDE_SETUP.md).

## Repository

```
relay/        Node 22 + TypeScript relay: MCP SDK 1.32 (Streamable HTTP), OAuth 2.1 + pairing, device WebSocket hub, tests
android/      Kotlin + Jetpack Compose app (minSdk 30, targetSdk 35), JVM unit tests
.github/      CI: relay tests, APK build (debug + optional signed release)
render.yaml   One-click Render blueprint for the relay
```

## Documentation

[ARCHITECTURE](ARCHITECTURE.md) · [RESEARCH](RESEARCH.md) · [ROADMAP](ROADMAP.md) · [INSTALLATION](INSTALLATION.md) · [CLAUDE_SETUP](CLAUDE_SETUP.md) · [ANDROID_PERMISSIONS](ANDROID_PERMISSIONS.md) · [SECURITY](SECURITY.md) · [TROUBLESHOOTING](TROUBLESHOOTING.md) · [API_REFERENCE](API_REFERENCE.md) · [VERIFICATION](VERIFICATION.md)

## Status

Read [VERIFICATION.md](VERIFICATION.md) before you rely on anything here. The relay is tested end to end. The Android app has not yet been run on a physical device, and its Compose UI is compiled only by CI.

## Licenses

DroidPilot is MIT-licensed ([LICENSE](LICENSE)). It bundles [Eruda](https://github.com/liriliri/eruda) (MIT © liriliri) unmodified in `android/app/src/main/assets/eruda/` and adapts patterns from [AndroidAgentBridge](https://github.com/pluginslab/android-agent-bridge) (MIT © Pluginslab), see [THIRD_PARTY_AndroidAgentBridge_LICENSE.txt](THIRD_PARTY_AndroidAgentBridge_LICENSE.txt).
