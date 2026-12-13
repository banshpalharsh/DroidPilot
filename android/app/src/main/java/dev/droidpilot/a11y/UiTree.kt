package dev.droidpilot.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class UiSnapshot(val nodes: List<NodeData>, val truncated: Boolean)

/**
 * Walks the accessibility windows and assigns numeric ids. Ids stay valid until the next snapshot,
 * which replaces the registry (same contract as AndroidAgentBridge's NodeRegistry, MIT).
 */
object UiTree {
    private const val MAX_NODES = 2500
    private val registry = HashMap<Int, AccessibilityNodeInfo>()
    @Volatile var generation = 0; private set

    @Synchronized
    fun snapshot(service: PilotAccessibilityService, allWindows: Boolean = true, maxDepth: Int = 40, includeInvisible: Boolean = false): UiSnapshot {
        registry.clear()
        generation++
        val out = ArrayList<NodeData>(256)
        var nextId = 1
        var truncated = false

        fun walk(node: AccessibilityNodeInfo, parentId: Int, depth: Int) {
            if (out.size >= MAX_NODES) { truncated = true; return }
            if (!includeInvisible && !node.isVisibleToUser && depth > 0) return
            val id = nextId++
            registry[id] = node
            val r = Rect().also { node.getBoundsInScreen(it) }
            out += NodeData(
                id = id, parentId = parentId, depth = depth,
                className = node.className?.toString(),
                text = node.text?.toString()?.takeUnless { node.isShowingHintText },
                desc = node.contentDescription?.toString(),
                resourceId = node.viewIdResourceName,
                packageName = node.packageName?.toString(),
                left = r.left, top = r.top, right = r.right, bottom = r.bottom,
                clickable = node.isClickable, longClickable = node.isLongClickable, editable = node.isEditable,
                scrollable = node.isScrollable, focused = node.isFocused, checkable = node.isCheckable,
                checked = node.isChecked, enabled = node.isEnabled, password = node.isPassword, selected = node.isSelected,
                hint = node.hintText?.toString(),
            )
            if (depth >= maxDepth) return
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, id, depth + 1)
            }
        }

        val windows: List<AccessibilityWindowInfo> = runCatching { service.windows }.getOrNull().orEmpty()
        if (!allWindows || windows.isEmpty()) {
            service.rootInActiveWindow?.let { walk(it, 0, 0) }
        } else {
            // Top-most first so overlays and dialogs come before the app beneath them.
            for (w in windows.sortedByDescending { it.layer }) {
                val root = w.root ?: continue
                val r = Rect().also { w.getBoundsInScreen(it) }
                out += NodeData(
                    id = 0, parentId = 0, depth = 0, className = "Window", isWindow = true,
                    text = "${windowType(w.type)} ${root.packageName ?: ""}",
                    desc = "\"${w.title ?: ""}\"${if (w.isActive) " active" else ""}${if (w.isFocused) " focused" else ""} bounds=${r.flattenToString()}",
                    resourceId = null, packageName = root.packageName?.toString(),
                    left = r.left, top = r.top, right = r.right, bottom = r.bottom,
                )
                walk(root, 0, 0)
            }
        }
        return UiSnapshot(out, truncated)
    }

    @Synchronized
    fun node(id: Int): AccessibilityNodeInfo? = registry[id]?.takeIf { it.refresh() }

    fun windowType(t: Int): String = when (t) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "keyboard"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "a11y-overlay"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "split-divider"
        AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> "magnifier"
        else -> "type$t"
    }

    fun render(snap: UiSnapshot, interactiveOnly: Boolean): String = buildString {
        for (n in snap.nodes) {
            if (interactiveOnly && !n.isWindow && !(n.interactive || !n.text.isNullOrBlank() || !n.desc.isNullOrBlank())) continue
            if (!interactiveOnly && !n.isWindow) repeat(n.depth.coerceAtMost(30)) { append("  ") }
            append(n.line()).append('\n')
        }
        if (snap.truncated) append("… truncated at $MAX_NODES nodes; use find_ui_elements or max_depth\n")
    }
}
