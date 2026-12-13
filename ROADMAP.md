# Roadmap

## Phase status

| Phase | Scope | Status |
|---|---|---|
| 1 Research & architecture | Repos, licenses, constraints, design | Done: RESEARCH.md, ARCHITECTURE.md |
| 2 Android app | Compose UI, browser + Eruda, accessibility, permissions, status | Code complete; non-Compose sources type-checked; APK built by CI; **not yet run on a device** |
| 3 MCP functionality | 48 tools, validation, structured results | Relay side tested end to end with a simulated device; phone handlers written |
| 4 Cloud relay | HTTPS endpoint, WebSocket, pairing, auth, routing, reconnection, Streamable HTTP | Done and tested (12 end-to-end tests) |
| 5 Claude integration | Connector registration, OAuth, discovery, execution | Matches Claude's documented OAuth requirements; **needs your deployed relay + account to verify** |
| 6 Physical testing | Galaxy S25 Ultra matrix | Pending: checklist in VERIFICATION.md |
| 7 Documentation | All requested documents | Done; screenshots pending device run |

## Next (MVP hardening, after the first device run)

1. Fix whatever the first CI build and S25 Ultra run surface; record the results in VERIFICATION.md.
2. Instrumented tests (`androidTest`) for `UiTree` on a test activity and for `BrowserEngine.evaluate` on a local HTML asset.
3. Persistent relay state option (SQLite on a mounted disk, or a free-tier key-value store) so revocations survive restarts on hosts with ephemeral disks.
4. Per-tool policy overrides (for example, allow `browser_eval` but ask for `tap_element`).
5. Approval "allow for 10 minutes" to reduce prompt fatigue during supervised sessions.

## Later

- CIMD support (`client_id_metadata_document_supported`) so Claude can skip DCR.
- Multiple devices per Claude account (device picker argument), and a device list page on the relay.
- `get_notifications` (accessibility notification events, opt-in), clipboard tools.
- WebView tab persistence; HAR export of the network log; request blocking rules.
- MediaProjection-based short screen recordings (opt-in, size-capped).
- Play-compliant build flavour (no `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, accessibility disclosure flow).

## Won't do

Root, ADB-over-network, shell access, Chrome DevTools Protocol for third-party apps, bypassing FLAG_SECURE, the lock screen or permission dialogs.
