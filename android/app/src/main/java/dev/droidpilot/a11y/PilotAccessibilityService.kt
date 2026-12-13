package dev.droidpilot.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import dev.droidpilot.DroidPilotApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume

data class ForegroundInfo(val packageName: String?, val className: String?, val at: Long)

/**
 * Accessibility service: UI tree, gestures, global actions and (Android 11+) screenshots.
 * It does nothing on its own; it only executes calls dispatched by ToolExecutor.
 */
class PilotAccessibilityService : AccessibilityService() {
    private val shotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
        DroidPilotApp.instance.log.info("Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        lastEventAt = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            // Ignore our own transient overlays/toasts for "foreground app" purposes.
            if (pkg != null && event.className?.toString()?.startsWith("android.widget.Toast") != true) {
                _foreground.value = ForegroundInfo(pkg, event.className?.toString(), System.currentTimeMillis())
            }
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        _connected.value = false
        DroidPilotApp.instance.log.warn("Accessibility service disconnected")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        _connected.value = false
        super.onDestroy()
    }

    suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 60_000))
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    /** Result: bitmap or an error string. Android rate-limits this (about 3/s) and blanks secure windows. */
    suspend fun screenshot(): Pair<Bitmap?, String?> = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val hw = result.hardwareBuffer
                try {
                    val wrapped = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                    val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                    wrapped?.recycle()
                    if (cont.isActive) cont.resume(soft to if (soft == null) "bitmap_conversion_failed" else null)
                } finally {
                    hw.close()
                }
            }
            override fun onFailure(errorCode: Int) {
                val reason = when (errorCode) {
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "rate_limited: wait ~350ms between screenshots"
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "no_accessibility_access"
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "invalid_display"
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "secure_window: the foreground app blocks screenshots (FLAG_SECURE)"
                    else -> "internal_error($errorCode)"
                }
                if (cont.isActive) cont.resume(null to reason)
            }
        })
    }

    companion object {
        @Volatile var instance: PilotAccessibilityService? = null
            private set
        @Volatile var lastEventAt: Long = 0
            private set
        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()
        private val _foreground = MutableStateFlow(ForegroundInfo(null, null, 0))
        val foreground: StateFlow<ForegroundInfo> = _foreground.asStateFlow()
    }
}
