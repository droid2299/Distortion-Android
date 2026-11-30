package app.myspoti.host.android

import android.content.Context
import android.net.http.HttpEngine
import android.net.http.HttpException
import android.net.http.UploadDataProvider
import android.net.http.UploadDataSink
import android.net.http.UrlRequest
import android.net.http.UrlResponseInfo
import androidx.annotation.RequiresApi
import okhttp3.Headers
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The platform's own HTTP stack (android.net.http, Cronet in the system since Android 14): the
 * first way a refused relayed command is sent again (see RelayRoutes). Chromium's network stack,
 * like the WebView's, without a new dependency.
 *
 * The request carries the headers the OkHttp relay sends, built in the same place, less
 * Accept-Encoding: this stack writes its own, as Chrome does, and decodes what it asked for. It
 * adds no "X-Requested-With" (that header is the WebView's own) and no cookie: the real Web
 * Player sends none to spclient.
 */
/** A body from memory (the platform has no ready-made one). */
@RequiresApi(34)
private class BytesUpload(private val bytes: ByteArray) : UploadDataProvider() {
    private var at = 0
    override fun getLength(): Long = bytes.size.toLong()
    override fun read(sink: UploadDataSink, buffer: ByteBuffer) {
        val n = minOf(buffer.remaining(), bytes.size - at)
        buffer.put(bytes, at, n)
        at += n
        sink.onReadSucceeded(false)
    }
    override fun rewind(sink: UploadDataSink) {
        at = 0
        sink.onRewindSucceeded()
    }
}

@RequiresApi(34)
internal object PlatformStack {
    private const val TIMEOUT_SECONDS = 30L
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024

    @Volatile private var engine: HttpEngine? = null
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "relay-platform").apply { isDaemon = true } }
    private val timeouts = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "relay-platform-timeout").apply { isDaemon = true } }

    private fun engine(context: Context): HttpEngine =
        engine ?: synchronized(this) { engine ?: HttpEngine.Builder(context).setEnableBrotli(true).build().also { engine = it } }

    fun fetch(
        context: Context,
        url: String,
        method: String,
        headers: Headers,
        sent: String?,
        done: (code: Int, headers: List<Pair<String, String>>, text: String, protocol: String, error: String?) -> Unit,
    ) {
        val out = ByteArrayOutputStream()
        val finished = AtomicBoolean(false)
        val activeRequest = AtomicReference<UrlRequest?>(null)
        val timer = AtomicReference<java.util.concurrent.ScheduledFuture<*>?>(null)
        fun finish(code: Int, respHeaders: List<Pair<String, String>>, text: String, protocol: String, error: String?) {
            if (!finished.compareAndSet(false, true)) return
            timer.getAndSet(null)?.cancel(false)
            done(code, respHeaders, text, protocol, error)
        }
        val callback = object : UrlRequest.Callback {
            override fun onRedirectReceived(request: UrlRequest, info: UrlResponseInfo, newLocationUrl: String) {
                request.cancel()
                finish(0, emptyList(), "", "", "redirect refused")
            }

            override fun onResponseStarted(request: UrlRequest, info: UrlResponseInfo) = request.read(ByteBuffer.allocateDirect(32 * 1024))

            override fun onReadCompleted(request: UrlRequest, info: UrlResponseInfo, buffer: ByteBuffer) {
                buffer.flip()
                val remaining = buffer.remaining()
                if (out.size() + remaining > MAX_RESPONSE_BYTES) {
                    request.cancel()
                    finish(0, emptyList(), "", "", "response too large")
                    return
                }
                val bytes = ByteArray(remaining)
                buffer.get(bytes)
                out.write(bytes)
                buffer.clear()
                request.read(buffer)
            }

            override fun onSucceeded(request: UrlRequest, info: UrlResponseInfo) =
                finish(info.httpStatusCode, info.headers.asList.map { it.key to it.value }, out.toString(Charsets.UTF_8.name()), info.negotiatedProtocol, null)

            override fun onFailed(request: UrlRequest, info: UrlResponseInfo?, error: HttpException) =
                finish(0, emptyList(), "", "", error.message ?: "failed")

            override fun onCanceled(request: UrlRequest, info: UrlResponseInfo?) = finish(0, emptyList(), "", "", "canceled")
        }
        runCatching {
            val builder = engine(context).newUrlRequestBuilder(url, executor, callback).setHttpMethod(method)
            headers.forEach { (name, value) -> if (!name.equals("Accept-Encoding", true)) builder.addHeader(name, value) }
            if (method != "GET" && method != "HEAD") {
                // This stack refuses a body without a type: the one a browser's fetch gives a string body.
                if (headers["Content-Type"] == null) builder.addHeader("Content-Type", "text/plain;charset=UTF-8")
                builder.setUploadDataProvider(BytesUpload((sent ?: "").toByteArray()), executor)
            }
            val req = builder.build()
            activeRequest.set(req)
            timer.set(timeouts.schedule({
                activeRequest.get()?.cancel()
                finish(0, emptyList(), "", "", "timeout")
            }, TIMEOUT_SECONDS, TimeUnit.SECONDS))
            req.start()
        }.onFailure { finish(0, emptyList(), "", "", it.message ?: "not sent") }
    }
}
