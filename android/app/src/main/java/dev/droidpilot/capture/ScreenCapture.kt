package dev.droidpilot.capture

import android.graphics.Bitmap
import android.util.Base64
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.a11y.PilotAccessibilityService
import dev.droidpilot.agent.Content
import dev.droidpilot.agent.ToolException
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object ImageCodec {
    /** Downscale so the longest side is at most [maxDim] and encode. Recycles [src]. */
    fun encode(src: Bitmap, maxDim: Int, format: String, quality: Int): Content.Image {
        val longest = max(src.width, src.height)
        val scaled = if (longest > maxDim) {
            val f = maxDim.toFloat() / longest
            Bitmap.createScaledBitmap(src, (src.width * f).roundToInt().coerceAtLeast(1), (src.height * f).roundToInt().coerceAtLeast(1), true)
        } else src
        val png = format == "png"
        val out = ByteArrayOutputStream()
        scaled.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 100), out)
        if (scaled !== src) scaled.recycle()
        src.recycle()
        return Content.Image(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), if (png) "image/png" else "image/jpeg")
    }
}

object ScreenCapture {
    /**
     * Full-display screenshot. Order: active MediaProjection session (if the owner granted one),
     * otherwise AccessibilityService.takeScreenshot (Android 11+, no extra consent dialog).
     */
    suspend fun capture(app: DroidPilotApp, maxDim: Int, format: String, quality: Int): Content.Image {
        if (!app.settings.current.allowScreenCapture) {
            throw ToolException("screen_capture_disabled", "The owner has not enabled 'Allow screen capture' in DroidPilot → Permissions.")
        }
        ScreenCaptureService.instance?.latestFrame()?.let { return ImageCodec.encode(it, maxDim, format, quality) }

        val svc = PilotAccessibilityService.instance
            ?: throw ToolException("accessibility_disabled", "Enable the DroidPilot accessibility service, or call request_screen_capture_permission.")
        var (bmp, err) = svc.screenshot()
        if (bmp == null && err?.startsWith("rate_limited") == true) {
            delay(400)
            val retry = svc.screenshot(); bmp = retry.first; err = retry.second
        }
        if (bmp == null) throw ToolException("capture_failed", err ?: "unknown")
        return ImageCodec.encode(bmp, maxDim, format, quality)
    }
}
