package dev.droidpilot.agent

import dev.droidpilot.DroidPilotApp
import dev.droidpilot.browser.BrowserTools
import dev.droidpilot.capture.ScreenTools
import dev.droidpilot.device.DeviceTools
import dev.droidpilot.a11y.UiTools
import dev.droidpilot.files.FileTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class LastTask(val tool: String, val ok: Boolean, val ms: Long, val at: Long, val error: String? = null)

class ToolExecutor(private val app: DroidPilotApp, private val scope: CoroutineScope) {
    private val jobs = ConcurrentHashMap<String, Job>()
    private val seenIds = object : LinkedHashMap<String, Long>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 512
    }
    private val _lastTask = MutableStateFlow<LastTask?>(null)
    val lastTask: StateFlow<LastTask?> = _lastTask.asStateFlow()
    private val _running = MutableStateFlow(0)
    val running: StateFlow<Int> = _running.asStateFlow()

    val ui by lazy { UiTools(app, this) }
    private val handlers: Map<String, ToolHandler> by lazy {
        DeviceTools(app).handlers + ui.handlers + BrowserTools(app).handlers + ScreenTools(app).handlers + FileTools(app).handlers
    }

    /** Entry point for relay "call" messages. [reply] sends the result frame back over the socket. */
    fun handleCall(id: String, tool: String, args: JSONObject, declared: String?, deadline: Long, reply: (JSONObject) -> Unit) {
        synchronized(seenIds) {
            if (seenIds.containsKey(id)) return // replayed or duplicated frame
            seenIds[id] = System.currentTimeMillis()
        }
        val budget = (deadline - System.currentTimeMillis()).coerceIn(1_000, 180_000)
        val job = scope.launch {
            val started = System.currentTimeMillis()
            _running.update { it + 1 }
            val frame = JSONObject().put("t", "result").put("id", id)
            try {
                val result = withTimeout(budget) { execute(tool, args, Category.fromWire(declared)) }
                frame.put("ok", true).put("content", result.toJson())
                _lastTask.value = LastTask(tool, true, System.currentTimeMillis() - started, started)
            } catch (e: ToolException) {
                frame.put("ok", false).put("error", JSONObject().put("code", e.code).put("message", e.message))
                _lastTask.value = LastTask(tool, false, System.currentTimeMillis() - started, started, e.code)
                app.log.warn("$tool failed: ${e.code}", e.message ?: "")
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                frame.put("ok", false).put("error", JSONObject().put("code", "timeout").put("message", "Device-side deadline exceeded"))
                _lastTask.value = LastTask(tool, false, System.currentTimeMillis() - started, started, "timeout")
            } catch (e: CancellationException) {
                app.log.info("$tool cancelled")
                return@launch // relay already answered the client
            } catch (e: Throwable) {
                frame.put("ok", false).put("error", JSONObject().put("code", "internal_error").put("message", e.javaClass.simpleName + ": " + (e.message ?: "")))
                _lastTask.value = LastTask(tool, false, System.currentTimeMillis() - started, started, "internal_error")
                app.log.error("$tool crashed", e.stackTraceToString().take(1500))
            } finally {
                _running.update { it - 1 }
                jobs.remove(id)
            }
            reply(frame)
        }
        jobs[id] = job
    }

    fun cancel(id: String) { jobs.remove(id)?.cancel() }
    fun cancelAll() { jobs.values.forEach { it.cancel() }; jobs.clear() }

    /**
     * Policy-checked execution. Used for relay calls and for every step of execute_ui_sequence,
     * so a sequence cannot smuggle a sensitive step past the confirmation gate.
     */
    suspend fun execute(tool: String, args: JSONObject, declared: Category? = null): ToolResult {
        val s = app.settings.current
        if (s.agentPaused) throw ToolException("agent_paused", "The owner paused DroidPilot. Ask them to resume it in the app.")
        val base = ToolCatalog.categories[tool] ?: throw ToolException("unsupported_tool", "This DroidPilot build does not implement '$tool'")
        val handler = handlers[tool] ?: throw ToolException("unsupported_tool", "No handler for '$tool'")
        var category = PolicyRules.max(base, declared ?: base)
        val escalation = ui.escalate(tool, args)
        if (escalation != null) category = PolicyRules.max(category, escalation.first)

        when (PolicyRules.decide(category, s.policies.getValue(category))) {
            Decision.DENY -> {
                app.log.security("Blocked by policy: $tool", category.wire)
                throw ToolException("denied_by_policy", "The owner's policy blocks ${category.wire} actions ($tool).")
            }
            Decision.ASK -> {
                val (title, summary, consequence) = describe(tool, args, category, escalation?.second)
                when (app.confirmations.request(tool, category, title, summary, consequence)) {
                    ConfirmOutcome.APPROVED -> Unit
                    ConfirmOutcome.DENIED -> throw ToolException("denied", "The owner denied '$title' on the phone. Do not retry without asking them.")
                    ConfirmOutcome.TIMEOUT -> throw ToolException("confirmation_timeout", "Nobody approved '$title' within ${s.confirmTimeoutSec}s.")
                }
            }
            Decision.ALLOW -> Unit
        }
        app.log.action(tool, argsPreview(args, mask = escalation?.second?.contains("password") == true))
        return handler(args)
    }

    private fun describe(tool: String, args: JSONObject, category: Category, reason: String?): Triple<String, String, String?> {
        val title = when (tool) {
            "delete_file" -> "Delete ${args.str("path")}"
            "write_file" -> "Overwrite ${args.str("path")}"
            "browser_clear_data" -> "Clear embedded browser data"
            "type_text" -> "Type into a field"
            "tap_element", "tap_coordinates", "long_press" -> "Tap on screen"
            else -> tool.replace('_', ' ')
        }
        val summary = (reason?.let { "$it\n" } ?: "") + argsPreview(args, mask = reason?.contains("password") == true)
        val consequence = when {
            tool == "delete_file" -> "The file will be permanently deleted. ${args.str("reason")?.let { "Reason given: $it" } ?: ""}".trim()
            tool == "write_file" -> "The current contents of the file will be replaced."
            category == Category.DESTRUCTIVE -> "This cannot be undone."
            else -> null
        }
        return Triple(title, summary, consequence)
    }

    private fun argsPreview(args: JSONObject, mask: Boolean = false): String {
        val copy = JSONObject(args.toString())
        for (k in listOf("content", "script")) copy.str(k)?.let { if (it.length > 300) copy.put(k, it.take(300) + "… (${it.length} chars)") }
        // Never echo text typed into password fields into logs or prompts.
        if (mask && copy.has("text")) copy.put("text", "•".repeat(minOf(copy.optString("text").length, 8)))
        return copy.toString().take(1200)
    }
}
