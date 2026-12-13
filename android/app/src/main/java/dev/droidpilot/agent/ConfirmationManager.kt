package dev.droidpilot.agent

import dev.droidpilot.core.sys
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.R
import dev.droidpilot.core.ActivityLog
import dev.droidpilot.core.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class PendingConfirmation(
    val id: String,
    val tool: String,
    val category: Category,
    val title: String,
    val summary: String,
    val consequence: String?,
    val createdAt: Long,
    val expiresAt: Long,
)

enum class ConfirmOutcome { APPROVED, DENIED, TIMEOUT }

/**
 * Human-in-the-loop approvals for SENSITIVE / DESTRUCTIVE actions. Approval happens only in
 * [ConfirmationActivity] on an unlocked phone; the notification can only deny. The agent's own
 * accessibility gestures are refused on DroidPilot windows (see UiTools.assertNotOwnUi), so Claude
 * cannot approve its own request.
 */
class ConfirmationManager(private val ctx: Context, private val settings: Settings, private val log: ActivityLog) {
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val _pending = MutableStateFlow<List<PendingConfirmation>>(emptyList())
    val pending: StateFlow<List<PendingConfirmation>> = _pending.asStateFlow()

    suspend fun request(tool: String, category: Category, title: String, summary: String, consequence: String?): ConfirmOutcome {
        val timeoutMs = settings.current.confirmTimeoutSec * 1000L
        val p = PendingConfirmation(UUID.randomUUID().toString(), tool, category, title, summary, consequence,
            System.currentTimeMillis(), System.currentTimeMillis() + timeoutMs)
        val d = CompletableDeferred<Boolean>()
        waiters[p.id] = d
        _pending.value = _pending.value + p
        log.security("Approval requested: $title", summary)
        notify(p)
        launchActivity(p)
        val result = try {
            withTimeoutOrNull(timeoutMs) { d.await() }
        } finally {
            waiters.remove(p.id)
            _pending.value = _pending.value.filterNot { it.id == p.id }
            ctx.sys<NotificationManager>().cancel(notifId(p.id))
        }
        val outcome = when (result) { true -> ConfirmOutcome.APPROVED; false -> ConfirmOutcome.DENIED; null -> ConfirmOutcome.TIMEOUT }
        log.security("Approval ${outcome.name.lowercase()}: $title")
        return outcome
    }

    /** Returns false if the approval was refused because the device is locked. */
    fun resolve(id: String, approved: Boolean): Boolean {
        if (approved) {
            val km = ctx.sys<KeyguardManager>()
            if (km.isKeyguardLocked) return false
        }
        waiters[id]?.complete(approved)
        return true
    }

    private fun launchActivity(p: PendingConfirmation) {
        // Allowed from the background while our AccessibilityService is bound (BAL exemption);
        // otherwise the high-priority notification is the entry point.
        runCatching {
            ctx.startActivity(Intent(ctx, ConfirmationActivity::class.java)
                .putExtra(ConfirmationActivity.EXTRA_ID, p.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
    }

    private fun notify(p: PendingConfirmation) {
        val open = PendingIntent.getActivity(ctx, notifId(p.id),
            Intent(ctx, ConfirmationActivity::class.java).putExtra(ConfirmationActivity.EXTRA_ID, p.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val deny = PendingIntent.getBroadcast(ctx, notifId(p.id) + 1,
            Intent(ctx, ConfirmationReceiver::class.java).setAction(ConfirmationReceiver.ACTION_DENY).putExtra(ConfirmationActivity.EXTRA_ID, p.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, DroidPilotApp.CH_CONFIRM)
            .setSmallIcon(R.drawable.ic_stat_pilot)
            .setContentTitle("Approve: ${p.title}")
            .setContentText(p.summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(p.summary + (p.consequence?.let { "\n\n$it" } ?: "")))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .addAction(0, "Review", open)
            .addAction(0, "Deny", deny)
            .setAutoCancel(true)
            .setTimeoutAfter(p.expiresAt - p.createdAt)
            .build()
        runCatching { ctx.sys<NotificationManager>().notify(notifId(p.id), n) }
    }

    private fun notifId(id: String) = 10_000 + (id.hashCode() and 0x3fff) * 2
}

class ConfirmationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_DENY) {
            val id = intent.getStringExtra(ConfirmationActivity.EXTRA_ID) ?: return
            DroidPilotApp.instance.confirmations.resolve(id, false)
        }
    }
    companion object { const val ACTION_DENY = "dev.droidpilot.action.DENY" }
}
