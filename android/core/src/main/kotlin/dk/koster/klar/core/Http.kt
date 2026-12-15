package dk.koster.klar.core

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A request as URLRequest holds it: header names are case-insensitive, a set replaces. */
data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    fun withHeader(name: String, value: String): HttpRequest =
        copy(headers = LinkedHashMap(headers.filterKeys { !it.equals(name, ignoreCase = true) }).apply { put(name, value) })

    override fun equals(other: Any?): Boolean = other is HttpRequest && method == other.method && url == other.url &&
        headers == other.headers && (body?.contentEquals(other.body) ?: (other.body == null))

    override fun hashCode(): Int = ((method.hashCode() * 31 + url.hashCode()) * 31 + headers.hashCode()) * 31 + (body?.contentHashCode() ?: 0)

    val bodyText: String? get() = body?.toString(Charsets.UTF_8)
}

class HttpResponse(val code: Int, val body: ByteArray) {
    constructor(code: Int, text: String) : this(code, text.toByteArray(Charsets.UTF_8))
}

/**
 * One HTTP session: what a URLSession is in the Swift. It keeps its own cookies (Gigya needs
 * them) and a fresh one starts with none. [close] cancels whatever is still in flight
 * (`invalidateAndCancel`).
 */
interface HttpSession {
    suspend fun execute(request: HttpRequest): HttpResponse
    fun close()
}

/** Makes sessions; the client asks for a new one whenever it wants fresh connections or cookies. */
fun interface HttpSessionFactory {
    fun newSession(): HttpSession
}

/** The real thing: OkHttp with an in-memory cookie jar, like an ephemeral URLSession. */
class OkHttpSession(base: OkHttpClient = sharedBase) : HttpSession {
    private val client = base.newBuilder()
        .cookieJar(MemoryCookieJar())
        .build()

    override suspend fun execute(request: HttpRequest): HttpResponse {
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (k, v) -> builder.header(k, v) }
        // No media type on the body: the Content-Type header set by the caller (and signed or not
        // as the Swift does) is the one that goes out.
        val body = request.body?.toRequestBody(null)
            ?: if (request.method == "POST" || request.method == "PUT") ByteArray(0).toRequestBody(null) else null
        builder.method(request.method, body)
        val call = client.newCall(builder.build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use { HttpResponse(it.code, it.body.bytes()) } }
                    result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
                }
            })
        }
    }

    override fun close() {
        client.dispatcher.cancelAll()
    }

    companion object {
        /** Shares one connection pool and thread pool; each session still gets its own cookies. */
        val sharedBase: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                // A whole request, start to finish: one that hangs (often one the phone suspended mid-way)
                // must end, or everything waiting on it waits too.
                .callTimeout(40, TimeUnit.SECONDS)
                .build()
        }

        val factory = HttpSessionFactory { OkHttpSession() }
    }
}

private class MemoryCookieJar : CookieJar {
    private val cookies = mutableListOf<Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        for (cookie in cookies) {
            this.cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
            this.cookies += cookie
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt < now }
        return cookies.filter { it.matches(url) }
    }
}
