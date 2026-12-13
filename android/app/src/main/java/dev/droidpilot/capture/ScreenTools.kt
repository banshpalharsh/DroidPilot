package dev.droidpilot.capture

import dev.droidpilot.core.sys
import android.content.Intent
import android.view.WindowInsets
import android.view.WindowManager
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.agent.ToolException
import dev.droidpilot.agent.ToolHandler
import dev.droidpilot.agent.ToolResult
import dev.droidpilot.agent.int
import dev.droidpilot.agent.str
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

class ScreenTools(private val app: DroidPilotApp) {
    val handlers: Map<String, ToolHandler> = buildMap<String, ToolHandler> {
        put("request_screen_capture_permission", { _: JSONObject -> requestPermission() })
        put("capture_screen", ::capture)
        put("get_screen_dimensions", { _: JSONObject -> dimensions() })
    }

    private suspend fun requestPermission(): ToolResult {
        if (ScreenCaptureService.instance != null) return ToolResult.ok(mapOf("already_active" to true))
        val d = CompletableDeferred<Boolean>()
        CaptureRequestActivity.pending = d
        try {
            app.startActivity(Intent(app, CaptureRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            throw ToolException("cannot_show_dialog", "Android blocked opening the consent dialog from the background: ${e.message}")
        }
        val granted = withTimeoutOrNull(60_000) { d.await() }
        return when (granted) {
            true -> ToolResult.ok(mapOf("granted" to true, "note" to "Also make sure 'Allow screen capture' is on in DroidPilot."))
            false -> throw ToolException("denied", "The owner declined screen capture")
            null -> throw ToolException("confirmation_timeout", "No response to the screen capture dialog within 60s")
        }
    }

    private suspend fun capture(a: JSONObject): ToolResult {
        val img = ScreenCapture.capture(app, a.int("max_dimension") ?: 1280, a.str("format") ?: "jpeg", a.int("quality") ?: 75)
        return ToolResult(listOf(img))
    }

    private fun dimensions(): ToolResult {
        val wm = app.sys<WindowManager>()
        val m = wm.maximumWindowMetrics
        val insets = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val dm = app.resources.displayMetrics
        val rotation = app.sys<android.hardware.display.DisplayManager>()
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: 0
        return ToolResult.json(mapOf(
            "width_px" to m.bounds.width(), "height_px" to m.bounds.height(),
            "density_dpi" to dm.densityDpi, "density" to dm.density, "rotation_degrees" to rotation * 90,
            "system_bar_insets" to mapOf("top" to insets.top, "bottom" to insets.bottom, "left" to insets.left, "right" to insets.right),
        ))
    }
}
