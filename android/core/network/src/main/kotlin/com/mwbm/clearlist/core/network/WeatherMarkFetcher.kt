package com.mwbm.clearlist.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Loads Apple's Weather mark on the device, as iOS `WeatherMarkLoader` (ServicesWeatherService.swift:728-797): only
 * `https://weatherkit.apple.com/assets/branding/…` ([allows]), never following a redirect, a 200 `image/png` of at most
 * [MAX_BYTES] starting with the PNG signature, within 15 s, with no cookies or cache. Apple sees the device's address,
 * no location. Anything refused gives null.
 *
 * [dns] and [port] are for tests (a local https server named weatherkit.apple.com); the app uses the system's and 443.
 */
public class WeatherMarkFetcher(
    client: OkHttpClient = OkHttpClient(),
    dns: Dns = Dns.SYSTEM,
    private val port: Int = HTTPS_PORT,
) {
    private val client: OkHttpClient =
        client
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .cache(null)
            .dns(dns)
            .build()

    public companion object {
        public const val PREFIX: String = "https://weatherkit.apple.com/assets/branding/"
        public const val MAX_BYTES: Int = 256 * 1024
        private const val TIMEOUT_SECONDS = 15L
        private const val HTTPS_PORT = 443
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        /**
         * Apple's branding path: the prefix, then printable ASCII with no query, fragment, escape, backslash, `..` or
         * `//`, ending ".png", at most 512 bytes (iOS `allows`, :748-756). Checked by character, with no URL parser.
         */
        public fun allows(url: String): Boolean {
            if (!url.startsWith(PREFIX) || !url.endsWith(".png") || url.length > 512) return false
            val rest = url.substring(PREFIX.length)
            if (".." in rest || "//" in rest) return false
            return url.all { it.code in 0x21..0x7E && it !in "?#%\\" }
        }

        /** Whether a reply may be read: 200, `image/png` (any case), and not announced larger than [MAX_BYTES] (:758-761). */
        public fun accepts(
            status: Int,
            mimeType: String?,
            expectedLength: Long,
        ): Boolean = status == 200 && mimeType?.let { it.equals("image/png", ignoreCase = true) } == true && expectedLength <= MAX_BYTES

        /** The PNG signature (:763-766). */
        public fun isPng(bytes: ByteArray): Boolean =
            bytes.size >= PNG_SIGNATURE.size && PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] }
    }

    /** The mark's bytes, or null when the URL, the reply, its type or its size is refused (iOS `data(for:)`, :768-786). */
    public suspend fun fetch(url: String): ByteArray? {
        if (!allows(url)) return null
        val target =
            url
                .toHttpUrlOrNull()
                ?.newBuilder()
                ?.port(port)
                ?.build() ?: return null
        val request =
            Request
                .Builder()
                .url(target)
                .header("Accept", "image/png")
                .build()
        return withContext(Dispatchers.IO) {
            val call = client.newCall(request)
            try {
                coroutineScope {
                    // OkHttp's blocking execute() ignores coroutine cancellation; cancelling the call ends it.
                    val watcher =
                        launch {
                            try {
                                awaitCancellation()
                            } finally {
                                call.cancel()
                            }
                        }
                    try {
                        call.execute().use { response ->
                            val type = response.body.contentType()?.let { "${it.type}/${it.subtype}" }
                            if (!accepts(response.code, type, response.body.contentLength())) return@use null
                            val buffer = Buffer()
                            val source = response.body.source()
                            while (buffer.size <= MAX_BYTES) {
                                if (source.read(buffer, 64 * 1024) == -1L) break
                            }
                            if (buffer.size > MAX_BYTES) return@use null
                            buffer.readByteArray().takeIf(::isPng)
                        }
                    } finally {
                        watcher.cancel()
                    }
                }
            } catch (_: IOException) {
                null
            }
        }
    }
}
