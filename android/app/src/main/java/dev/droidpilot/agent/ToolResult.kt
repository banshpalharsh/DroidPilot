package dev.droidpilot.agent

import org.json.JSONArray
import org.json.JSONObject

class ToolException(val code: String, message: String) : Exception(message)

sealed class Content {
    data class Text(val text: String) : Content()
    data class Image(val base64: String, val mimeType: String) : Content()
}

class ToolResult(val content: List<Content>) {
    fun toJson(): JSONArray {
        val arr = JSONArray()
        content.forEach {
            when (it) {
                is Content.Text -> arr.put(JSONObject().put("type", "text").put("text", it.text))
                is Content.Image -> arr.put(JSONObject().put("type", "image").put("data", it.base64).put("mimeType", it.mimeType))
            }
        }
        return arr
    }

    companion object {
        fun json(map: Map<String, Any?>): ToolResult = ToolResult(listOf(Content.Text(JSONObject(map.filterValues { it != null }).toString(2))))
        fun json(obj: JSONObject): ToolResult = ToolResult(listOf(Content.Text(obj.toString(2))))
        fun text(s: String): ToolResult = ToolResult(listOf(Content.Text(s)))
        fun ok(extra: Map<String, Any?> = emptyMap()): ToolResult = json(mapOf("ok" to true) + extra)
    }
}

typealias ToolHandler = suspend (JSONObject) -> ToolResult

// ---- argument helpers (org.json returns "" / 0 for missing values, which hides bugs) ----
fun JSONObject.str(key: String): String? = if (has(key) && !isNull(key)) optString(key) else null
fun JSONObject.reqStr(key: String): String = str(key)?.takeIf { it.isNotEmpty() } ?: throw ToolException("invalid_argument", "Missing '$key'")
fun JSONObject.int(key: String): Int? = if (has(key) && !isNull(key)) optInt(key) else null
fun JSONObject.long(key: String): Long? = if (has(key) && !isNull(key)) optLong(key) else null
fun JSONObject.dbl(key: String): Double? = if (has(key) && !isNull(key)) optDouble(key) else null
fun JSONObject.bool(key: String): Boolean? = if (has(key) && !isNull(key)) optBoolean(key) else null
