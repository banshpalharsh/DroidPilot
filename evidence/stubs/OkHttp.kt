@file:Suppress("unused", "UNUSED_PARAMETER")
package okhttp3
import java.io.Closeable
import java.util.concurrent.TimeUnit
class MediaType { companion object { fun String.toMediaType(): MediaType = MediaType() } }
abstract class RequestBody { companion object { fun String.toRequestBody(m: MediaType? = null): RequestBody = TODO() } }
abstract class ResponseBody : Closeable { abstract fun string(): String }
abstract class Response : Closeable { abstract val code: Int; abstract val body: ResponseBody?; abstract val isSuccessful: Boolean }
interface Call { fun execute(): Response }
class Request { class Builder { fun url(u: String) = this; fun header(n: String, v: String) = this; fun post(b: RequestBody) = this; fun build(): Request = Request() } }
interface WebSocket { fun send(text: String): Boolean; fun close(code: Int, reason: String?): Boolean; fun cancel() }
abstract class WebSocketListener {
    open fun onOpen(webSocket: WebSocket, response: Response) {}
    open fun onMessage(webSocket: WebSocket, text: String) {}
    open fun onClosing(webSocket: WebSocket, code: Int, reason: String) {}
    open fun onClosed(webSocket: WebSocket, code: Int, reason: String) {}
    open fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {}
}
class OkHttpClient {
    fun newCall(r: Request): Call = TODO(); fun newWebSocket(r: Request, l: WebSocketListener): WebSocket = TODO()
    class Builder { fun connectTimeout(t: Long, u: TimeUnit) = this; fun readTimeout(t: Long, u: TimeUnit) = this
        fun pingInterval(t: Long, u: TimeUnit) = this; fun retryOnConnectionFailure(b: Boolean) = this; fun build(): OkHttpClient = OkHttpClient() }
}
