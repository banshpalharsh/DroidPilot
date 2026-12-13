package dev.droidpilot.a11y

import dev.droidpilot.core.sys
import android.accessibilityservice.AccessibilityService
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.WindowManager
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.agent.Category
import dev.droidpilot.agent.PolicyRules
import dev.droidpilot.agent.ToolCatalog
import dev.droidpilot.agent.ToolException
import dev.droidpilot.agent.ToolExecutor
import dev.droidpilot.agent.ToolHandler
import dev.droidpilot.agent.ToolResult
import dev.droidpilot.agent.bool
import dev.droidpilot.agent.dbl
import dev.droidpilot.agent.int
import dev.droidpilot.agent.long
import dev.droidpilot.agent.str
import dev.droidpilot.capture.ScreenCapture
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

class UiTools(private val app: DroidPilotApp, private val executor: ToolExecutor) {

    private fun svc(): PilotAccessibilityService = PilotAccessibilityService.instance
        ?: throw ToolException("accessibility_disabled",
            "DroidPilot's accessibility service is off. Ask the owner to enable it: Settings → Accessibility → Installed apps → DroidPilot automation.")

    val handlers: Map<String, ToolHandler> = buildMap<String, ToolHandler> {
        put("get_active_window", { _: JSONObject -> activeWindow() })
        put("get_ui_tree", ::getUiTree)
        put("find_ui_elements", ::findElements)
        put("tap_element", ::tapElement)
        put("tap_coordinates", ::tapCoordinates)
        put("long_press", ::longPress)
        put("swipe", ::swipe)
        put("scroll", ::scroll)
        put("type_text", ::typeText)
        put("press_back", { _: JSONObject -> global(AccessibilityService.GLOBAL_ACTION_BACK, "back") })
        put("press_home", { _: JSONObject -> global(AccessibilityService.GLOBAL_ACTION_HOME, "home") })
        put("wait_for_element", ::waitForElement)
        put("execute_ui_sequence", ::sequence)
        put("get_screen_snapshot", ::screenSnapshot)
    }

    // ---------------- selectors ----------------

    private fun selector(a: JSONObject) = Selector(
        elementId = a.int("element_id"), text = a.str("text"), textContains = a.str("text_contains"),
        resourceId = a.str("resource_id"), contentDesc = a.str("content_desc"), className = a.str("class_name"),
        index = a.int("index") ?: 0, clickable = a.bool("clickable"), editable = a.bool("editable"), scrollable = a.bool("scrollable"),
    )

    /** Resolves to a live node. element_id uses the registry from the last snapshot; other selectors re-snapshot. */
    private fun resolve(sel: Selector): Pair<AccessibilityNodeInfo, NodeData> {
        val s = svc()
        if (sel.elementId != null && sel.copy(elementId = null).isEmpty) {
            val node = UiTree.node(sel.elementId)
                ?: throw ToolException("stale_element", "Element ${sel.elementId} no longer exists. Call find_ui_elements or get_ui_tree again.")
            return node to toData(node, sel.elementId)
        }
        val snap = UiTree.snapshot(s)
        val matches = snap.nodes.filter { sel.matches(it) }
        val hit = matches.getOrNull(sel.index)
            ?: throw ToolException("element_not_found", "No element matches ${sel.describe()} (found ${matches.size}). The app may not expose this element to accessibility.")
        val node = UiTree.node(hit.id) ?: throw ToolException("stale_element", "Element disappeared while resolving")
        return node to hit
    }

    private fun toData(n: AccessibilityNodeInfo, id: Int): NodeData {
        val r = Rect().also { n.getBoundsInScreen(it) }
        return NodeData(id, 0, 0, n.className?.toString(), n.text?.toString(), n.contentDescription?.toString(), n.viewIdResourceName,
            n.packageName?.toString(), r.left, r.top, r.right, r.bottom, n.isClickable, n.isLongClickable, n.isEditable, n.isScrollable,
            n.isFocused, n.isCheckable, n.isChecked, n.isEnabled, n.isPassword, n.isSelected, n.hintText?.toString())
    }

    // ---------------- own-UI protection ----------------

    private val ownPackage get() = app.packageName

    private fun ownUiAllowed(): Boolean {
        // The embedded browser may be driven by gestures; approval, settings and dashboard screens never.
        val fg = PilotAccessibilityService.foreground.value
        return fg.packageName == ownPackage && fg.className?.endsWith(".BrowserActivity") == true && app.confirmations.pending.value.isEmpty()
    }

    private fun assertNotOwnNode(pkg: String?) {
        if (pkg == ownPackage && !ownUiAllowed())
            throw ToolException("own_ui_blocked", "Remote commands cannot operate DroidPilot's own screens (approvals, permissions, settings).")
    }

    private fun assertNotOwnPoint(x: Int, y: Int) {
        val s = svc()
        val windows = runCatching { s.windows }.getOrNull().orEmpty().sortedByDescending { it.layer }
        for (w in windows) {
            val r = Rect().also { w.getBoundsInScreen(it) }
            if (!r.contains(x, y)) continue
            assertNotOwnNode(w.root?.packageName?.toString())
            return // top-most window under the point decides
        }
    }

    /** Device-side escalation: returns (category, human reason) when an action looks sensitive. */
    fun escalate(tool: String, args: JSONObject): Pair<Category, String>? {
        if (PilotAccessibilityService.instance == null) return null
        return runCatching {
            when (tool) {
                "tap_element", "long_press", "type_text" -> {
                    val sel = selector(args)
                    if (sel.isEmpty && tool == "type_text") {
                        val f = svc().findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@runCatching null
                        return@runCatching classifyNode(tool, f.packageName?.toString(), f.text?.toString(), f.contentDescription?.toString(), f.isPassword)
                    }
                    if (sel.isEmpty) return@runCatching fgPackageEscalation()
                    val (_, d) = resolve(sel)
                    classifyNode(tool, d.packageName, d.text, d.desc, d.password)
                }
                "tap_coordinates", "swipe", "scroll" -> fgPackageEscalation()
                else -> null
            }
        }.getOrNull()
    }

    private fun classifyNode(tool: String, pkg: String?, text: String?, desc: String?, password: Boolean): Pair<Category, String>? = when {
        tool == "type_text" && password -> Category.SENSITIVE to "Typing into a password field"
        tool != "type_text" && PolicyRules.isSensitiveLabel(text, desc) -> Category.SENSITIVE to "Element labelled \"${(text ?: desc).orEmpty().take(60)}\""
        PolicyRules.isSensitivePackage(pkg) -> Category.SENSITIVE to "Interaction inside $pkg"
        else -> null
    }

    private fun fgPackageEscalation(): Pair<Category, String>? {
        val pkg = svc().rootInActiveWindow?.packageName?.toString() ?: PilotAccessibilityService.foreground.value.packageName
        return if (PolicyRules.isSensitivePackage(pkg)) Category.SENSITIVE to "Gesture inside $pkg" else null
    }

    // ---------------- handlers ----------------

    private fun activeWindow(): ToolResult {
        val s = svc()
        val fg = PilotAccessibilityService.foreground.value
        val root = s.rootInActiveWindow
        val windows = runCatching { s.windows }.getOrNull().orEmpty().sortedByDescending { it.layer }.map { w ->
            val r = Rect().also { w.getBoundsInScreen(it) }
            mapOf("type" to UiTree.windowType(w.type), "package" to w.root?.packageName?.toString(), "title" to w.title?.toString(),
                "active" to w.isActive, "focused" to w.isFocused, "layer" to w.layer, "bounds" to listOf(r.left, r.top, r.right, r.bottom))
        }
        return ToolResult.json(mapOf(
            "package" to (root?.packageName?.toString() ?: fg.packageName),
            "activity" to fg.className,
            "window_title" to windows.firstOrNull { it["active"] == true }?.get("title"),
            "windows" to windows,
        ))
    }

    private suspend fun getUiTree(a: JSONObject): ToolResult {
        val snap = UiTree.snapshot(svc(), allWindows = a.bool("all_windows") ?: true, maxDepth = a.int("max_depth") ?: 40)
        if (snap.nodes.none { !it.isWindow }) {
            return ToolResult.json(mapOf("nodes" to 0, "note" to "No accessible nodes. The screen may be locked, secure, or drawn without accessibility (games, canvases). Try capture_screen + tap_coordinates."))
        }
        return if (a.str("format") == "json") {
            val nodes = snap.nodes.filter { !it.isWindow && (a.bool("interactive_only") != true || it.interactive) }.map { it.toMap() }
            ToolResult.json(mapOf("generation" to UiTree.generation, "truncated" to snap.truncated, "nodes" to nodes))
        } else {
            ToolResult.text("generation ${UiTree.generation} · ${snap.nodes.size} nodes · format: [id] Class \"text\" (centerX,centerY WxH) flags\n" +
                UiTree.render(snap, a.bool("interactive_only") == true))
        }
    }

    private suspend fun findElements(a: JSONObject): ToolResult {
        val sel = selector(a)
        val snap = UiTree.snapshot(svc())
        val limit = a.int("limit") ?: 50
        val matches = snap.nodes.filter { if (sel.isEmpty) it.interactive else sel.matches(it) }
        return ToolResult.json(mapOf("count" to matches.size, "elements" to matches.take(limit).map { it.toMap() }))
    }

    private suspend fun tapElement(a: JSONObject): ToolResult {
        val (node, d) = resolve(selector(a))
        assertNotOwnNode(d.packageName)
        // Prefer the node or its nearest clickable ancestor; fall back to a gesture at the centre.
        var target: AccessibilityNodeInfo? = node
        var hops = 0
        while (target != null && !target.isClickable && hops < 5) { target = target.parent; hops++ }
        if (target != null && target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return ToolResult.ok(mapOf("method" to "action_click", "element" to d.toMap()))
        }
        if (d.width <= 0 || d.height <= 0) throw ToolException("not_visible", "Element has no on-screen bounds")
        val ok = tap(d.centerX, d.centerY, 60)
        if (!ok) throw ToolException("gesture_failed", "Tap gesture was cancelled by the system")
        return ToolResult.ok(mapOf("method" to "gesture", "x" to d.centerX, "y" to d.centerY, "element" to d.toMap()))
    }

    private suspend fun tapCoordinates(a: JSONObject): ToolResult {
        val x = a.int("x") ?: throw ToolException("invalid_argument", "x required")
        val y = a.int("y") ?: throw ToolException("invalid_argument", "y required")
        assertNotOwnPoint(x, y)
        if (!tap(x, y, 60)) throw ToolException("gesture_failed", "Tap gesture was cancelled")
        return ToolResult.ok(mapOf("x" to x, "y" to y))
    }

    private suspend fun longPress(a: JSONObject): ToolResult {
        val dur = (a.long("duration_ms") ?: 700L)
        val sel = selector(a)
        if (sel.isEmpty) {
            val x = a.int("x") ?: throw ToolException("invalid_argument", "Provide a selector or x/y")
            val y = a.int("y") ?: throw ToolException("invalid_argument", "Provide a selector or x/y")
            assertNotOwnPoint(x, y)
            if (!tap(x, y, dur)) throw ToolException("gesture_failed", "Long-press cancelled")
            return ToolResult.ok(mapOf("x" to x, "y" to y))
        }
        val (node, d) = resolve(sel)
        assertNotOwnNode(d.packageName)
        if (node.isLongClickable && node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return ToolResult.ok(mapOf("method" to "action_long_click"))
        if (!tap(d.centerX, d.centerY, dur)) throw ToolException("gesture_failed", "Long-press cancelled")
        return ToolResult.ok(mapOf("method" to "gesture", "x" to d.centerX, "y" to d.centerY))
    }

    private suspend fun swipe(a: JSONObject): ToolResult {
        val x1 = a.int("x1")!!; val y1 = a.int("y1")!!; val x2 = a.int("x2")!!; val y2 = a.int("y2")!!
        assertNotOwnPoint(x1, y1)
        val ok = svc().gesture(Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }, a.long("duration_ms") ?: 300L)
        if (!ok) throw ToolException("gesture_failed", "Swipe cancelled")
        return ToolResult.ok()
    }

    private suspend fun scroll(a: JSONObject): ToolResult {
        val dir = a.str("direction") ?: "down"
        val sel = selector(a)
        if (!sel.isEmpty) {
            val (node, d) = resolve(sel)
            assertNotOwnNode(d.packageName)
            var target: AccessibilityNodeInfo? = node
            var hops = 0
            while (target != null && !target.isScrollable && hops < 8) { target = target.parent; hops++ }
            if (target != null) {
                val precise = when (dir) {
                    "down" -> AccessibilityAction.ACTION_SCROLL_DOWN; "up" -> AccessibilityAction.ACTION_SCROLL_UP
                    "left" -> AccessibilityAction.ACTION_SCROLL_LEFT; else -> AccessibilityAction.ACTION_SCROLL_RIGHT
                }
                val coarse = if (dir == "down" || dir == "right") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                if (target.performAction(precise.id) || target.performAction(coarse)) return ToolResult.ok(mapOf("method" to "accessibility_action"))
            }
        }
        val (w, h) = screenSize()
        val amount = (a.dbl("amount") ?: 0.6).coerceIn(0.1, 1.0)
        val cx = w / 2f; val cy = h / 2f
        val dy = (h * amount / 2).toFloat(); val dx = (w * amount / 2).toFloat()
        val path = Path()
        when (dir) {
            "down" -> { path.moveTo(cx, cy + dy); path.lineTo(cx, cy - dy) }
            "up" -> { path.moveTo(cx, cy - dy); path.lineTo(cx, cy + dy) }
            "right" -> { path.moveTo(cx + dx, cy); path.lineTo(cx - dx, cy) }
            else -> { path.moveTo(cx - dx, cy); path.lineTo(cx + dx, cy) }
        }
        assertNotOwnPoint(cx.toInt(), cy.toInt())
        if (!svc().gesture(path, 350)) throw ToolException("gesture_failed", "Scroll gesture cancelled")
        return ToolResult.ok(mapOf("method" to "gesture"))
    }

    private suspend fun typeText(a: JSONObject): ToolResult {
        val text = a.str("text") ?: throw ToolException("invalid_argument", "text required")
        val sel = selector(a)
        val node: AccessibilityNodeInfo = if (sel.isEmpty) {
            svc().findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: throw ToolException("no_focused_input", "No input field has focus. Tap a field first or pass a selector.")
        } else resolve(sel).first
        assertNotOwnNode(node.packageName?.toString())
        if (!node.isEditable) throw ToolException("not_editable", "Target element is not editable")
        if (!node.isFocused) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val value = if (a.bool("append") == true) existing + text else text
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            throw ToolException("set_text_failed", "The field rejected ACTION_SET_TEXT (custom keyboards/terminals often do).")
        var submitted: Boolean? = null
        if (a.bool("submit") == true) submitted = node.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
        return ToolResult.ok(mapOf("length" to value.length, "submitted" to submitted))
    }

    private fun global(action: Int, name: String): ToolResult {
        if (!svc().performGlobalAction(action)) throw ToolException("global_action_failed", "$name was refused by the system")
        return ToolResult.ok(mapOf("action" to name))
    }

    private suspend fun waitForElement(a: JSONObject): ToolResult {
        val sel = selector(a)
        if (sel.isEmpty) throw ToolException("invalid_argument", "Selector required")
        val gone = a.bool("gone") == true
        val deadline = System.currentTimeMillis() + (a.long("timeout_ms") ?: 10_000L)
        while (true) {
            val snap = UiTree.snapshot(svc())
            val hit = snap.nodes.filter { sel.matches(it) }.getOrNull(sel.index)
            if (!gone && hit != null) return ToolResult.ok(mapOf("found" to true, "element" to hit.toMap()))
            if (gone && hit == null) return ToolResult.ok(mapOf("gone" to true))
            if (System.currentTimeMillis() > deadline) throw ToolException("wait_timeout", "Condition not met for ${sel.describe()}")
            delay(300)
        }
    }

    private suspend fun sequence(a: JSONObject): ToolResult {
        val steps = a.optJSONArray("steps") ?: throw ToolException("invalid_argument", "steps required")
        val keepGoing = a.bool("continue_on_error") == true
        val trace = JSONArray()
        var failed = false
        for (i in 0 until steps.length()) {
            val step = steps.optJSONObject(i) ?: continue
            val tool = step.optString("tool")
            val args = step.optJSONObject("args") ?: JSONObject()
            val t0 = System.currentTimeMillis()
            val entry = JSONObject().put("step", i).put("tool", tool)
            try {
                if (tool !in ToolCatalog.sequenceSteps) throw ToolException("not_allowed_in_sequence", "$tool cannot be used inside execute_ui_sequence")
                if (tool == "sleep") delay((args.long("ms") ?: 500L).coerceIn(0, 10_000))
                else {
                    val r = executor.execute(tool, args)
                    val txt = r.content.filterIsInstance<dev.droidpilot.agent.Content.Text>().joinToString("\n") { it.text }
                    if (txt.isNotEmpty()) entry.put("result", txt.take(1500))
                }
                entry.put("ok", true)
            } catch (e: ToolException) {
                entry.put("ok", false).put("error", e.code).put("message", e.message)
                failed = true
            }
            entry.put("ms", System.currentTimeMillis() - t0)
            trace.put(entry)
            if (failed && !keepGoing) break
        }
        return ToolResult.json(JSONObject().put("ok", !failed).put("trace", trace))
    }

    private suspend fun screenSnapshot(a: JSONObject): ToolResult {
        val s = svc()
        val snap = UiTree.snapshot(s)
        val max = a.int("max_elements") ?: 80
        val fg = PilotAccessibilityService.foreground.value
        val elements = snap.nodes.filter { !it.isWindow && it.enabled && (it.interactive || !it.text.isNullOrBlank()) && it.width > 0 && it.height > 0 }
            .take(max).joinToString("\n") { it.line() }
        val header = "package: ${s.rootInActiveWindow?.packageName ?: fg.packageName}\nactivity: ${fg.className}\nelements (generation ${UiTree.generation}):\n"
        val parts = mutableListOf<dev.droidpilot.agent.Content>(dev.droidpilot.agent.Content.Text(header + elements))
        if (a.bool("include_screenshot") != false) {
            if (!app.settings.current.allowScreenCapture) {
                parts += dev.droidpilot.agent.Content.Text("(screenshot omitted: owner has not enabled 'Allow screen capture' in DroidPilot)")
            } else {
                runCatching { ScreenCapture.capture(app, 1080, "jpeg", 70) }
                    .onSuccess { parts += it }
                    .onFailure { parts += dev.droidpilot.agent.Content.Text("(screenshot unavailable: ${it.message})") }
            }
        }
        return ToolResult(parts)
    }

    // ---------------- primitives ----------------

    private suspend fun tap(x: Int, y: Int, durationMs: Long): Boolean =
        svc().gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, durationMs)

    private fun screenSize(): Pair<Int, Int> {
        val wm = app.sys<WindowManager>()
        val b = wm.maximumWindowMetrics.bounds
        return b.width() to b.height()
    }
}
