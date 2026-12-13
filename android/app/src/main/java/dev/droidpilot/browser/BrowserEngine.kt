package dev.droidpilot.browser

import dev.droidpilot.core.sys
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.droidpilot.BuildConfig
import dev.droidpilot.agent.Content
import dev.droidpilot.agent.ToolException
import dev.droidpilot.capture.ImageCodec
import dev.droidpilot.core.ActivityLog
import dev.droidpilot.core.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

data class ConsoleEntry(val ts: Long, val level: String, val message: String, val source: String?, val line: Int)
data class NetEntry(
    val ts: Long, val url: String, val method: String, val mainFrame: Boolean,
    val requestHeaders: Map<String, String>, var status: Int? = null, var error: String? = null,
)
data class TabInfo(val id: Int, val url: String, val title: String, val loading: Boolean, val progress: Int)
data class HistoryItem(val url: String, val title: String, val ts: Long)

class BrowserTab(val id: Int, val webView: WebView, val wrapper: MutableContextWrapper) {
    val console = ArrayDeque<ConsoleEntry>()
    val network = ArrayDeque<NetEntry>()
    @Volatile var url: String = ""
    @Volatile var title: String = ""
    @Volatile var loading = false
    @Volatile var progress = 0
    @Volatile var pageLoad: CompletableDeferred<Unit>? = null
    @Volatile var erudaReady = false
}

/**
 * DroidPilot's own browser: one or more WebView tabs that exist even when no Activity is showing
 * (headless, manually laid out), and are re-parented into BrowserActivity when it is open.
 * Inspection works only here: never in Chrome or other apps' WebViews.
 */
class BrowserEngine(private val app: Context, private val settings: Settings, private val log: ActivityLog) {
    private val tabs = ArrayList<BrowserTab>()
    private val byView = ConcurrentHashMap<WebView, BrowserTab>()
    private var nextId = 1
    private var host: FrameLayout? = null
    private val prefs = app.getSharedPreferences("dp_browser", Context.MODE_PRIVATE)

    private val _tabsInfo = MutableStateFlow<List<TabInfo>>(emptyList())
    val tabsInfo: StateFlow<List<TabInfo>> = _tabsInfo.asStateFlow()
    private val _activeId = MutableStateFlow(0)
    val activeId: StateFlow<Int> = _activeId.asStateFlow()
    /** Bumped whenever console/network buffers change, for the inspector screens. */
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()
    private val _remoteActiveAt = MutableStateFlow(0L)
    val remoteActiveAt: StateFlow<Long> = _remoteActiveAt.asStateFlow()
    private val _history = MutableStateFlow(loadList("history"))
    val history: StateFlow<List<HistoryItem>> = _history.asStateFlow()
    private val _bookmarks = MutableStateFlow(loadList("bookmarks"))
    val bookmarks: StateFlow<List<HistoryItem>> = _bookmarks.asStateFlow()

    private val hookJs: String by lazy { app.assets.open("droidpilot/hook.js").bufferedReader().use { it.readText() } }
    private val erudaJs: String by lazy { app.assets.open("eruda/eruda.js").bufferedReader().use { it.readText() } }

    val hasHost: Boolean get() = host != null

    fun markRemote() { _remoteActiveAt.value = System.currentTimeMillis() }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    // ---------------- tabs & hosting ----------------

    fun activeTab(): BrowserTab? = tabs.firstOrNull { it.id == _activeId.value }

    suspend fun ensureTab(): BrowserTab = activeTab() ?: newTab(null)

    suspend fun newTab(url: String?): BrowserTab = main {
        val wrapper = MutableContextWrapper(app)
        val wv = WebView(wrapper)
        val tab = BrowserTab(nextId++, wv, wrapper)
        configure(tab)
        tabs += tab
        byView[wv] = tab
        _activeId.value = tab.id
        layoutHeadless(wv)
        show(tab)
        publishTabs()
        if (!url.isNullOrBlank()) wv.loadUrl(normalizeUrl(url))
        tab
    }

    suspend fun switchTo(id: Int) = main {
        val t = tabs.firstOrNull { it.id == id } ?: return@main
        _activeId.value = t.id
        show(t)
        publishTabs()
    }

    suspend fun closeTab(id: Int) = main {
        val t = tabs.firstOrNull { it.id == id } ?: return@main
        tabs.remove(t); byView.remove(t.webView)
        (t.webView.parent as? ViewGroup)?.removeView(t.webView)
        t.webView.destroy()
        if (_activeId.value == id) _activeId.value = tabs.lastOrNull()?.id ?: 0
        activeTab()?.let { show(it) }
        publishTabs()
    }

    /** Called by BrowserActivity: returns the container that displays the active tab. */
    fun attachHost(activityContext: Context): FrameLayout {
        val container = FrameLayout(activityContext)
        host = container
        tabs.forEach { it.wrapper.baseContext = activityContext }
        activeTab()?.let { show(it) }
        return container
    }

    fun detachHost() {
        val h = host ?: return
        h.removeAllViews()
        host = null
        tabs.forEach { it.wrapper.baseContext = app; layoutHeadless(it.webView) }
    }

    private fun show(tab: BrowserTab) {
        val h = host ?: return
        (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
        h.removeAllViews()
        h.addView(tab.webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun layoutHeadless(wv: WebView) {
        if (wv.parent != null) return
        val dm = app.resources.displayMetrics
        val w = dm.widthPixels.coerceAtLeast(720)
        val h = dm.heightPixels.coerceAtLeast(1280)
        wv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        wv.layout(0, 0, w, h)
    }

    private fun publishTabs() {
        _tabsInfo.value = tabs.map { TabInfo(it.id, it.url, it.title, it.loading, it.progress) }
    }

    // ---------------- configuration ----------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(tab: BrowserTab) {
        val wv = tab.webView
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        wv.setBackgroundColor(Color.WHITE)
        wv.settings.apply {
            javaScriptEnabled = settings.current.browserJavascript
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
        }
        applyUserAgent(wv)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, hookJs, setOf("*"))
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(cm: ConsoleMessage): Boolean {
                val t = byView[wv] ?: return false
                synchronized(t.console) {
                    t.console.addLast(ConsoleEntry(System.currentTimeMillis(), cm.messageLevel().name.lowercase(), cm.message(), cm.sourceId(), cm.lineNumber()))
                    while (t.console.size > MAX_CONSOLE) t.console.removeFirst()
                }
                _revision.update { it + 1 }
                return false
            }
            override fun onProgressChanged(view: WebView, newProgress: Int) { tab.progress = newProgress; publishTabs() }
            override fun onReceivedTitle(view: WebView, title: String?) { tab.title = title.orEmpty(); publishTabs() }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme?.lowercase()
                if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data" || scheme == "blob") return false
                log.warn("Browser blocked navigation to external scheme", request.url.toString().take(200))
                return true // never hand intent:/tel:/market: links from untrusted pages to other apps
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val t = byView[view] ?: return null
                val e = NetEntry(System.currentTimeMillis(), request.url.toString(), request.method ?: "GET", request.isForMainFrame,
                    request.requestHeaders?.toMap().orEmpty())
                synchronized(t.network) {
                    t.network.addLast(e)
                    while (t.network.size > MAX_NETWORK) t.network.removeFirst()
                }
                _revision.update { it + 1 }
                return null // observe only; the WebView performs the request itself
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                val t = byView[view] ?: return
                val url = request.url.toString()
                synchronized(t.network) { t.network.lastOrNull { it.url == url && it.status == null }?.status = errorResponse.statusCode }
                _revision.update { it + 1 }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                val t = byView[view] ?: return
                val url = request.url.toString()
                synchronized(t.network) { t.network.lastOrNull { it.url == url }?.error = "${error.errorCode}: ${error.description}" }
                if (request.isForMainFrame) {
                    synchronized(t.console) { t.console.addLast(ConsoleEntry(System.currentTimeMillis(), "error", "[navigation] ${error.description} ($url)", url, 0)) }
                }
                _revision.update { it + 1 }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                tab.url = url.orEmpty(); tab.loading = true; tab.erudaReady = false
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && settings.current.browserJavascript) {
                    view.evaluateJavascript(hookJs, null)
                }
                publishTabs()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                tab.url = url.orEmpty(); tab.loading = false; tab.title = view.title.orEmpty()
                tab.pageLoad?.takeIf { !it.isCompleted }?.complete(Unit)
                if (!url.isNullOrBlank() && url.startsWith("http")) addHistory(url, tab.title)
                if (settings.current.erudaAutoInject && settings.current.browserJavascript && host != null) {
                    view.evaluateJavascript(erudaLoader(), null)
                    tab.erudaReady = true
                }
                publishTabs()
            }
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (host == null) {
                log.security("Blocked background download", url.take(200))
                return@setDownloadListener
            }
            runCatching {
                val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
                val req = DownloadManager.Request(Uri.parse(url))
                    .setMimeType(mimeType)
                    .addRequestHeader("User-Agent", userAgent)
                    .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                app.sys<DownloadManager>().enqueue(req)
                log.action("Download started", name)
            }.onFailure { log.error("Download failed", it.message ?: "") }
        }
    }

    private fun applyUserAgent(wv: WebView) {
        val base = WebSettings.getDefaultUserAgent(app)
        wv.settings.userAgentString = if (settings.current.desktopUserAgent) {
            val chrome = Regex("Chrome/[\\d.]+").find(base)?.value ?: "Chrome/131.0.0.0"
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
        } else base
        wv.settings.useWideViewPort = true
        wv.settings.loadWithOverviewMode = settings.current.desktopUserAgent
    }

    /** Re-apply JS / UA toggles to every tab after the user changes them. */
    suspend fun applySettings() = main {
        tabs.forEach {
            it.webView.settings.javaScriptEnabled = settings.current.browserJavascript
            applyUserAgent(it.webView)
        }
    }

    // ---------------- navigation ----------------

    suspend fun navigate(url: String, timeoutMs: Long): Map<String, Any?> {
        val tab = ensureTab()
        markRemote()
        val target = normalizeUrl(url)
        val scheme = Uri.parse(target).scheme
        if (scheme != "http" && scheme != "https") throw ToolException("invalid_argument", "Only http(s) URLs can be opened")
        synchronized(tab.console) { tab.console.clear() }
        synchronized(tab.network) { tab.network.clear() }
        val d = CompletableDeferred<Unit>()
        tab.pageLoad = d
        val t0 = System.currentTimeMillis()
        main { tab.webView.loadUrl(target) }
        val finished = withTimeoutOrNull(timeoutMs) { d.await() } != null
        return mapOf("ok" to finished, "url" to tab.url, "title" to tab.title, "ms" to (System.currentTimeMillis() - t0),
            "timed_out" to (!finished).takeIf { it }, "visible" to (host != null))
    }

    suspend fun goBack(): Boolean = main {
        val wv = activeTab()?.webView ?: return@main false
        if (wv.canGoBack()) { wv.goBack(); true } else false
    }

    suspend fun goForward(): Boolean = main {
        val wv = activeTab()?.webView ?: return@main false
        if (wv.canGoForward()) { wv.goForward(); true } else false
    }

    suspend fun reload(timeoutMs: Long): Boolean {
        val tab = activeTab() ?: throw ToolException("no_tab", "Browser has no open tab. Use browser_open first.")
        val d = CompletableDeferred<Unit>()
        tab.pageLoad = d
        main { tab.webView.reload() }
        return withTimeoutOrNull(timeoutMs) { d.await() } != null
    }

    suspend fun loadInUi(input: String) {
        val tab = ensureTab()
        main { tab.webView.loadUrl(normalizeUrl(input)) }
    }

    // ---------------- JavaScript ----------------

    private fun requireJs() {
        if (!settings.current.browserJavascript) throw ToolException("javascript_disabled", "JavaScript is disabled in DroidPilot's browser settings.")
    }

    /** Raw evaluateJavascript: returns the JSON-encoded completion value (or "null"). */
    suspend fun rawEval(script: String): String {
        val tab = activeTab() ?: throw ToolException("no_tab", "Browser has no open tab. Use browser_open or browser_navigate first.")
        return withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                tab.webView.evaluateJavascript(script) { r -> if (cont.isActive) cont.resume(r ?: "null") }
            }
        }
    }

    /** Runs a JS snippet that returns a string (usually JSON.stringify(...)) and returns that string. */
    suspend fun evalString(script: String): String? {
        requireJs()
        val raw = rawEval(script)
        if (raw == "null" || raw.isBlank()) return null
        return runCatching { JSONArray("[$raw]").getString(0) }.getOrNull()
    }

    /**
     * Evaluates user JavaScript with Promise support, without a native bridge: the result is
     * parked in a random window property and polled.
     */
    suspend fun evaluate(script: String, asFunction: Boolean, timeoutMs: Long): JSONObject {
        requireJs()
        markRemote()
        val key = "__dp_" + UUID.randomUUID().toString().replace("-", "")
        val body = if (asFunction) script else "return (\n$script\n);"
        val launched = evalString(asyncWrapper(key, body)) == "started"
        if (!launched) {
            if (asFunction) throw ToolException("js_syntax_error", "Script did not parse. Check syntax (function-body mode).")
            // Not a single expression: run as a plain program and return its completion value (no Promise awaiting).
            val raw = rawEval(script)
            return JSONObject().put("ok", true).put("mode", "program").put("value", runCatching { JSONArray("[$raw]").get(0) }.getOrDefault(raw))
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        var wait = 30L
        while (System.currentTimeMillis() < deadline) {
            val res = evalString("(function(){var r=window['$key'];if(r&&r.done){try{delete window['$key']}catch(e){};return JSON.stringify(r)}return null})()")
            if (res != null) {
                val r = JSONObject(res)
                return if (r.optBoolean("ok")) JSONObject().put("ok", true).put("type", r.optString("t")).put("value", r.opt("v") ?: JSONObject.NULL)
                else throw ToolException("js_exception", r.optString("e").take(4000))
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(250)
        }
        throw ToolException("timeout", "Script still pending after ${timeoutMs}ms (unresolved Promise?)")
    }

    private fun asyncWrapper(key: String, body: String) = """
(function(){
  var K='$key';
  function ser(v){
    var t = v === null ? 'null' : Array.isArray(v) ? 'array' : typeof v;
    if (v === undefined) return {t:'undefined', v:null};
    if (typeof v === 'function') return {t:'function', v:String(v).slice(0,2000)};
    if (typeof Node !== 'undefined' && v instanceof Node) return {t:'node', v:(v.outerHTML||v.textContent||'').slice(0,20000)};
    if (v instanceof Error) return {t:'error', v:String(v.stack||v)};
    if (typeof Map !== 'undefined' && v instanceof Map) v = Object.fromEntries(v);
    if (typeof Set !== 'undefined' && v instanceof Set) v = Array.from(v);
    try {
      var seen = new WeakSet();
      var s = JSON.stringify(v, function(k, x){ if (x && typeof x === 'object'){ if (seen.has(x)) return '[circular]'; seen.add(x);} if (typeof x === 'bigint') return String(x)+'n'; return x; });
      if (s && s.length > 400000) return {t:t, v:s.slice(0,400000)+'…[truncated]'};
      return {t:t, v: s === undefined ? null : JSON.parse(s)};
    } catch(e) { return {t:t, v:String(v)}; }
  }
  window[K] = {done:false};
  Promise.resolve().then(function(){ return (async function(){
$body
  })(); }).then(function(v){ var s=ser(v); window[K]={done:true, ok:true, t:s.t, v:s.v}; },
                function(e){ window[K]={done:true, ok:false, e:String((e&&e.stack)||e)}; });
  return 'started';
})()
""".trimIndent()

    // ---------------- Eruda ----------------

    /** Loads the bundled upstream Eruda build. UMD globals are shadowed so AMD/CommonJS pages still get window.eruda. */
    private fun erudaLoader(): String = """
(function(){
  if (!window.eruda) { (function(define, module, exports){
$erudaJs
  }).call(window); }
  if (window.eruda && !window.__dpErudaInit) {
    eruda.init({ useShadowDom: true, autoScale: true, defaults: { theme: 'Dark', displaySize: 55, transparency: 0.97 } });
    window.__dpErudaInit = true;
  }
  return !!window.__dpErudaInit;
})()
""".trimIndent()

    suspend fun ensureEruda(): Boolean {
        requireJs()
        val tab = activeTab() ?: throw ToolException("no_tab", "Open a page first (browser_open / browser_navigate)")
        val ok = rawEval(erudaLoader()) == "true"
        tab.erudaReady = ok
        if (!ok) throw ToolException("eruda_failed", "Eruda could not initialise on this page (a strict Content-Security-Policy can block it).")
        return ok
    }

    // ---------------- buffers ----------------

    fun console(): List<ConsoleEntry> = activeTab()?.let { t -> synchronized(t.console) { t.console.toList() } }.orEmpty()
    fun network(): List<NetEntry> = activeTab()?.let { t -> synchronized(t.network) { t.network.toList() } }.orEmpty()
    fun clearConsole() { activeTab()?.let { t -> synchronized(t.console) { t.console.clear() } }; _revision.update { it + 1 } }
    fun clearNetwork() { activeTab()?.let { t -> synchronized(t.network) { t.network.clear() } }; _revision.update { it + 1 } }

    // ---------------- screenshot ----------------

    suspend fun screenshot(fullPage: Boolean, maxDim: Int, format: String): Content.Image {
        val tab = activeTab() ?: throw ToolException("no_tab", "Browser has no open tab")
        val bmp = main {
            val wv = tab.webView
            if (wv.width <= 0 || wv.height <= 0) layoutHeadless(wv)
            val w = wv.width
            val viewportH = wv.height
            val contentH = (wv.contentHeight * app.resources.displayMetrics.density).toInt()
            val h = if (fullPage) contentH.coerceIn(viewportH, 8000) else viewportH
            val attached = wv.parent != null
            if (fullPage && h != viewportH) {
                wv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                wv.layout(0, 0, w, h)
            }
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            if (!fullPage) c.translate(-wv.scrollX.toFloat(), -wv.scrollY.toFloat())
            wv.draw(c)
            if (fullPage && h != viewportH) {
                if (attached) wv.requestLayout() else { wv.layout(0, 0, 0, 0); layoutHeadless(wv) }
            }
            b
        }
        return ImageCodec.encode(bmp, maxDim, format, 80)
    }

    // ---------------- data ----------------

    suspend fun clearData(cookies: Boolean, cache: Boolean, storage: Boolean, history: Boolean) = main {
        if (cookies) { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() }
        if (cache) tabs.forEach { it.webView.clearCache(true) }
        if (storage) WebStorage.getInstance().deleteAllData()
        if (history) {
            tabs.forEach { it.webView.clearHistory() }
            _history.value = emptyList(); saveList("history", emptyList())
        }
    }

    fun addBookmark(url: String, title: String) {
        if (_bookmarks.value.any { it.url == url }) return
        _bookmarks.value = listOf(HistoryItem(url, title, System.currentTimeMillis())) + _bookmarks.value
        saveList("bookmarks", _bookmarks.value)
    }

    fun removeBookmark(url: String) {
        _bookmarks.value = _bookmarks.value.filterNot { it.url == url }
        saveList("bookmarks", _bookmarks.value)
    }

    private fun addHistory(url: String, title: String) {
        val list = listOf(HistoryItem(url, title, System.currentTimeMillis())) + _history.value.filterNot { it.url == url }
        _history.value = list.take(200)
        saveList("history", _history.value)
    }

    private fun loadList(key: String): List<HistoryItem> = runCatching {
        val a = JSONArray(prefs.getString(key, "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> HistoryItem(o.getString("u"), o.optString("t"), o.optLong("ts")) } }
    }.getOrDefault(emptyList())

    private fun saveList(key: String, list: List<HistoryItem>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("u", it.url).put("t", it.title).put("ts", it.ts)) }
        prefs.edit().putString(key, a.toString()).apply()
    }

    companion object {
        private const val MAX_CONSOLE = 1000
        private const val MAX_NETWORK = 1500

        fun normalizeUrl(input: String): String {
            val s = input.trim()
            return when {
                s.startsWith("http://") || s.startsWith("https://") || s.startsWith("about:") -> s
                s.contains(' ') || !s.contains('.') -> "https://duckduckgo.com/?q=" + Uri.encode(s)
                else -> "https://$s"
            }
        }
    }
}
