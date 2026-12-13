@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.lifecycle
import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
interface LifecycleOwner
abstract class LifecycleService : Service(), LifecycleOwner {
    override fun onBind(intent: Intent): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = 0
}
val LifecycleOwner.lifecycleScope: CoroutineScope get() = TODO()
