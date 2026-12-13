package dev.droidpilot.device

import dev.droidpilot.core.sys
import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import androidx.core.content.ContextCompat
import dev.droidpilot.BuildConfig
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.a11y.PilotAccessibilityService
import dev.droidpilot.agent.ToolException
import dev.droidpilot.agent.ToolHandler
import dev.droidpilot.agent.ToolResult
import dev.droidpilot.agent.bool
import dev.droidpilot.agent.reqStr
import dev.droidpilot.agent.str
import dev.droidpilot.capture.ScreenCaptureService
import org.json.JSONObject

class DeviceTools(private val app: DroidPilotApp) {
    val handlers: Map<String, ToolHandler> = buildMap<String, ToolHandler> {
        put("device_info", { _: JSONObject -> info() })
        put("list_installed_apps", ::listApps)
        put("launch_app", ::launchApp)
        put("open_url", ::openUrl)
    }

    private fun info(): ToolResult {
        val s = app.settings.current
        val bm = app.sys<BatteryManager>()
        val pm = app.sys<PowerManager>()
        val bounds = app.sys<WindowManager>().maximumWindowMetrics.bounds
        return ToolResult.json(mapOf(
            "manufacturer" to Build.MANUFACTURER, "model" to Build.MODEL, "device" to Build.DEVICE,
            "android_version" to Build.VERSION.RELEASE, "sdk" to Build.VERSION.SDK_INT,
            "security_patch" to Build.VERSION.SECURITY_PATCH,
            "screen" to mapOf("width_px" to bounds.width(), "height_px" to bounds.height(), "density_dpi" to app.resources.displayMetrics.densityDpi),
            "battery" to mapOf("percent" to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), "charging" to bm.isCharging),
            "droidpilot" to mapOf(
                "version" to BuildConfig.VERSION_NAME,
                "accessibility_service" to (PilotAccessibilityService.instance != null),
                "screen_capture_allowed" to s.allowScreenCapture,
                "media_projection_active" to (ScreenCaptureService.instance != null),
                "notifications_permission" to (ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED),
                "battery_optimization_exempt" to pm.isIgnoringBatteryOptimizations(app.packageName),
                "policies" to s.policies.mapKeys { it.key.wire }.mapValues { it.value.name.lowercase() },
                "authorized_file_roots" to s.fileRoots.map { it.name },
                "browser_javascript" to s.browserJavascript,
            ),
        ))
    }

    private suspend fun listApps(a: JSONObject): ToolResult {
        val pm = app.packageManager
        val filter = a.str("filter")?.lowercase()
        val includeSystem = a.bool("include_system") == true
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") // ResolveInfoFlags overload is API 33+; minSdk is 30
        val resolved = pm.queryIntentActivities(launcher, 0)
        val apps = resolved
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { includeSystem || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || (it.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 }
            .map { mapOf("package" to it.packageName, "label" to pm.getApplicationLabel(it).toString()) }
            .filter { filter == null || (it["package"] as String).lowercase().contains(filter) || (it["label"] as String).lowercase().contains(filter) }
            .sortedBy { (it["label"] as String).lowercase() }
        return ToolResult.json(mapOf("count" to apps.size, "apps" to apps,
            "note" to "Only apps with a launcher icon are visible (Android package visibility)."))
    }

    private suspend fun launchApp(a: JSONObject): ToolResult {
        val pkg = a.reqStr("package_name")
        if (pkg == app.packageName) throw ToolException("own_ui_blocked", "Use browser_open for DroidPilot's browser; other DroidPilot screens are not remotely operable.")
        val intent = app.packageManager.getLaunchIntentForPackage(pkg)
            ?: throw ToolException("app_not_found", "No launchable app '$pkg' (not installed or no launcher activity)")
        startFromBackground(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        return ToolResult.ok(mapOf("package" to pkg))
    }

    private suspend fun openUrl(a: JSONObject): ToolResult {
        val url = a.reqStr("url")
        val uri = Uri.parse(url)
        if (uri.scheme != "http" && uri.scheme != "https") throw ToolException("invalid_argument", "Only http(s) URLs are allowed")
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        a.str("package_name")?.let { intent.setPackage(it) }
        startFromBackground(intent)
        return ToolResult.ok(mapOf("url" to url, "note" to "Opened externally. Pages in other browsers cannot be inspected; use browser_open for DOM/console/network."))
    }

    private fun startFromBackground(intent: Intent) {
        try {
            app.startActivity(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            throw ToolException("app_not_found", e.message ?: "No activity handles this intent")
        } catch (e: SecurityException) {
            throw ToolException("blocked_by_android", "Android blocked starting an activity from the background. Keep the DroidPilot accessibility service enabled.")
        }
    }
}
