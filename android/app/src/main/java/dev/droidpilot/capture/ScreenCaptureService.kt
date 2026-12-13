package dev.droidpilot.capture

import dev.droidpilot.core.sys
import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * MediaProjection capture session. Android 14+ rules implemented:
 *  - the service enters the foreground with type mediaProjection BEFORE getMediaProjection();
 *  - each consent Intent is used once; a stopped projection needs fresh consent;
 *  - a MediaProjection.Callback is registered before createVirtualDisplay();
 *  - full-display capture is requested with MediaProjectionConfig.createConfigForDefaultDisplay() (API 34+).
 * Structure adapted from AndroidAgentBridge's ScreenCaptureService (MIT, Pluginslab).
 */
class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private val lock = Any()
    private var held: Image? = null
    private var width = 0
    private var height = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val n = notification()
                ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                val code = intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED)
                val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
                if (data == null || !setup(code, data)) stopSelf()
            }
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun setup(code: Int, data: Intent): Boolean = try {
        val mpm = sys<MediaProjectionManager>()
        val mp = mpm.getMediaProjection(code, data) ?: error("getMediaProjection returned null")
        projection = mp
        val t = HandlerThread("dp-capture").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                DroidPilotApp.instance.log.info("Screen capture session ended")
                stopSelf()
            }
        }, handler)
        val bounds = sys<WindowManager>().maximumWindowMetrics.bounds
        width = bounds.width(); height = bounds.height()
        val dpi = resources.displayMetrics.densityDpi
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ rd ->
            val img = runCatching { rd.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            synchronized(lock) { held?.close(); held = img }
        }, handler)
        reader = r
        display = mp.createVirtualDisplay("DroidPilotCapture", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
        instance = this
        _active.value = true
        DroidPilotApp.instance.log.security("Screen capture session started (MediaProjection)")
        true
    } catch (e: Exception) {
        DroidPilotApp.instance.log.error("MediaProjection setup failed", e.message ?: "")
        false
    }

    /** Copy of the most recent frame, or null if none has arrived yet. Caller owns the bitmap. */
    fun latestFrame(): Bitmap? = synchronized(lock) {
        val img = held ?: return null
        val plane = img.planes[0]
        val rowPadding = plane.rowStride - plane.pixelStride * width
        val raw = Bitmap.createBitmap(width + rowPadding / plane.pixelStride, height, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        raw.copyPixelsFromBuffer(plane.buffer)
        if (raw.width == width) raw else Bitmap.createBitmap(raw, 0, 0, width, height).also { raw.recycle() }
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(this, 3, Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, DroidPilotApp.CH_CAPTURE)
            .setSmallIcon(R.drawable.ic_stat_pilot)
            .setContentTitle("DroidPilot can capture your screen")
            .setContentText("Screenshots are sent to Claude only when it asks. Tap Stop to end.")
            .setOngoing(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    override fun onDestroy() {
        synchronized(lock) { held?.close(); held = null }
        runCatching { display?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.stop() }
        thread?.quitSafely()
        display = null; reader = null; projection = null; thread = null
        instance = null
        _active.value = false
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 2
        const val ACTION_START = "dev.droidpilot.capture.START"
        const val ACTION_STOP = "dev.droidpilot.capture.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        @Volatile var instance: ScreenCaptureService? = null; private set
        private val _active = MutableStateFlow(false)
        val active: StateFlow<Boolean> = _active.asStateFlow()

        fun stop(ctx: Context) { ctx.startService(Intent(ctx, ScreenCaptureService::class.java).setAction(ACTION_STOP)) }
    }
}

/** Transparent activity that shows Android's MediaProjection consent dialog. */
class CaptureRequestActivity : ComponentActivity() {
    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == RESULT_OK && data != null) {
            startForegroundService(Intent(this, ScreenCaptureService::class.java)
                .setAction(ScreenCaptureService.ACTION_START)
                .putExtra(ScreenCaptureService.EXTRA_CODE, res.resultCode)
                .putExtra(ScreenCaptureService.EXTRA_DATA, data))
            pending?.complete(true)
        } else {
            pending?.complete(false)
        }
        pending = null
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val mpm = sys<MediaProjectionManager>()
        val intent = if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        launcher.launch(intent)
    }

    companion object {
        @Volatile var pending: CompletableDeferred<Boolean>? = null
    }
}
