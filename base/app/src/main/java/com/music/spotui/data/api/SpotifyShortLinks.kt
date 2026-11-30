package com.music.spotui.data.api

import com.music.spotui.data.DataSaver
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Bounded, host-validated resolver for Spotify short links (`spotify.link` and `spoti.fi`).
 * Prevents SSRF from crafted QR codes / intents, respects Data Saver, and caps response body reads.
 */
internal object SpotifyShortLinks {
    private const val MAX_HOPS = 5
    internal const val MAX_BODY_BYTES = 128 * 1024
    private val SHORT_HOSTS = setOf("spotify.link", "spoti.fi")

    private val defaultHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(10, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .addInterceptor(DataSaver.interceptor)
            .build()
    }

    data class Resolved(val finalUrl: String, val bodySnippet: String)

    /** Returns a parsed HTTPS URL only when its exact host is a Spotify short-link domain. */
    fun parseShortLink(raw: String): HttpUrl? {
        val url = raw.trim().toHttpUrlOrNull() ?: return null
        if (url.scheme != "https") return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return if (url.host.lowercase() in SHORT_HOSTS) url else null
    }

    /** Redirects must remain HTTPS on Spotify short-link or `*.spotify.com` hosts. */
    fun isAllowedTarget(url: HttpUrl): Boolean {
        if (url.scheme != "https") return false
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val host = url.host.lowercase()
        return host in SHORT_HOSTS || host == "spotify.com" || host.endsWith(".spotify.com")
    }

    /**
     * Resolves a validated short link with bounded hops and a capped response read.
     * [allowTarget] is injectable for unit tests against localhost servers.
     */
    fun resolve(
        raw: String,
        client: OkHttpClient = defaultHttp,
        parseInitial: (String) -> HttpUrl? = ::parseShortLink,
        allowTarget: (HttpUrl) -> Boolean = ::isAllowedTarget,
        maxBodyBytes: Int = MAX_BODY_BYTES,
    ): Resolved? {
        var current = parseInitial(raw) ?: return null
        for (hop in 0..MAX_HOPS) {
            val req = Request.Builder().url(current).header("User-Agent", "Mozilla/5.0").build()
            client.newCall(req).execute().use { response ->
                if (response.isRedirect) {
                    if (hop == MAX_HOPS) return null
                    val loc = response.header("Location") ?: return null
                    val next = current.resolve(loc) ?: return null
                    if (!allowTarget(next)) return null
                    current = next
                } else {
                    val snippet = readBoundedUtf8(response.body.byteStream(), maxBodyBytes)
                    return Resolved(current.toString(), snippet)
                }
            }
        }
        return null
    }

    internal fun readBoundedUtf8(stream: java.io.InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var remaining = maxBytes
        while (remaining > 0) {
            val n = stream.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
