@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.webkit
import android.webkit.WebView
object WebViewFeature { const val DOCUMENT_START_SCRIPT = "DOCUMENT_START_SCRIPT"; @JvmStatic fun isFeatureSupported(f: String): Boolean = true }
interface ScriptHandler { fun remove() }
object WebViewCompat { @JvmStatic fun addDocumentStartJavaScript(w: WebView, script: String, rules: Set<String>): ScriptHandler = TODO() }
