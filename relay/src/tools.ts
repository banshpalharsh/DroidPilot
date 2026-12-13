import { z } from 'zod';

/**
 * Tool catalog. The relay owns the MCP schemas; the phone owns execution and policy.
 * Categories (enforced on the device, mirrored here for annotations and audit):
 *   read        - observes state; runs when the category is allowed
 *   normal      - interacts; runs according to configured policy
 *   sensitive   - needs explicit on-device confirmation by default
 *   destructive - needs confirmation plus a stated consequence
 * The device can escalate a call (e.g. tapping a "Send"/"Pay" button) but never downgrade it.
 */
export type Category = 'read' | 'normal' | 'sensitive' | 'destructive';

export interface ToolDef {
  name: string;
  title: string;
  category: Category;
  description: string;
  shape: z.ZodRawShape;
  /** Extra time budget beyond the default (e.g. waits, confirmations). */
  timeoutMs?: (args: Record<string, unknown>) => number;
  /** Handled by the relay without contacting the device. */
  local?: boolean;
}

const selector = {
  element_id: z.number().int().optional().describe('Element id from the most recent get_ui_tree / find_ui_elements call'),
  text: z.string().max(500).optional().describe('Exact visible text'),
  text_contains: z.string().max(500).optional().describe('Case-insensitive substring of visible text'),
  resource_id: z.string().max(300).optional().describe('View resource id, e.g. com.android.chrome:id/url_bar'),
  content_desc: z.string().max(500).optional().describe('Substring of the accessibility content description'),
  class_name: z.string().max(200).optional().describe('Substring of the view class name, e.g. EditText'),
  index: z.number().int().min(0).max(200).optional().describe('Pick the Nth match (default 0)'),
};

const { text: _ignoredText, ...selectorNoText } = selector;

const selectorHelp = 'Identify the element with element_id or with any combination of text / text_contains / resource_id / content_desc / class_name.';
const waitMs = (key: string, def: number) => (a: Record<string, unknown>) => Number(a[key] ?? def) + 5_000;

export const TOOLS: ToolDef[] = [
  // ---------------- device ----------------
  { name: 'device_status', title: 'Device status', category: 'read', local: true,
    description: 'Report whether the paired phone is connected to the relay right now, when it was last seen, app version and in-flight requests. Call this first if other tools fail.',
    shape: {} },
  { name: 'device_info', title: 'Device info', category: 'read',
    description: 'Model, manufacturer, Android version/SDK, screen size and density, battery, DroidPilot permissions (accessibility, screen capture, notifications) and current policy settings.',
    shape: {} },
  { name: 'list_installed_apps', title: 'List installed apps', category: 'read',
    description: 'List launchable installed apps (package name + label). Android package visibility rules apply.',
    shape: { filter: z.string().max(100).optional().describe('Case-insensitive substring of label or package'), include_system: z.boolean().optional() } },
  { name: 'launch_app', title: 'Launch app', category: 'normal',
    description: 'Bring an installed app to the foreground by package name using its launcher intent.',
    shape: { package_name: z.string().min(1).max(200) } },
  { name: 'open_url', title: 'Open URL externally', category: 'normal',
    description: 'Open an http(s) URL with ACTION_VIEW in another app (default browser, or package_name e.g. com.android.chrome). For DOM/console/network inspection use browser_open instead: external browsers cannot be inspected.',
    shape: { url: z.string().url().max(4000), package_name: z.string().max(200).optional() } },
  { name: 'get_active_window', title: 'Active window', category: 'read',
    description: 'Foreground package, activity/window title and window list. Cheap; use before deciding what to inspect.',
    shape: {} },
  { name: 'get_screen_snapshot', title: 'Screen snapshot', category: 'read',
    description: 'One-shot overview: active window, a compact list of interactive elements with ids, and (if screen capture is allowed in DroidPilot) a downscaled screenshot. Best first call when working on an unfamiliar screen.',
    shape: { include_screenshot: z.boolean().optional().describe('Default true'), max_elements: z.number().int().min(1).max(300).optional() } },

  // ---------------- UI automation ----------------
  { name: 'get_ui_tree', title: 'UI tree', category: 'read',
    description: 'Accessibility hierarchy of the visible windows. Elements get numeric ids usable by tap_element etc. until the next tree/find call. Apps that draw their own UI (games, some Flutter/Compose canvases) or FLAG_SECURE screens may expose little or nothing.',
    shape: { max_depth: z.number().int().min(1).max(60).optional(), interactive_only: z.boolean().optional(), all_windows: z.boolean().optional().describe('Include system UI and IME windows (default true)'), format: z.enum(['text', 'json']).optional() } },
  { name: 'find_ui_elements', title: 'Find UI elements', category: 'read',
    description: `Search the accessibility tree and return matching elements with ids and bounds. ${selectorHelp}`,
    shape: { ...selector, clickable: z.boolean().optional(), editable: z.boolean().optional(), scrollable: z.boolean().optional(), limit: z.number().int().min(1).max(200).optional() } },
  { name: 'tap_element', title: 'Tap element', category: 'normal',
    description: `Tap an element (ACTION_CLICK, falls back to a gesture at its centre). ${selectorHelp} Buttons labelled send/pay/buy/delete/install/confirm etc. require confirmation on the phone.`,
    shape: selector },
  { name: 'tap_coordinates', title: 'Tap coordinates', category: 'normal',
    description: 'Tap absolute screen pixel coordinates. Fallback for UIs without accessible elements.',
    shape: { x: z.number().int().min(0), y: z.number().int().min(0) } },
  { name: 'long_press', title: 'Long press', category: 'normal',
    description: `Long-press an element or coordinates. ${selectorHelp} Or pass x and y.`,
    shape: { ...selector, x: z.number().int().optional(), y: z.number().int().optional(), duration_ms: z.number().int().min(300).max(5000).optional() } },
  { name: 'swipe', title: 'Swipe', category: 'normal',
    description: 'Straight-line swipe gesture between two points.',
    shape: { x1: z.number().int(), y1: z.number().int(), x2: z.number().int(), y2: z.number().int(), duration_ms: z.number().int().min(50).max(5000).optional() } },
  { name: 'scroll', title: 'Scroll', category: 'normal',
    description: 'Scroll the screen or a scrollable element. Uses ACTION_SCROLL_* when possible, otherwise a swipe gesture.',
    shape: { direction: z.enum(['up', 'down', 'left', 'right']), ...selector, amount: z.number().min(0.1).max(1).optional().describe('Fraction of the screen for gesture scrolls (default 0.6)') } },
  { name: 'type_text', title: 'Type text', category: 'normal',
    description: `Set text on an editable element (ACTION_SET_TEXT). Without a selector uses the focused input. Password fields require confirmation. Target with element_id / text_contains / resource_id / content_desc / class_name.`,
    shape: { text: z.string().max(10_000).describe('Text to enter'), ...selectorNoText, append: z.boolean().optional(), submit: z.boolean().optional().describe('Press IME action (Enter/Search) after typing; Android 11+') } },
  { name: 'press_back', title: 'Back', category: 'normal', description: 'Global BACK action.', shape: {} },
  { name: 'press_home', title: 'Home', category: 'normal', description: 'Global HOME action.', shape: {} },
  { name: 'wait_for_element', title: 'Wait for element', category: 'read',
    description: `Poll until an element matching the selector appears (or disappears with gone=true). ${selectorHelp}`,
    shape: { ...selector, gone: z.boolean().optional(), timeout_ms: z.number().int().min(100).max(60_000).optional() },
    timeoutMs: waitMs('timeout_ms', 10_000) },
  { name: 'execute_ui_sequence', title: 'Run UI sequence', category: 'normal',
    description: 'Run up to 30 steps on the device without a model round-trip per step. Each step is {"tool": <one of launch_app, tap_element, tap_coordinates, long_press, swipe, scroll, type_text, press_back, press_home, wait_for_element, sleep, find_ui_elements, get_active_window>, "args": {...}}. sleep takes {"ms": n}. Selectors are re-resolved on every step. Each step is still subject to the phone\'s permission policy. Returns a per-step trace.',
    shape: {
      steps: z.array(z.object({ tool: z.string(), args: z.record(z.string(), z.unknown()).optional() })).min(1).max(30),
      continue_on_error: z.boolean().optional(),
    },
    timeoutMs: () => 120_000 },

  // ---------------- embedded browser ----------------
  { name: 'browser_open', title: 'Open embedded browser', category: 'normal',
    description: 'Open DroidPilot\'s own WebView browser on screen (optionally at a URL). This is the only browser whose DOM, console, network and JavaScript Claude can inspect; Chrome and other apps are not inspectable.',
    shape: { url: z.string().max(4000).optional(), new_tab: z.boolean().optional() }, timeoutMs: () => 45_000 },
  { name: 'browser_navigate', title: 'Navigate', category: 'normal',
    description: 'Load a URL in the active embedded-browser tab and wait for onPageFinished. Clears that tab\'s console and network buffers.',
    shape: { url: z.string().max(4000), timeout_ms: z.number().int().min(1000).max(60_000).optional() }, timeoutMs: waitMs('timeout_ms', 30_000) },
  { name: 'browser_go_back', title: 'Back', category: 'normal', description: 'History back in the active tab.', shape: {} },
  { name: 'browser_reload', title: 'Reload', category: 'normal', description: 'Reload the active tab and wait for load.', shape: {}, timeoutMs: () => 35_000 },
  { name: 'browser_get_info', title: 'Page info', category: 'read',
    description: 'URL, title, load progress, tabs, user agent, JavaScript/Eruda state of the embedded browser.', shape: {} },
  { name: 'browser_get_dom', title: 'DOM outline', category: 'read',
    description: 'Compact DOM outline (tag#id.class, key attributes, short text) of the page or a subtree.',
    shape: { selector: z.string().max(500).optional(), max_depth: z.number().int().min(1).max(40).optional(), max_nodes: z.number().int().min(10).max(5000).optional() } },
  { name: 'browser_get_html', title: 'HTML', category: 'read',
    description: 'outerHTML of the document or of the first element matching a CSS selector (truncated to max_chars).',
    shape: { selector: z.string().max(500).optional(), max_chars: z.number().int().min(100).max(500_000).optional() } },
  { name: 'browser_query_selector', title: 'Query selector', category: 'read',
    description: 'querySelectorAll: returns tag, id, classes, text, value, visibility and bounding rect for each match.',
    shape: { selector: z.string().min(1).max(500), limit: z.number().int().min(1).max(200).optional() } },
  { name: 'browser_click', title: 'Click element', category: 'normal',
    description: 'Scroll an element into view and dispatch a click via JavaScript.',
    shape: { selector: z.string().min(1).max(500), index: z.number().int().min(0).optional() } },
  { name: 'browser_type', title: 'Type into element', category: 'normal',
    description: 'Set the value of an input/textarea/contenteditable and fire input/change events.',
    shape: { selector: z.string().min(1).max(500), text: z.string().max(20_000), clear: z.boolean().optional(), submit: z.boolean().optional() } },
  { name: 'browser_eval', title: 'Evaluate JavaScript', category: 'normal',
    description: 'Run JavaScript in the active embedded-browser page and return the JSON-serialised result. Promises are awaited. Write an expression or use `return` inside a function body (set as_function=true). Only affects DroidPilot\'s WebView.',
    shape: { script: z.string().min(1).max(100_000), as_function: z.boolean().optional(), timeout_ms: z.number().int().min(100).max(60_000).optional() },
    timeoutMs: waitMs('timeout_ms', 15_000) },
  { name: 'browser_console', title: 'Console messages', category: 'read',
    description: 'Captured console messages (WebChromeClient.onConsoleMessage) plus uncaught errors and unhandled rejections for the active tab.',
    shape: { level: z.enum(['all', 'error', 'warning', 'log', 'info', 'debug']).optional(), since_ms: z.number().int().optional(), limit: z.number().int().min(1).max(1000).optional(), clear: z.boolean().optional() } },
  { name: 'browser_network_requests', title: 'Network requests', category: 'read',
    description: 'Requests observed for the active tab, merged from three sources: native shouldInterceptRequest (every resource URL/method/headers, no status), a fetch/XHR hook (status, timing, sizes) and the Performance Resource Timing API. Not equivalent to Chrome DevTools: no bodies for subresources, no WebSocket frames, service-worker traffic may be missing.',
    shape: { filter: z.string().max(300).optional(), failed_only: z.boolean().optional(), limit: z.number().int().min(1).max(1000).optional(), clear: z.boolean().optional() } },
  { name: 'browser_screenshot', title: 'Browser screenshot', category: 'read',
    description: 'Render the embedded WebView to an image (visible viewport, or full page height up to 8000px). Does not need screen-capture permission.',
    shape: { full_page: z.boolean().optional(), max_dimension: z.number().int().min(320).max(2560).optional(), format: z.enum(['jpeg', 'png']).optional() } },
  { name: 'browser_clear_data', title: 'Clear browser data', category: 'sensitive',
    description: 'Clear cookies, cache, web storage and history of the embedded browser. Requires confirmation on the phone.',
    shape: { cookies: z.boolean().optional(), cache: z.boolean().optional(), storage: z.boolean().optional(), history: z.boolean().optional() } },

  // ---------------- Eruda ----------------
  { name: 'eruda_status', title: 'Eruda status', category: 'read',
    description: 'Whether the bundled Eruda (upstream liriliri/eruda) is injected in the active tab, its version and visible tool panels.', shape: {} },
  { name: 'eruda_open_console', title: 'Show Eruda console', category: 'normal',
    description: 'Inject Eruda if needed and open its Console panel on the phone screen (eruda.show("console")). Useful when the user is watching.', shape: {} },
  { name: 'eruda_inspect_dom', title: 'Eruda: select element', category: 'normal',
    description: 'Select an element in Eruda\'s Elements panel (eruda.get("elements").select(el)) and return its outline. Opens the panel on the phone.',
    shape: { selector: z.string().min(1).max(500) } },
  { name: 'eruda_inspect_styles', title: 'Computed styles', category: 'read',
    description: 'Computed CSS (getComputedStyle) for the first match of a selector, optionally limited to listed properties, plus matched inline style. Also highlights it in Eruda\'s Elements panel if open.',
    shape: { selector: z.string().min(1).max(500), properties: z.array(z.string().max(80)).max(100).optional() } },
  { name: 'eruda_inspect_network', title: 'Eruda network log', category: 'read',
    description: 'Requests recorded by Eruda\'s Network panel (eruda.get("network").requests()): XHR/fetch with status, method, type, size, time, headers. Only requests made after Eruda was injected.',
    shape: { limit: z.number().int().min(1).max(500).optional() } },
  { name: 'eruda_execute_javascript', title: 'Eruda: run JS in console', category: 'normal',
    description: 'Execute JavaScript through Eruda\'s console so the command and its output also appear in the on-screen Eruda console; returns the result.',
    shape: { script: z.string().min(1).max(100_000) } },

  // ---------------- screen ----------------
  { name: 'request_screen_capture_permission', title: 'Request MediaProjection', category: 'normal',
    description: 'Show Android\'s screen-capture consent dialog on the phone (MediaProjection). The user must tap Start; the result is returned. Only needed if accessibility screenshots are unavailable or blocked.',
    shape: {}, timeoutMs: () => 70_000 },
  { name: 'capture_screen', title: 'Capture screen', category: 'read',
    description: 'Screenshot of the whole display. Uses AccessibilityService.takeScreenshot (Android 11+) or an active MediaProjection session. Secure (FLAG_SECURE) windows render black or fail. Requires "Allow screen capture" in DroidPilot.',
    shape: { max_dimension: z.number().int().min(320).max(3200).optional().describe('Longest side in px (default 1280)'), format: z.enum(['jpeg', 'png']).optional(), quality: z.number().int().min(30).max(100).optional() } },
  { name: 'get_screen_dimensions', title: 'Screen dimensions', category: 'read',
    description: 'Physical display size in pixels, density, rotation and insets.', shape: {} },

  // ---------------- files ----------------
  { name: 'list_accessible_files', title: 'List files', category: 'read',
    description: 'List files in directories the user explicitly authorised in DroidPilot (Storage Access Framework). Paths look like "<root>/sub/dir".',
    shape: { path: z.string().max(1000).optional().describe('Omit to list authorised roots'), recursive: z.boolean().optional(), limit: z.number().int().min(1).max(2000).optional() } },
  { name: 'read_file', title: 'Read file', category: 'read',
    description: 'Read a text file (or base64 for binary) from an authorised directory.',
    shape: { path: z.string().min(1).max(1000), max_bytes: z.number().int().min(1).max(2_000_000).optional(), encoding: z.enum(['utf8', 'base64']).optional() } },
  { name: 'create_file', title: 'Create file', category: 'normal',
    description: 'Create a new file in an authorised directory. Fails if it already exists.',
    shape: { path: z.string().min(1).max(1000), content: z.string().max(2_000_000), encoding: z.enum(['utf8', 'base64']).optional(), mime_type: z.string().max(100).optional() } },
  { name: 'write_file', title: 'Overwrite file', category: 'sensitive',
    description: 'Overwrite an existing file in an authorised directory. Requires confirmation on the phone.',
    shape: { path: z.string().min(1).max(1000), content: z.string().max(2_000_000), encoding: z.enum(['utf8', 'base64']).optional() },
    timeoutMs: () => 95_000 },
  { name: 'delete_file', title: 'Delete file', category: 'destructive',
    description: 'Delete a file in an authorised directory. Requires confirmation on the phone with the consequence shown.',
    shape: { path: z.string().min(1).max(1000), reason: z.string().max(300).optional().describe('Shown to the user in the confirmation prompt') },
    timeoutMs: () => 95_000 },
];

export const TOOL_MAP = new Map(TOOLS.map(t => [t.name, t]));
