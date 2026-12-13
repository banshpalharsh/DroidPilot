# Android permissions

DroidPilot asks for each capability separately. Nothing below is granted silently, and every permission can be revoked in Android settings.

| Permission | Why | Required for | How to grant |
|---|---|---|---|
| Accessibility service "DroidPilot automation" | Read UI trees, tap, type, scroll, Back/Home, take screenshots (Android 11+), and launch apps from the background | All UI tools, `capture_screen`, `launch_app`, `browser_open`, approval pop-ups | See below (restricted settings) |
| Notifications (`POST_NOTIFICATIONS`, Android 13+) | Persistent "agent active" notification; approval prompts | Approvals when the app is in the background | Prompt on first Start, or Settings tab |
| Foreground service, special use (`FOREGROUND_SERVICE_SPECIAL_USE`) | Keep the relay connection while the screen is off | Agent | Automatic (install-time) |
| Foreground service, media projection | Optional MediaProjection capture session | `request_screen_capture_permission` | Android shows a consent dialog every session |
| Ignore battery optimisations | Keep the WebSocket alive in Doze | Reliable background operation | Settings tab → Battery optimisation |
| Run at startup (`RECEIVE_BOOT_COMPLETED`) | Optional auto-start after reboot | "Start on boot" toggle | Automatic; off by default |
| Folder access (Storage Access Framework) | Only the folders you pick | File tools | Settings tab → Authorise a folder… |

Not requested: `QUERY_ALL_PACKAGES` (a `<queries>` launcher filter is enough), storage permissions, SMS, contacts, location, camera, microphone, overlay, device admin, notification listener.

## Enabling the accessibility service on Android 13–16 (sideloaded app)

Android marks accessibility as a **restricted setting** for apps installed from an APK. The toggle stays grey until you allow it:

1. Settings → Accessibility → **Installed apps** → **DroidPilot automation** → try to turn it on. You see "Restricted setting". Tap OK. This attempt is what unlocks the next step.
2. Settings → Apps → **DroidPilot** → **⋮** (top right) → **Allow restricted settings** → confirm with your PIN or fingerprint.
3. Back in Accessibility → Installed apps → DroidPilot automation → **On** → Allow.

The dashboard's **Accessibility** row turns green. On One UI the path can also be Settings → Accessibility → Installed apps.

## Samsung One UI specifics (Galaxy S25 Ultra)

- **Auto Blocker** must be off to install the APK. It doesn't need to stay off afterwards.
- **Battery**: Settings → Battery → Background usage limits → **Never sleeping apps** → add DroidPilot. Also turn off "Put unused apps to sleep" for it. Without this, One UI may kill the agent after a while with the screen off.
- **Accessibility service turned off after an update or crash**: Android disables an accessibility service whose app crashes repeatedly. Re-enable it as above.
- **Secure Folder / Knox**: apps inside Secure Folder aren't visible to DroidPilot.

## Screen capture

Two methods. Both require the **Allow screen capture** switch (off by default):

1. **Accessibility screenshot** (default, Android 11+): no extra dialog, about 3 captures per second maximum, fails on `FLAG_SECURE` windows (banking apps, password screens), which return `secure_window`.
2. **MediaProjection** (optional): Android shows its consent dialog. On Android 14+ DroidPilot requests the whole display (`createConfigForDefaultDisplay`), starts its `mediaProjection` foreground service before using the token, and needs fresh consent after every stop. A status-bar indicator is visible while it runs. Android 15+ may hide sensitive notification content while the screen is being shared.

Screenshots are taken only when Claude calls a capture tool. Approval screens set `FLAG_SECURE` and never appear in captures.

## What accessibility cannot do (by design)

- Interact with the lock screen, biometric prompts, or system permission dialogs (refused or blank).
- Read apps that draw everything on a canvas (games, some Flutter apps): use `capture_screen` + `tap_coordinates`.
- Type into fields that reject `ACTION_SET_TEXT` (some terminals and custom keyboards).
- Operate DroidPilot's own screens: blocked so Claude can't approve its own requests.
