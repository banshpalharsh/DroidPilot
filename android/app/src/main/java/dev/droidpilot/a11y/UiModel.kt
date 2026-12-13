package dev.droidpilot.a11y

/** Pure data model of an accessibility node (no Android types) so matching logic is JVM-testable. */
data class NodeData(
    val id: Int,
    val parentId: Int,
    val depth: Int,
    val className: String?,
    val text: String?,
    val desc: String?,
    val resourceId: String?,
    val packageName: String?,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val focused: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val password: Boolean = false,
    val selected: Boolean = false,
    val hint: String? = null,
    val isWindow: Boolean = false,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val interactive: Boolean get() = clickable || longClickable || editable || scrollable || checkable
    val shortClass: String get() = className?.substringAfterLast('.') ?: "View"

    fun line(): String = buildString {
        if (isWindow) {
            append("== window ").append(text ?: "").append(' ').append(desc ?: "")
            return@buildString
        }
        append('[').append(id).append("] ").append(shortClass)
        if (!text.isNullOrBlank()) append(" \"").append(if (password) "••••" else text.take(120)).append('"')
        if (!desc.isNullOrBlank()) append(" desc=\"").append(desc.take(120)).append('"')
        if (!hint.isNullOrBlank() && text.isNullOrBlank()) append(" hint=\"").append(hint.take(60)).append('"')
        if (!resourceId.isNullOrBlank()) append(" id=").append(resourceId)
        append(" (").append(centerX).append(',').append(centerY).append(' ').append(width).append('x').append(height).append(')')
        val flags = buildList {
            if (clickable) add("clickable"); if (longClickable) add("long-clickable"); if (editable) add("editable")
            if (scrollable) add("scrollable"); if (checkable) add(if (checked) "checked" else "unchecked")
            if (focused) add("focused"); if (selected) add("selected"); if (!enabled) add("disabled"); if (password) add("password")
        }
        if (flags.isNotEmpty()) append(' ').append(flags.joinToString(","))
    }

    fun toMap(): Map<String, Any?> = mapOf(
        "id" to id, "parent" to parentId.takeIf { it > 0 }, "class" to shortClass,
        "text" to (if (password) "••••" else text), "desc" to desc, "hint" to hint, "resource_id" to resourceId, "package" to packageName,
        "bounds" to listOf(left, top, right, bottom), "center" to listOf(centerX, centerY),
        "clickable" to clickable.takeIf { it }, "long_clickable" to longClickable.takeIf { it }, "editable" to editable.takeIf { it },
        "scrollable" to scrollable.takeIf { it }, "checked" to (if (checkable) checked else null), "focused" to focused.takeIf { it },
        "enabled" to (if (!enabled) false else null), "password" to password.takeIf { it },
    )
}

data class Selector(
    val elementId: Int? = null,
    val text: String? = null,
    val textContains: String? = null,
    val resourceId: String? = null,
    val contentDesc: String? = null,
    val className: String? = null,
    val index: Int = 0,
    val clickable: Boolean? = null,
    val editable: Boolean? = null,
    val scrollable: Boolean? = null,
) {
    val isEmpty: Boolean get() = elementId == null && text == null && textContains == null && resourceId == null &&
        contentDesc == null && className == null && clickable == null && editable == null && scrollable == null

    fun matches(n: NodeData): Boolean {
        if (n.isWindow) return false
        if (elementId != null && n.id != elementId) return false
        if (text != null && !(n.text.equals(text, ignoreCase = false) || n.desc.equals(text, ignoreCase = false))) return false
        if (textContains != null && !(n.text.orEmpty().contains(textContains, true) || n.desc.orEmpty().contains(textContains, true))) return false
        if (resourceId != null && n.resourceId != resourceId && !n.resourceId.orEmpty().endsWith(":id/$resourceId")) return false
        if (contentDesc != null && !n.desc.orEmpty().contains(contentDesc, true)) return false
        if (className != null && !n.className.orEmpty().contains(className, true)) return false
        if (clickable != null && n.clickable != clickable) return false
        if (editable != null && n.editable != editable) return false
        if (scrollable != null && n.scrollable != scrollable) return false
        return true
    }

    fun describe(): String = listOfNotNull(
        elementId?.let { "element_id=$it" }, text?.let { "text=\"$it\"" }, textContains?.let { "text_contains=\"$it\"" },
        resourceId?.let { "resource_id=$it" }, contentDesc?.let { "content_desc=\"$it\"" }, className?.let { "class=$it" },
        index.takeIf { it > 0 }?.let { "index=$it" },
    ).joinToString(" ")
}
