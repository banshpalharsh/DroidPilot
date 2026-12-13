# DroidPilot MCP API reference

Generated from `relay/src/tools.ts` by `npm run docs`. Do not edit by hand.

Endpoint: `POST https://<relay>/mcp` (MCP Streamable HTTP, stateless, JSON responses). Auth: OAuth 2.1 bearer token obtained through the pairing flow (see CLAUDE_SETUP.md).

Categories: **read** (observes), **normal** (interacts), **sensitive** (on-device approval by default), **destructive** (approval always; cannot be auto-allowed). The phone may escalate a call (e.g. tapping a button labelled "Send", typing into a password field, any gesture inside a payment app or Settings) but never downgrade it.

Errors are returned as `isError: true` with a JSON text block `{"error":{"code","message"}}`. Common codes: `device_offline`, `timeout`, `cancelled`, `agent_paused`, `denied`, `confirmation_timeout`, `denied_by_policy`, `accessibility_disabled`, `screen_capture_disabled`, `element_not_found`, `stale_element`, `own_ui_blocked`, `javascript_disabled`, `not_authorized`, `result_too_large`.

## Index

- **Device**: [`device_status`](#device_status), [`device_info`](#device_info), [`list_installed_apps`](#list_installed_apps), [`launch_app`](#launch_app), [`open_url`](#open_url), [`get_active_window`](#get_active_window), [`get_screen_snapshot`](#get_screen_snapshot)
- **UI automation (AccessibilityService)**: [`get_ui_tree`](#get_ui_tree), [`find_ui_elements`](#find_ui_elements), [`tap_element`](#tap_element), [`tap_coordinates`](#tap_coordinates), [`long_press`](#long_press), [`swipe`](#swipe), [`scroll`](#scroll), [`type_text`](#type_text), [`press_back`](#press_back), [`press_home`](#press_home), [`wait_for_element`](#wait_for_element), [`execute_ui_sequence`](#execute_ui_sequence)
- **Embedded browser**: [`browser_open`](#browser_open), [`browser_navigate`](#browser_navigate), [`browser_go_back`](#browser_go_back), [`browser_reload`](#browser_reload), [`browser_get_info`](#browser_get_info), [`browser_get_dom`](#browser_get_dom), [`browser_get_html`](#browser_get_html), [`browser_query_selector`](#browser_query_selector), [`browser_click`](#browser_click), [`browser_type`](#browser_type), [`browser_eval`](#browser_eval), [`browser_console`](#browser_console), [`browser_network_requests`](#browser_network_requests), [`browser_screenshot`](#browser_screenshot), [`browser_clear_data`](#browser_clear_data)
- **Eruda**: [`eruda_status`](#eruda_status), [`eruda_open_console`](#eruda_open_console), [`eruda_inspect_dom`](#eruda_inspect_dom), [`eruda_inspect_styles`](#eruda_inspect_styles), [`eruda_inspect_network`](#eruda_inspect_network), [`eruda_execute_javascript`](#eruda_execute_javascript)
- **Screen**: [`request_screen_capture_permission`](#request_screen_capture_permission), [`capture_screen`](#capture_screen), [`get_screen_dimensions`](#get_screen_dimensions)
- **Files (Storage Access Framework)**: [`list_accessible_files`](#list_accessible_files), [`read_file`](#read_file), [`create_file`](#create_file), [`write_file`](#write_file), [`delete_file`](#delete_file)

## Device

### device_status

*Device status* · category **read** · answered by the relay (works while the phone is offline)

Report whether the paired phone is connected to the relay right now, when it was last seen, app version and in-flight requests. Call this first if other tools fail.

No arguments.

### device_info

*Device info* · category **read**

Model, manufacturer, Android version/SDK, screen size and density, battery, DroidPilot permissions (accessibility, screen capture, notifications) and current policy settings.

No arguments.

### list_installed_apps

*List installed apps* · category **read**

List launchable installed apps (package name + label). Android package visibility rules apply.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `filter` | string |  | Case-insensitive substring of label or package. ≤100 chars |
| `include_system` | boolean |  |  |

### launch_app

*Launch app* · category **normal**

Bring an installed app to the foreground by package name using its launcher intent.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `package_name` | string | yes | ≤200 chars |

### open_url

*Open URL externally* · category **normal**

Open an http(s) URL with ACTION_VIEW in another app (default browser, or package_name e.g. com.android.chrome). For DOM/console/network inspection use browser_open instead: external browsers cannot be inspected.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `url` | string | yes | ≤4000 chars |
| `package_name` | string |  | ≤200 chars |

### get_active_window

*Active window* · category **read**

Foreground package, activity/window title and window list. Cheap; use before deciding what to inspect.

No arguments.

### get_screen_snapshot

*Screen snapshot* · category **read**

One-shot overview: active window, a compact list of interactive elements with ids, and (if screen capture is allowed in DroidPilot) a downscaled screenshot. Best first call when working on an unfamiliar screen.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `include_screenshot` | boolean |  | Default true |
| `max_elements` | integer |  | min 1, max 300 |

## UI automation (AccessibilityService)

### get_ui_tree

*UI tree* · category **read**

Accessibility hierarchy of the visible windows. Elements get numeric ids usable by tap_element etc. until the next tree/find call. Apps that draw their own UI (games, some Flutter/Compose canvases) or FLAG_SECURE screens may expose little or nothing.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `max_depth` | integer |  | min 1, max 60 |
| `interactive_only` | boolean |  |  |
| `all_windows` | boolean |  | Include system UI and IME windows (default true) |
| `format` | `text` / `json` |  |  |

### find_ui_elements

*Find UI elements* · category **read**

Search the accessibility tree and return matching elements with ids and bounds. Identify the element with element_id or with any combination of text / text_contains / resource_id / content_desc / class_name.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `element_id` | integer |  | Element id from the most recent get_ui_tree / find_ui_elements call |
| `text` | string |  | Exact visible text. ≤500 chars |
| `text_contains` | string |  | Case-insensitive substring of visible text. ≤500 chars |
| `resource_id` | string |  | View resource id, e.g. com.android.chrome:id/url_bar. ≤300 chars |
| `content_desc` | string |  | Substring of the accessibility content description. ≤500 chars |
| `class_name` | string |  | Substring of the view class name, e.g. EditText. ≤200 chars |
| `index` | integer |  | Pick the Nth match (default 0). min 0, max 200 |
| `clickable` | boolean |  |  |
| `editable` | boolean |  |  |
| `scrollable` | boolean |  |  |
| `limit` | integer |  | min 1, max 200 |

### tap_element

*Tap element* · category **normal**

Tap an element (ACTION_CLICK, falls back to a gesture at its centre). Identify the element with element_id or with any combination of text / text_contains / resource_id / content_desc / class_name. Buttons labelled send/pay/buy/delete/install/confirm etc. require confirmation on the phone.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `element_id` | integer |  | Element id from the most recent get_ui_tree / find_ui_elements call |
| `text` | string |  | Exact visible text. ≤500 chars |
| `text_contains` | string |  | Case-insensitive substring of visible text. ≤500 chars |
| `resource_id` | string |  | View resource id, e.g. com.android.chrome:id/url_bar. ≤300 chars |
| `content_desc` | string |  | Substring of the accessibility content description. ≤500 chars |
| `class_name` | string |  | Substring of the view class name, e.g. EditText. ≤200 chars |
| `index` | integer |  | Pick the Nth match (default 0). min 0, max 200 |

### tap_coordinates

*Tap coordinates* · category **normal**

Tap absolute screen pixel coordinates. Fallback for UIs without accessible elements.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `x` | integer | yes | min 0 |
| `y` | integer | yes | min 0 |

### long_press

*Long press* · category **normal**

Long-press an element or coordinates. Identify the element with element_id or with any combination of text / text_contains / resource_id / content_desc / class_name. Or pass x and y.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `element_id` | integer |  | Element id from the most recent get_ui_tree / find_ui_elements call |
| `text` | string |  | Exact visible text. ≤500 chars |
| `text_contains` | string |  | Case-insensitive substring of visible text. ≤500 chars |
| `resource_id` | string |  | View resource id, e.g. com.android.chrome:id/url_bar. ≤300 chars |
| `content_desc` | string |  | Substring of the accessibility content description. ≤500 chars |
| `class_name` | string |  | Substring of the view class name, e.g. EditText. ≤200 chars |
| `index` | integer |  | Pick the Nth match (default 0). min 0, max 200 |
| `x` | integer |  |  |
| `y` | integer |  |  |
| `duration_ms` | integer |  | min 300, max 5000 |

### swipe

*Swipe* · category **normal**

Straight-line swipe gesture between two points.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `x1` | integer | yes |  |
| `y1` | integer | yes |  |
| `x2` | integer | yes |  |
| `y2` | integer | yes |  |
| `duration_ms` | integer |  | min 50, max 5000 |

### scroll

*Scroll* · category **normal**

Scroll the screen or a scrollable element. Uses ACTION_SCROLL_* when possible, otherwise a swipe gesture.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `direction` | `up` / `down` / `left` / `right` | yes |  |
| `element_id` | integer |  | Element id from the most recent get_ui_tree / find_ui_elements call |
| `text` | string |  | Exact visible text. ≤500 chars |
| `text_contains` | string |  | Case-insensitive substring of visible text. ≤500 chars |
| `resource_id` | string |  | View resource id, e.g. com.android.chrome:id/url_bar. ≤300 chars |
| `content_desc` | string |  | Substring of the accessibility content description. ≤500 chars |
| `class_name` | string |  | Substring of the view class name, e.g. EditText. ≤200 chars |
| `index` | integer |  | Pick the Nth match (default 0). min 0, max 200 |
| `amount` | number |  | Fraction of the screen for gesture scrolls (default 0.6). min 0.1, max 1 |

### type_text

*Type text* · category **normal**

Set text on an editable element (ACTION_SET_TEXT). Without a selector uses the focused input. Password fields require confirmation. Target with element_id / text_contains / resource_id / content_desc / class_name.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `text` | string | yes | Text to enter. ≤10000 chars |
| `element_id` | integer |  | Element id from the most recent get_ui_tree / find_ui_elements call |
| `text_contains` | string |  | Case-insensitive substring of visible text. ≤500 chars |
| `resource_id` | string |  | View resource id, e.g. com.android.chrome:id/url_bar. ≤300 chars |
| `content_desc` | string |  | Substring of the accessibility content description. ≤500 chars |
| `class_name` | string |  | Substring of the view class name, e.g. EditText. ≤200 chars |
| `index` | integer |  | Pick the Nth match (default 0). min 0, max 200 |
| `append` | boolean |  |  |
| `submit` | boolean |  | Press IME action (Enter/Search) after typing; Android 11+ |

### press_back

*Back* · category **normal**

Global BACK action.

No arguments.

### press_home

*Home* · category **normal**

Global HOME action.

No arguments.

### wait_for_element

*Wait for element* · category **read**

Poll until an element matching the selector appears (or disappears with gone=true). Identify the element with element_id or with any combination of text / text_contains / resource_id / content_desc / class_name.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `element_id` | integer |  | Element id from the most recent get_ui_tree / find_ui_elements call |
| `text` | string |  | Exact visible text. ≤500 chars |
| `text_contains` | string |  | Case-insensitive substring of visible text. ≤500 chars |
| `resource_id` | string |  | View resource id, e.g. com.android.chrome:id/url_bar. ≤300 chars |
| `content_desc` | string |  | Substring of the accessibility content description. ≤500 chars |
| `class_name` | string |  | Substring of the view class name, e.g. EditText. ≤200 chars |
| `index` | integer |  | Pick the Nth match (default 0). min 0, max 200 |
| `gone` | boolean |  |  |
| `timeout_ms` | integer |  | min 100, max 60000 |

### execute_ui_sequence

*Run UI sequence* · category **normal**

Run up to 30 steps on the device without a model round-trip per step. Each step is {"tool": <one of launch_app, tap_element, tap_coordinates, long_press, swipe, scroll, type_text, press_back, press_home, wait_for_element, sleep, find_ui_elements, get_active_window>, "args": {...}}. sleep takes {"ms": n}. Selectors are re-resolved on every step. Each step is still subject to the phone's permission policy. Returns a per-step trace.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `steps` | array | yes | ≤30 items |
| `continue_on_error` | boolean |  |  |

## Embedded browser

### browser_open

*Open embedded browser* · category **normal**

Open DroidPilot's own WebView browser on screen (optionally at a URL). This is the only browser whose DOM, console, network and JavaScript Claude can inspect; Chrome and other apps are not inspectable.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `url` | string |  | ≤4000 chars |
| `new_tab` | boolean |  |  |

### browser_navigate

*Navigate* · category **normal**

Load a URL in the active embedded-browser tab and wait for onPageFinished. Clears that tab's console and network buffers.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `url` | string | yes | ≤4000 chars |
| `timeout_ms` | integer |  | min 1000, max 60000 |

### browser_go_back

*Back* · category **normal**

History back in the active tab.

No arguments.

### browser_reload

*Reload* · category **normal**

Reload the active tab and wait for load.

No arguments.

### browser_get_info

*Page info* · category **read**

URL, title, load progress, tabs, user agent, JavaScript/Eruda state of the embedded browser.

No arguments.

### browser_get_dom

*DOM outline* · category **read**

Compact DOM outline (tag#id.class, key attributes, short text) of the page or a subtree.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `selector` | string |  | ≤500 chars |
| `max_depth` | integer |  | min 1, max 40 |
| `max_nodes` | integer |  | min 10, max 5000 |

### browser_get_html

*HTML* · category **read**

outerHTML of the document or of the first element matching a CSS selector (truncated to max_chars).

| Argument | Type | Required | Notes |
|---|---|---|---|
| `selector` | string |  | ≤500 chars |
| `max_chars` | integer |  | min 100, max 500000 |

### browser_query_selector

*Query selector* · category **read**

querySelectorAll: returns tag, id, classes, text, value, visibility and bounding rect for each match.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `selector` | string | yes | ≤500 chars |
| `limit` | integer |  | min 1, max 200 |

### browser_click

*Click element* · category **normal**

Scroll an element into view and dispatch a click via JavaScript.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `selector` | string | yes | ≤500 chars |
| `index` | integer |  | min 0 |

### browser_type

*Type into element* · category **normal**

Set the value of an input/textarea/contenteditable and fire input/change events.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `selector` | string | yes | ≤500 chars |
| `text` | string | yes | ≤20000 chars |
| `clear` | boolean |  |  |
| `submit` | boolean |  |  |

### browser_eval

*Evaluate JavaScript* · category **normal**

Run JavaScript in the active embedded-browser page and return the JSON-serialised result. Promises are awaited. Write an expression or use `return` inside a function body (set as_function=true). Only affects DroidPilot's WebView.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `script` | string | yes | ≤100000 chars |
| `as_function` | boolean |  |  |
| `timeout_ms` | integer |  | min 100, max 60000 |

### browser_console

*Console messages* · category **read**

Captured console messages (WebChromeClient.onConsoleMessage) plus uncaught errors and unhandled rejections for the active tab.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `level` | `all` / `error` / `warning` / `log` / `info` / `debug` |  |  |
| `since_ms` | integer |  |  |
| `limit` | integer |  | min 1, max 1000 |
| `clear` | boolean |  |  |

### browser_network_requests

*Network requests* · category **read**

Requests observed for the active tab, merged from three sources: native shouldInterceptRequest (every resource URL/method/headers, no status), a fetch/XHR hook (status, timing, sizes) and the Performance Resource Timing API. Not equivalent to Chrome DevTools: no bodies for subresources, no WebSocket frames, service-worker traffic may be missing.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `filter` | string |  | ≤300 chars |
| `failed_only` | boolean |  |  |
| `limit` | integer |  | min 1, max 1000 |
| `clear` | boolean |  |  |

### browser_screenshot

*Browser screenshot* · category **read**

Render the embedded WebView to an image (visible viewport, or full page height up to 8000px). Does not need screen-capture permission.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `full_page` | boolean |  |  |
| `max_dimension` | integer |  | min 320, max 2560 |
| `format` | `jpeg` / `png` |  |  |

### browser_clear_data

*Clear browser data* · category **sensitive**

Clear cookies, cache, web storage and history of the embedded browser. Requires confirmation on the phone.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `cookies` | boolean |  |  |
| `cache` | boolean |  |  |
| `storage` | boolean |  |  |
| `history` | boolean |  |  |

## Eruda

### eruda_status

*Eruda status* · category **read**

Whether the bundled Eruda (upstream liriliri/eruda) is injected in the active tab, its version and visible tool panels.

No arguments.

### eruda_open_console

*Show Eruda console* · category **normal**

Inject Eruda if needed and open its Console panel on the phone screen (eruda.show("console")). Useful when the user is watching.

No arguments.

### eruda_inspect_dom

*Eruda: select element* · category **normal**

Select an element in Eruda's Elements panel (eruda.get("elements").select(el)) and return its outline. Opens the panel on the phone.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `selector` | string | yes | ≤500 chars |

### eruda_inspect_styles

*Computed styles* · category **read**

Computed CSS (getComputedStyle) for the first match of a selector, optionally limited to listed properties, plus matched inline style. Also highlights it in Eruda's Elements panel if open.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `selector` | string | yes | ≤500 chars |
| `properties` | array |  | ≤100 items |

### eruda_inspect_network

*Eruda network log* · category **read**

Requests recorded by Eruda's Network panel (eruda.get("network").requests()): XHR/fetch with status, method, type, size, time, headers. Only requests made after Eruda was injected.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `limit` | integer |  | min 1, max 500 |

### eruda_execute_javascript

*Eruda: run JS in console* · category **normal**

Execute JavaScript through Eruda's console so the command and its output also appear in the on-screen Eruda console; returns the result.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `script` | string | yes | ≤100000 chars |

## Screen

### request_screen_capture_permission

*Request MediaProjection* · category **normal**

Show Android's screen-capture consent dialog on the phone (MediaProjection). The user must tap Start; the result is returned. Only needed if accessibility screenshots are unavailable or blocked.

No arguments.

### capture_screen

*Capture screen* · category **read**

Screenshot of the whole display. Uses AccessibilityService.takeScreenshot (Android 11+) or an active MediaProjection session. Secure (FLAG_SECURE) windows render black or fail. Requires "Allow screen capture" in DroidPilot.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `max_dimension` | integer |  | Longest side in px (default 1280). min 320, max 3200 |
| `format` | `jpeg` / `png` |  |  |
| `quality` | integer |  | min 30, max 100 |

### get_screen_dimensions

*Screen dimensions* · category **read**

Physical display size in pixels, density, rotation and insets.

No arguments.

## Files (Storage Access Framework)

### list_accessible_files

*List files* · category **read**

List files in directories the user explicitly authorised in DroidPilot (Storage Access Framework). Paths look like "<root>/sub/dir".

| Argument | Type | Required | Notes |
|---|---|---|---|
| `path` | string |  | Omit to list authorised roots. ≤1000 chars |
| `recursive` | boolean |  |  |
| `limit` | integer |  | min 1, max 2000 |

### read_file

*Read file* · category **read**

Read a text file (or base64 for binary) from an authorised directory.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `path` | string | yes | ≤1000 chars |
| `max_bytes` | integer |  | min 1, max 2000000 |
| `encoding` | `utf8` / `base64` |  |  |

### create_file

*Create file* · category **normal**

Create a new file in an authorised directory. Fails if it already exists.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `path` | string | yes | ≤1000 chars |
| `content` | string | yes | ≤2000000 chars |
| `encoding` | `utf8` / `base64` |  |  |
| `mime_type` | string |  | ≤100 chars |

### write_file

*Overwrite file* · category **sensitive**

Overwrite an existing file in an authorised directory. Requires confirmation on the phone.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `path` | string | yes | ≤1000 chars |
| `content` | string | yes | ≤2000000 chars |
| `encoding` | `utf8` / `base64` |  |  |

### delete_file

*Delete file* · category **destructive**

Delete a file in an authorised directory. Requires confirmation on the phone with the consequence shown.

| Argument | Type | Required | Notes |
|---|---|---|---|
| `path` | string | yes | ≤1000 chars |
| `reason` | string |  | Shown to the user in the confirmation prompt. ≤300 chars |
