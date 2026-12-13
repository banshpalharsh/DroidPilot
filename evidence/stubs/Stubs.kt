// Compile-time signature stubs used ONLY to type-check DroidPilot's non-Compose sources offline.
@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.core.app
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
class NotificationCompat {
    open class Style
    class BigTextStyle : Style() { fun bigText(cs: CharSequence?): BigTextStyle = this }
    class Builder(ctx: Context, channel: String) {
        fun setSmallIcon(i: Int) = this; fun setContentTitle(c: CharSequence?) = this; fun setContentText(c: CharSequence?) = this
        fun setStyle(s: Style?) = this; fun setPriority(p: Int) = this; fun setCategory(c: String?) = this
        fun setContentIntent(p: PendingIntent?) = this; fun addAction(i: Int, t: CharSequence?, p: PendingIntent?) = this
        fun setAutoCancel(b: Boolean) = this; fun setTimeoutAfter(ms: Long) = this; fun setOngoing(b: Boolean) = this
        fun setOnlyAlertOnce(b: Boolean) = this; fun setForegroundServiceBehavior(b: Int) = this; fun build(): Notification = TODO()
    }
    companion object { const val PRIORITY_HIGH = 1; const val CATEGORY_REMINDER = "reminder"; const val FOREGROUND_SERVICE_IMMEDIATE = 1 }
}
object ServiceCompat { @JvmStatic fun startForeground(s: Service, id: Int, n: Notification, type: Int) {} }
