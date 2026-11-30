package com.music.spotui.data

import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Shared HTTP client pool and coroutine helpers for `:app`.
 *
 * Feature callers derive their own timeouts/redirect policies via [client]`newBuilder()`
 * (with [DataSaver.interceptor] attached) or [rawClient]`newBuilder()` (without Data Saver,
 * e.g. user-initiated APK downloads or local-LAN pairing), sharing one connection pool and
 * dispatcher thread pool across the app.
 */
object AppHttp {
    /** Base client without Data Saver (shared connection pool & dispatcher). */
    val rawClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** Shared client with [DataSaver.interceptor] attached. */
    val client: OkHttpClient by lazy {
        rawClient.newBuilder()
            .addInterceptor(DataSaver.interceptor)
            .build()
    }

    /** Shared logging [CoroutineExceptionHandler] for app-wide singleton scopes. */
    fun exceptionHandler(tag: String): CoroutineExceptionHandler = CoroutineExceptionHandler { _, e ->
        runCatching { Log.e(tag, "Unhandled coroutine exception: ${e.javaClass.simpleName}: ${e.message}", e) }
        runCatching { app.myspoti.host.android.Logbook.log("$tag: unhandled ${e.javaClass.simpleName}: ${e.message?.take(120)}") }
    }

    /** Creates a supervised [CoroutineScope] with [exceptionHandler] attached. */
    fun appScope(tag: String, dispatcher: CoroutineDispatcher = Dispatchers.IO): CoroutineScope =
        CoroutineScope(SupervisorJob() + dispatcher + exceptionHandler(tag))

    /** Safe main-thread check that returns `false` on pure JVM unit tests where Android Looper is absent. */
    fun isMainThread(): Boolean = runCatching {
        val main = Looper.getMainLooper()
        main != null && Looper.myLooper() == main
    }.getOrDefault(false)
}

/**
 * Like [runCatching], but never swallows coroutine [CancellationException].
 */
inline fun <T> suspendRunCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Result.failure(t)
}
