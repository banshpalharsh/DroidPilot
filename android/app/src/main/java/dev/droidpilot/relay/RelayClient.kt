package dev.droidpilot.relay

import dev.droidpilot.core.sys
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import dev.droidpilot.BuildConfig
import dev.droidpilot.agent.ToolCatalog
import dev.droidpilot.agent.ToolExecutor
import dev.droidpilot.core.ActivityLog
import dev.droidpilot.core.SecureStore
import dev.droidpilot.core.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

enum class RelayState { NOT_CONFIGURED, IDLE, CONNECTING, CONNECTED, BACKOFF, AUTH_FAILED }

data class PairingCode(val code: String, val expiresAt: Long)

data class RelayStatus(
    val state: RelayState = RelayState.IDLE,
    val detail: String = "",
    val connectedSince: Long? = null,
    val lastMessageAt: Long? = null,
    val latencyMs: Long? = null,
    val attempt: Int = 0,
    val pairing: PairingCode? = null,
    val lastClaudeCallAt: Long? = null,
    val lastClaudeTool: String? = null,
    val relayVersion: String? = null,
    val remoteAudit: List<String> = emptyList(),
)

/**
 * Outbound, authenticated WebSocket to the relay. The phone never listens on a port.
 * Reconnects with capped exponential backoff + jitter, reacts to network changes, sends an
 * application heartbeat (also keeps free hosts such as Render awake) and lets OkHttp's ping
 * detect half-open sockets.
 */
class RelayClient(
    private val ctx: Context,
    private val settings: Settings,
    private val secure: SecureStore,
    private val log: ActivityLog,
    private val executor: ToolExecutor,
    private val scope: CoroutineScope,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val _status = MutableStateFlow(RelayStatus())
    val status: StateFlow<RelayStatus> = _status.asStateFlow()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var wanted = false
    private var loopJob: Job? = null
    private var hbJob: Job? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var wakeUp: (() -> Unit)? = null

    // ---------------- registration ----------------

    /** One-time registration using the relay's setup key. Stores the device credential in the Keystore-backed store. */
    suspend fun register(relayUrl: String, setupKey: String, name: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBase(relayUrl)
            val body = JSONObject().put("setup_key", setupKey).put("name", name).toString()
                .toRequestBody("application/json".toMediaType())
            http.newCall(Request.Builder().url("$base/api/device/register").post(body).build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (r.code == 403) error("Relay rejected the setup key")
                if (!r.isSuccessful) error("Relay returned HTTP ${r.code}: ${text.take(200)}")
                val j = JSONObject(text)
                secure.put(KEY_TOKEN, j.getString("device_token"))
                secure.put(KEY_TOKEN_TS, System.currentTimeMillis().toString())
                settings.update { it.copy(relayUrl = base, deviceId = j.getString("device_id"), deviceName = name) }
                log.security("Registered with relay", base)
                j.getString("mcp_url")
            }
        }
    }

    fun forget() {
        stop()
        secure.put(KEY_TOKEN, null)
        settings.update { it.copy(relayUrl = "", deviceId = "") }
        _status.value = RelayStatus(state = RelayState.NOT_CONFIGURED)
        log.security("Relay credentials removed from this phone")
    }

    // ---------------- lifecycle ----------------

    /** Idempotent: restarts the connect loop if it ended (e.g. not yet registered, or credential rejected). */
    @Synchronized
    fun start() {
        if (wanted && loopJob?.isActive == true) return
        wanted = true
        if (netCallback == null) registerNetworkCallback()
        loopJob = scope.launch { connectLoop() }
    }

    @Synchronized
    fun stop() {
        wanted = false
        loopJob?.cancel(); loopJob = null
        hbJob?.cancel(); hbJob = null
        ws?.close(1000, "agent stopped"); ws = null
        unregisterNetworkCallback()
        _status.update { it.copy(state = RelayState.IDLE, detail = "Stopped", connectedSince = null, pairing = null) }
    }

    private suspend fun connectLoop() {
        var attempt = 0
        while (wanted && scope.isActive) {
            val s = settings.current
            val token = secure.get(KEY_TOKEN)
            if (!s.isRegistered || token == null) {
                _status.update { it.copy(state = RelayState.NOT_CONFIGURED, detail = "Pair this phone with a relay first") }
                return
            }
            _status.update { it.copy(state = RelayState.CONNECTING, detail = "Connecting to ${s.relayUrl}", attempt = attempt) }
            val outcome = runSocket(s.relayUrl, token)
            if (!wanted) return
            when (outcome) {
                SocketOutcome.AUTH -> {
                    _status.update { it.copy(state = RelayState.AUTH_FAILED, detail = "Credential rejected or device revoked. Register again.", connectedSince = null) }
                    log.security("Relay rejected this device's credential")
                    return
                }
                SocketOutcome.WAS_CONNECTED -> attempt = 0
                SocketOutcome.FAILED -> attempt++
            }
            val backoff = min(60_000L, 1_000L shl min(attempt, 6)) + Random.nextLong(0, 1_000)
            _status.update { it.copy(state = RelayState.BACKOFF, detail = "Retry in ${backoff / 1000}s", connectedSince = null) }
            waitOrWake(backoff)
        }
    }

    private suspend fun waitOrWake(ms: Long) {
        val woke = kotlinx.coroutines.CompletableDeferred<Unit>()
        wakeUp = { woke.complete(Unit) }
        kotlinx.coroutines.withTimeoutOrNull(ms) { woke.await() }
        wakeUp = null
    }

    private enum class SocketOutcome { AUTH, WAS_CONNECTED, FAILED }

    private suspend fun runSocket(base: String, token: String): SocketOutcome {
        val done = kotlinx.coroutines.CompletableDeferred<SocketOutcome>()
        var opened = false
        val url = base.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/device/ws"
        val req = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                ws = webSocket
                _status.update { it.copy(state = RelayState.CONNECTED, detail = "Connected", connectedSince = System.currentTimeMillis(), lastMessageAt = System.currentTimeMillis()) }
                log.info("Connected to relay", base)
                webSocket.send(hello().toString())
                hbJob?.cancel()
                hbJob = scope.launch { heartbeat(webSocket) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                _status.update { it.copy(lastMessageAt = System.currentTimeMillis()) }
                val m = runCatching { JSONObject(text) }.getOrNull() ?: return
                onRelayMessage(webSocket, m)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish(webSocket, code, reason, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                finish(webSocket, response?.code ?: -1, t.message ?: t.javaClass.simpleName, response)
            }

            private fun finish(webSocket: WebSocket, code: Int, reason: String, response: Response?) {
                if (ws === webSocket) ws = null
                hbJob?.cancel()
                executor.cancelAll()
                val auth = code == 401 || code == 4001 || code == 4003
                if (opened) log.warn("Relay connection closed", "code=$code $reason")
                else log.warn("Relay connection failed", "code=$code $reason")
                done.complete(when { auth -> SocketOutcome.AUTH; opened -> SocketOutcome.WAS_CONNECTED; else -> SocketOutcome.FAILED })
            }
        }
        val socket = http.newWebSocket(req, listener)
        return try { done.await() } finally { socket.cancel() }
    }

    private suspend fun heartbeat(socket: WebSocket) {
        while (scope.isActive) {
            delay(25_000)
            val sent = socket.send(JSONObject().put("t", "hb").put("ts", System.currentTimeMillis()).toString())
            if (!sent) return
            val last = _status.value.lastMessageAt ?: 0
            if (System.currentTimeMillis() - last > 80_000) {
                log.warn("Relay silent for 80s, reconnecting")
                socket.cancel()
                return
            }
        }
    }

    private fun onRelayMessage(socket: WebSocket, m: JSONObject) {
        when (m.optString("t")) {
            "welcome" -> {
                _status.update { it.copy(relayVersion = m.optString("relayVersion")) }
                val issued = secure.get(KEY_TOKEN_TS)?.toLongOrNull() ?: 0
                if (System.currentTimeMillis() - issued > ROTATE_AFTER_MS) socket.send(JSONObject().put("t", "rotate_request").toString())
            }
            "hb_ack" -> {
                val ts = m.optLong("ts", 0)
                if (ts > 0) _status.update { it.copy(latencyMs = System.currentTimeMillis() - ts) }
            }
            "call" -> {
                val id = m.optString("id")
                val tool = m.optString("tool")
                _status.update { it.copy(lastClaudeCallAt = System.currentTimeMillis(), lastClaudeTool = tool) }
                executor.handleCall(id, tool, m.optJSONObject("args") ?: JSONObject(), m.optString("category"),
                    m.optLong("deadline", System.currentTimeMillis() + 30_000)) { frame -> socket.send(frame.toString()) }
            }
            "cancel" -> executor.cancel(m.optString("id"))
            "pair_code" -> {
                _status.update { it.copy(pairing = PairingCode(m.optString("code"), m.optLong("expiresAt"))) }
                log.security("Pairing code generated", "valid 5 minutes, single use")
            }
            "rotated" -> {
                secure.put(KEY_TOKEN, m.optString("token"))
                secure.put(KEY_TOKEN_TS, System.currentTimeMillis().toString())
                log.security("Device credential rotated")
            }
            "sessions_revoked" -> log.security("All Claude sessions for this phone were revoked")
            "status" -> {
                val audit = m.optJSONArray("audit") ?: JSONArray()
                val lines = (0 until audit.length()).mapNotNull { audit.optJSONObject(it) }.map {
                    "${java.text.DateFormat.getTimeInstance().format(java.util.Date(it.optLong("ts")))}  ${it.optString("kind")}  ${it.optJSONObject("detail")?.toString()?.take(120) ?: ""}"
                }
                _status.update { it.copy(remoteAudit = lines.reversed()) }
            }
        }
    }

    private fun hello(): JSONObject {
        val s = settings.current
        return JSONObject()
            .put("t", "hello").put("proto", 1).put("app", BuildConfig.VERSION_NAME)
            .put("tools", JSONArray(ToolCatalog.categories.keys.toList()))
            .put("info", JSONObject()
                .put("name", s.deviceName.ifBlank { Build.MODEL })
                .put("model", Build.MODEL).put("manufacturer", Build.MANUFACTURER)
                .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT))
    }

    // ---------------- user actions ----------------

    fun requestPairingCode(): Boolean = ws?.send(JSONObject().put("t", "pair_request").toString()) == true
    fun clearPairingCode() = _status.update { it.copy(pairing = null) }
    fun revokeClaudeSessions(): Boolean = ws?.send(JSONObject().put("t", "revoke_sessions").toString()) == true
    fun requestRemoteAudit(): Boolean = ws?.send(JSONObject().put("t", "status_request").toString()) == true
    fun rotateNow(): Boolean = ws?.send(JSONObject().put("t", "rotate_request").toString()) == true
    fun unregisterDevice(): Boolean {
        val ok = ws?.send(JSONObject().put("t", "unregister").toString()) == true
        if (ok) forget()
        return ok
    }

    // ---------------- network awareness ----------------

    private fun registerNetworkCallback() {
        val cm = ctx.sys<ConnectivityManager>()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (_status.value.state == RelayState.BACKOFF) wakeUp?.invoke()
            }
            override fun onLost(network: Network) {
                // Let ping/heartbeat detect the dead socket; nudge only if nothing is connected.
                if (_status.value.state != RelayState.CONNECTED) wakeUp?.invoke()
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb); netCallback = cb }
    }

    private fun unregisterNetworkCallback() {
        val cb = netCallback ?: return
        runCatching { ctx.sys<ConnectivityManager>().unregisterNetworkCallback(cb) }
        netCallback = null
    }

    companion object {
        private const val KEY_TOKEN = "device_token"
        private const val KEY_TOKEN_TS = "device_token_ts"
        private const val ROTATE_AFTER_MS = 7L * 24 * 3600 * 1000

        fun normalizeBase(input: String): String {
            var u = input.trim().trimEnd('/')
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            if (u.endsWith("/mcp")) u = u.removeSuffix("/mcp")
            return u
        }
    }
}
