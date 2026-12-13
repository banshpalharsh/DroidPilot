package dev.droidpilot.agent

import dev.droidpilot.core.sys
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.R
import dev.droidpilot.relay.RelayState
import dev.droidpilot.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the relay connection while the agent is on.
 * Type specialUse (Android 14+): a user-started remote automation session does not fit the
 * other FGS types, and dataSync is capped at 6h/day on Android 15.
 */
class AgentService : LifecycleService() {

    override fun onCreate() {
        super.onCreate()
        val app = DroidPilotApp.instance
        startInForeground(buildNotification("Starting…"))
        _running.value = true
        app.log.info("Agent started")
        app.relay.start()
        lifecycleScope.launch {
            combine(app.relay.status, app.executor.running, app.settings.state) { st, running, s ->
                when {
                    s.agentPaused -> "Paused · commands are refused"
                    st.state == RelayState.CONNECTED && running > 0 -> "Connected · running $running task(s)"
                    st.state == RelayState.CONNECTED -> "Connected to relay · waiting for Claude"
                    st.state == RelayState.AUTH_FAILED -> "Relay rejected credentials · re-pair in the app"
                    st.state == RelayState.NOT_CONFIGURED -> "Not paired with a relay"
                    else -> "Reconnecting… ${st.detail}"
                }
            }.collect { text ->
                sys<NotificationManager>().notify(NOTIF_ID, buildNotification(text))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        DroidPilotApp.instance.relay.start() // no-op if already connecting; restarts after (re)registration
        return START_STICKY
    }

    override fun onDestroy() {
        val app = DroidPilotApp.instance
        app.relay.stop()
        app.executor.cancelAll()
        _running.value = false
        app.log.info("Agent stopped")
        super.onDestroy()
    }

    private fun startInForeground(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, AgentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, DroidPilotApp.CH_AGENT)
            .setSmallIcon(R.drawable.ic_stat_pilot)
            .setContentTitle("DroidPilot agent active")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "Stop agent", stop)
            .build()
    }

    companion object {
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "dev.droidpilot.action.STOP_AGENT"
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, AgentService::class.java))
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, AgentService::class.java)) }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val s = DroidPilotApp.instance.settings.current
        if (s.autoStartOnBoot && s.isRegistered) {
            runCatching { AgentService.start(context) }
                .onFailure { DroidPilotApp.instance.log.warn("Auto-start blocked by Android", it.message ?: "") }
        }
    }
}
