package dev.droidpilot.core

import android.content.Context
import android.net.Uri
import dev.droidpilot.agent.Category
import dev.droidpilot.agent.Decision
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

data class SettingsSnapshot(
    val relayUrl: String = "",
    val deviceId: String = "",
    val deviceName: String = "",
    val policies: Map<Category, Decision> = DEFAULT_POLICIES,
    val allowScreenCapture: Boolean = false,
    val browserJavascript: Boolean = true,
    val erudaAutoInject: Boolean = true,
    val desktopUserAgent: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val agentPaused: Boolean = false,
    val confirmTimeoutSec: Int = 60,
    val fileRoots: List<FileRoot> = emptyList(),
    val darkTheme: Boolean? = null,
) {
    val isRegistered: Boolean get() = relayUrl.isNotBlank() && deviceId.isNotBlank()

    companion object {
        val DEFAULT_POLICIES = mapOf(
            Category.READ to Decision.ALLOW,
            Category.NORMAL to Decision.ALLOW,
            Category.SENSITIVE to Decision.ASK,
            Category.DESTRUCTIVE to Decision.ASK,
        )
    }
}

/** A user-authorised Storage Access Framework tree. [name] is the path prefix Claude uses. */
data class FileRoot(val name: String, val uri: Uri)

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("dp_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SettingsSnapshot> = _state.asStateFlow()
    val current: SettingsSnapshot get() = _state.value

    private fun load(): SettingsSnapshot {
        val policies = Category.entries.associateWith { c ->
            prefs.getString("policy_${c.wire}", null)?.let { runCatching { Decision.valueOf(it) }.getOrNull() }
                ?: SettingsSnapshot.DEFAULT_POLICIES.getValue(c)
        }
        val roots = runCatching {
            val arr = JSONArray(prefs.getString("file_roots", "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                FileRoot(o.getString("name"), Uri.parse(o.getString("uri")))
            }
        }.getOrDefault(emptyList())
        return SettingsSnapshot(
            relayUrl = prefs.getString("relay_url", "") ?: "",
            deviceId = prefs.getString("device_id", "") ?: "",
            deviceName = prefs.getString("device_name", "") ?: "",
            policies = policies,
            allowScreenCapture = prefs.getBoolean("allow_screen_capture", false),
            browserJavascript = prefs.getBoolean("browser_js", true),
            erudaAutoInject = prefs.getBoolean("eruda_auto", true),
            desktopUserAgent = prefs.getBoolean("desktop_ua", false),
            autoStartOnBoot = prefs.getBoolean("auto_start", false),
            agentPaused = prefs.getBoolean("agent_paused", false),
            confirmTimeoutSec = prefs.getInt("confirm_timeout", 60),
            fileRoots = roots,
            darkTheme = if (prefs.contains("dark_theme")) prefs.getBoolean("dark_theme", true) else null,
        )
    }

    fun update(block: (SettingsSnapshot) -> SettingsSnapshot) {
        val next = block(_state.value)
        val e = prefs.edit()
            .putString("relay_url", next.relayUrl)
            .putString("device_id", next.deviceId)
            .putString("device_name", next.deviceName)
            .putBoolean("allow_screen_capture", next.allowScreenCapture)
            .putBoolean("browser_js", next.browserJavascript)
            .putBoolean("eruda_auto", next.erudaAutoInject)
            .putBoolean("desktop_ua", next.desktopUserAgent)
            .putBoolean("auto_start", next.autoStartOnBoot)
            .putBoolean("agent_paused", next.agentPaused)
            .putInt("confirm_timeout", next.confirmTimeoutSec.coerceIn(15, 300))
        next.policies.forEach { (c, d) -> e.putString("policy_${c.wire}", d.name) }
        val arr = JSONArray()
        next.fileRoots.forEach { arr.put(org.json.JSONObject().put("name", it.name).put("uri", it.uri.toString())) }
        e.putString("file_roots", arr.toString())
        if (next.darkTheme == null) e.remove("dark_theme") else e.putBoolean("dark_theme", next.darkTheme)
        e.apply()
        _state.value = next
    }
}
