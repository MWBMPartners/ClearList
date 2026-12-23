package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.LinkUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Loads a preview's picture on the device (the person opened Item Details), as iOS `LinkImageLoader` and its
 * `PublicRedirectGuard` do (ServicesLinkPreviewService.swift:403-475): https on a public host only ([LinkUrl.normalized]
 * on the first hop and every redirect, at most [maxRedirects]), image types other than SVG, at most [maxBytes], the
 * last [CACHE_SIZE] kept in memory. No cookies, no cache.
 *
 * The client is the recipe fetcher's ([RecipePageFetcher]): redirects are followed here, one checked hop at a time; a
 * name must resolve (through [dns]) only to public addresses, and the connection goes to exactly those; the socket
 * refuses any other address as a last line, with no proxy in between. A link the rules refuse, a refused redirect or
 * address, a reply other than a 200 image and anything too large all give null.
 *
 * [port] is where https connections go: always 443 in the app (the link rules allow no other); a test's local server.
 */
public class LinkImageFetcher(
    client: OkHttpClient = OkHttpClient(),
    private val maxBytes: Long = MAX_BYTES,
    private val maxRedirects: Int = MAX_REDIRECTS,
    dns: Dns = Dns.SYSTEM,
    isPublicAddress: (InetAddress) -> Boolean = PublicAddress::isPublic,
    private val port: Int = HTTPS_PORT,
) {
    private val client: OkHttpClient =
        client
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            // A host trickling bytes can't hold a thread: the whole exchange, body included, ends after this.
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .cache(null)
            // A proxy would make the connection, and the address it reached couldn't be checked.
            .proxy(Proxy.NO_PROXY)
            .dns(PublicDns(dns, isPublicAddress))
            .socketFactory(PublicSocketFactory(isPublicAddress))
            .build()

    /** The newest pictures, by link (iOS's `NSCache` with `countLimit = 8`). */
    private val cache =
        object : LinkedHashMap<String, ByteArray>(CACHE_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > CACHE_SIZE
        }

    public companion object {
        public const val MAX_BYTES: Long = 2L * 1024 * 1024
        public const val MAX_REDIRECTS: Int = 5
        public const val CACHE_SIZE: Int = 8
        private const val HTTPS_PORT = 443
        private const val TIMEOUT_SECONDS = 15L

        /**
         * Any image type except SVG (scriptable, and not a bitmap): iOS `LinkImageLoader.isAllowedImage`,
         * ServicesLinkPreviewService.swift:668-672.
         */
        public fun isAllowedImage(mimeType: String?): Boolean {
            val type = mimeType?.lowercase() ?: return false
            return type.startsWith("image/") && !type.startsWith("image/svg")
        }
    }

    /**
     * The picture's bytes, or null when the URL, a redirect, the reply or its size is refused
     * (ServicesLinkPreviewService.swift:643-666).
     */
    public suspend fun fetch(urlString: String): ByteArray? {
        val link = LinkUrl.normalized(urlString, allowSchemeless = false) ?: return null
        synchronized(cache) { cache[link] }?.let { return it }
        var url = httpUrl(link) ?: return null
        return withContext(Dispatchers.IO) {
            try {
                repeat(maxRedirects + 1) {
                    val request =
                        Request
                            .Builder()
                            .url(url)
                            .header("Accept", "image/*")
                            .build()
                    val call = client.newCall(request)
                    val step =
                        cancellable(call) {
                            call.execute().use { response ->
                                val target = response.redirectTarget()
                                if (target == null) Step.Done(image(response)) else Step.Redirect(target)
                            }
                        }
                    when (step) {
                        is Step.Done -> return@withContext step.bytes?.also { bytes -> synchronized(cache) { cache[link] = bytes } }
                        // A redirect the link rules refuse isn't followed: its own reply, not an image, is the answer.
                        is Step.Redirect ->
                            url =
                                LinkUrl.normalized(step.target.toString(), allowSchemeless = false)?.let(::httpUrl)
                                    ?: return@withContext null
                    }
                }
                null
            } catch (_: IOException) {
                null
            }
        }
    }

    private sealed interface Step {
        class Done(
            val bytes: ByteArray?,
        ) : Step

        class Redirect(
            val target: HttpUrl,
        ) : Step
    }

    /**
     * Runs the blocking [block] on [call], cancelling the call when the coroutine is cancelled (OkHttp's blocking
     * `execute()` and body reads otherwise ignore it and hold their thread until the call times out).
     */
    private suspend fun <T> cancellable(
        call: Call,
        block: () -> T,
    ): T =
        coroutineScope {
            val watcher =
                launch {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
            try {
                block()
            } finally {
                watcher.cancel()
            }
        }

    /** [link] (already normal: https, no port) for OkHttp, its connections going to [port]. */
    private fun httpUrl(link: String): HttpUrl? =
        link
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.port(port)
            ?.build()

    /** A 200 whose type is an image other than SVG, of at most [maxBytes]; else null. */
    private fun image(response: Response): ByteArray? {
        if (response.code != 200) return null
        val type = response.body.contentType()?.let { "${it.type}/${it.subtype}" }
        if (!isAllowedImage(type) || response.body.contentLength() > maxBytes) return null
        val buffer = Buffer()
        val source = response.body.source()
        while (buffer.size <= maxBytes) {
            if (source.read(buffer, 64 * 1024) == -1L) break
        }
        if (buffer.size > maxBytes || buffer.size == 0L) return null
        return buffer.readByteArray()
    }
}

/** Where a redirect goes; null for any other answer, or one that names nowhere. */
internal fun Response.redirectTarget(): HttpUrl? {
    if (code !in listOf(301, 302, 303, 307, 308)) return null
    val location = header("Location") ?: return null
    return request.url.resolve(location)
}
