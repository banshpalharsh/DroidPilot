# Troubleshooting

Start with `device_status` in Claude, or the dashboard on the phone. Both tell you whether the relay sees the phone.

## Relay / deployment

| Symptom | Cause | Fix |
|---|---|---|
| Render build fails on `npm ci` | Lockfile out of sync | `cd relay && npm install && git commit -am lock && git push` |
| `/healthz` slow (~1 min) then OK | Free instance was asleep | Start the agent on the phone; its heartbeat keeps the relay awake |
| Logs: `Missing required environment variable RELAY_SETUP_KEY` | Not set in Render | Dashboard → service → Environment → add it → Save (redeploys) |
| Phone: "Relay rejected the setup key" | Typo, or key changed | Copy the value from Render → Environment |

```bash
R=https://<your-service>.onrender.com
curl -s $R/healthz
curl -s $R/.well-known/oauth-protected-resource/mcp
curl -si -X POST $R/mcp -H 'content-type: application/json' -d '{}' | head -5   # expect 401 + WWW-Authenticate
```

## Claude connector

| Symptom | Cause | Fix |
|---|---|---|
| "Couldn't reach the MCP server" | Relay asleep, wrong URL, or trailing slash | Start the agent, wait for `/healthz`, use exactly `https://…/mcp` |
| "Authorization with the MCP server failed" right after Connect | Discovery or DCR blocked | `curl` checks above; check `ALLOWED_REDIRECT_HOSTS` includes `claude.ai,claude.com` |
| Pairing page: "Invalid or expired code" | Code older than 5 min, already used, or agent offline when generated | Generate a new code while the dashboard says Online |
| Pairing page: "Too many attempts" | Rate limit (10 per 10 min per IP) | Wait 10 minutes |
| Pairing page: "Authorization request expired" | Page open longer than 10 min | Start Connect again from Claude |
| Tools worked, now every call says the token is invalid | Sessions revoked, refresh reuse detected, or `RELAY_SECRET` rotated | Claude → Settings → Connectors → DroidPilot → Disconnect, then Connect and pair again |
| Claude doesn't use the tools | Connector disabled in this chat | Tools menu → enable DroidPilot; mention "DroidPilot" in the prompt |

## Phone

| Error code / symptom | Meaning | Fix |
|---|---|---|
| `device_offline` | Phone not connected | Open DroidPilot → Start agent; check internet; Never-sleeping-apps (ANDROID_PERMISSIONS.md) |
| Dashboard stuck on "Reconnecting…" | Network or relay down | Pull to retry by toggling Wi-Fi; check `/healthz`; the retry delay caps at 60 s |
| "Credential rejected" | Device unregistered or relay secret rotated | Connect → Unregister, then register again |
| `accessibility_disabled` | Service off (often after an update or crash) | ANDROID_PERMISSIONS.md → restricted settings steps |
| Accessibility toggle greyed out | Restricted settings (sideloaded app) | App info → ⋮ → Allow restricted settings |
| `screen_capture_disabled` | Switch off | Settings tab → Allow screen capture |
| `capture_failed: secure_window` | Foreground app uses FLAG_SECURE | By design; can't be bypassed |
| `capture_failed: rate_limited` | More than ~3 screenshots/s | Retry after 0.5 s |
| `element_not_found` | App doesn't expose that node | `get_ui_tree` to see what is there; `capture_screen` + `tap_coordinates` |
| `stale_element` | Ids reset by a newer tree/find call | Call `find_ui_elements` again or use text selectors |
| `own_ui_blocked` | Command targeted DroidPilot's own screens | By design |
| `denied` / `confirmation_timeout` | You denied, or nobody approved in time | Expected. Change the timeout in Settings → Action policy |
| `blocked_by_android` launching apps | Background activity start refused | Keep the accessibility service on (it grants the exemption) |
| `set_text_failed` | Field rejects ACTION_SET_TEXT | Tap the field, then use the on-screen keyboard via `tap_coordinates` |
| Agent stops overnight | One UI battery management | Never sleeping apps + battery optimisation exemption |
| Can't install update ("conflicts with an existing package") | Different signing key | Set up stable signing (INSTALLATION.md §2) or uninstall first |

## Browser

| Symptom | Cause | Fix |
|---|---|---|
| `javascript_disabled` | JS switched off | Settings → Browser → JavaScript |
| `eruda_failed` | Page CSP blocks Eruda's styles/scripts | Use `browser_eval`, `browser_console`, `browser_network_requests`, which don't depend on Eruda |
| Eruda network panel empty | Eruda only records requests made after it was injected | Use `browser_network_requests`, or reload after `eruda_open_console` |
| `status: null` in network list | Native interception can't read the status of successful subresources | Status comes from fetch/XHR hooks or Resource Timing where available |
| `js_syntax_error` | Script didn't parse in function-body mode | Remove `as_function`, or fix the syntax |
| Page renders but screenshot is blank | Browser was never shown and the page uses lazy rendering | `browser_open` (brings it on screen), then screenshot |

## Collecting logs

- Phone: Activity tab → **Copy**.
- Relay: Render → service → Logs (JSON lines; `"level":"audit"` entries show every tool call and pairing event).
- Relay audit from the phone: Connect → **Fetch relay audit log**.
