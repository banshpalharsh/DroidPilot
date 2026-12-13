package dev.droidpilot

import dev.droidpilot.core.sys
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import dev.droidpilot.agent.ConfirmationManager
import dev.droidpilot.agent.ToolExecutor
import dev.droidpilot.browser.BrowserEngine
import dev.droidpilot.core.ActivityLog
import dev.droidpilot.core.SecureStore
import dev.droidpilot.core.Settings
import dev.droidpilot.relay.RelayClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers

/** Manual dependency graph: small app, no DI framework needed. */
class DroidPilotApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var settings: Settings; private set
    lateinit var secure: SecureStore; private set
    lateinit var log: ActivityLog; private set
    lateinit var browser: BrowserEngine; private set
    lateinit var confirmations: ConfirmationManager; private set
    lateinit var executor: ToolExecutor; private set
    lateinit var relay: RelayClient; private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        secure = SecureStore(this)
        log = ActivityLog(this)
        createChannels()
        browser = BrowserEngine(this, settings, log)
        confirmations = ConfirmationManager(this, settings, log)
        executor = ToolExecutor(this, appScope)
        relay = RelayClient(this, settings, secure, log, executor, appScope)
    }

    private fun createChannels() {
        val nm = sys<NotificationManager>()
        nm.createNotificationChannel(NotificationChannel(CH_AGENT, "Agent running", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Persistent notification while DroidPilot accepts remote commands"
        })
        nm.createNotificationChannel(NotificationChannel(CH_CONFIRM, "Action approvals", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Sensitive actions requested by Claude that need your approval"
        })
        nm.createNotificationChannel(NotificationChannel(CH_CAPTURE, "Screen capture", NotificationManager.IMPORTANCE_LOW))
    }

    companion object {
        const val CH_AGENT = "agent"
        const val CH_CONFIRM = "confirm"
        const val CH_CAPTURE = "capture"
        lateinit var instance: DroidPilotApp; private set
    }
}
