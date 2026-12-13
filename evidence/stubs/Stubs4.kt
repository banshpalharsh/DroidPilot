@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.activity
import android.app.Activity
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
open class ComponentActivity : Activity() {
    fun <I, O> registerForActivityResult(c: ActivityResultContract<I, O>, cb: ActivityResultCallback<O>): ActivityResultLauncher<I> = TODO()
}
