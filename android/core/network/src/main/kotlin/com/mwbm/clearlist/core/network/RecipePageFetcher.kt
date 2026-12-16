package com.mwbm.clearlist.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** What a recipe page fetch came back with (iOS `RecipeImportError` cases before parsing). */
public sealed interface RecipePage {
    /** The page as text: UTF-8, or Latin-1 when it isn't valid UTF-8. */
    public data class Html(
        val html: String,
    ) : RecipePage

    /** Not an https URL to a public host. */
    public data object InvalidUrl : RecipePage

    /** The connection failed; [message] says why, in iOS's words (`URLError.localizedDescription`), for the log. */
    public data class FetchFailed(
        val message: String,
    ) : RecipePage

    /** Larger than the cap, so not parsed. */
    public data object TooLarge : RecipePage
}

/**
 * Fetches a recipe page safely (iOS `RecipeImportService.importRecipe`): only https to a public host
 * ([isPublicHost], iOS's SSRF guard), every redirect checked again, at most [maxBytes], no cookies or cache. A
 * redirect the guard refuses isn't followed: its own reply is the page (it then holds no recipe), as on iOS.
 *
 * The host's name isn't the whole check: what it stands for is checked too, on every hop, before connecting
 * ([PublicAddress], [isPublicAddress]). A host written as an address in any form a resolver reads ("127.1",
 * "2130706433", "0x7f.1", `[::]`) must be a public one; a name must resolve (through [dns]) only to public addresses,
 * and the connection goes to exactly those; and the socket itself refuses any other address as a last line, with no
 * proxy in between. Refused on the first hop, the URL is not valid; on a redirect, the redirect isn't followed.
 */
public class RecipePageFetcher(
    private val isPublicHost: (String) -> Boolean,
    client: OkHttpClient = OkHttpClient(),
    private val maxBytes: Long = 5L * 1024 * 1024,
    private val maxRedirects: Int = 16,
    dns: Dns = Dns.SYSTEM,
    private val isPublicAddress: (InetAddress) -> Boolean = PublicAddress::isPublic,
) {
    private val client: OkHttpClient =
        client
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .cache(null)
            // A proxy would make the connection, and the address it reached couldn't be checked.
            .proxy(Proxy.NO_PROXY)
            .dns(PublicDns(dns, isPublicAddress))
            .socketFactory(PublicSocketFactory(isPublicAddress))
            .build()

    public companion object {
        /** A phone browser's User-Agent: recipe sites serve their full markup (with JSON-LD) to browsers. */
        public const val USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"

        /** `NSURLErrorHTTPTooManyRedirects`'s description. */
        public const val TOO_MANY_REDIRECTS: String = "too many HTTP redirects"
    }

    /**
     * Whether [url] may be fetched: https to a public host, and when the host is written as an address, a public one
     * however a resolver reads it.
     */
    public fun isAllowed(url: HttpUrl): Boolean {
        if (!url.isHttps || !isPublicHost(url.host)) return false
        val readings = PublicAddress.literal(url.host) ?: return true
        return readings.isNotEmpty() && readings.all { isPublicAddress(InetAddress.getByAddress(url.host, it)) }
    }

    public suspend fun fetch(urlString: String): RecipePage {
        var url = urlString.toHttpUrlOrNull()?.takeIf { it.scheme == "https" && isAllowed(it) } ?: return RecipePage.InvalidUrl
        return withContext(Dispatchers.IO) {
            // The reply of the redirect being followed: the page, if where it leads turns out not to be public.
            var redirectPage: RecipePage? = null
            try {
                repeat(maxRedirects + 1) {
                    val request =
                        Request
                            .Builder()
                            .url(url)
                            .header("User-Agent", USER_AGENT)
                            .build()
                    val response =
                        try {
                            client.newCall(request).execute()
                        } catch (e: IOException) {
                            if (e.isRefusedAddress()) return@withContext redirectPage ?: RecipePage.InvalidUrl
                            throw e
                        }
                    response.use {
                        val next = it.redirectTarget()
                        if (next == null || !isAllowed(next)) return@withContext page(it)
                        redirectPage = page(it)
                        url = next
                    }
                }
                RecipePage.FetchFailed(TOO_MANY_REDIRECTS)
            } catch (e: IOException) {
                RecipePage.FetchFailed(NetworkErrorText.of(e))
            }
        }
    }

    private fun Response.redirectTarget(): HttpUrl? {
        if (code !in listOf(301, 302, 303, 307, 308)) return null
        val location = header("Location") ?: return null
        return request.url.resolve(location)
    }

    private fun page(response: Response): RecipePage {
        val declared = response.body.contentLength()
        if (declared > maxBytes) return RecipePage.TooLarge
        val buffer = Buffer()
        val source = response.body.source()
        while (buffer.size <= maxBytes) {
            if (source.read(buffer, 64 * 1024) == -1L) break
        }
        if (buffer.size > maxBytes) return RecipePage.TooLarge
        return RecipePage.Html(decode(buffer.readByteArray()))
    }

    /** UTF-8 when the bytes are valid UTF-8, else Latin-1, which never fails and keeps the ASCII tags and JSON-LD intact. */
    private fun decode(bytes: ByteArray): String =
        try {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charsets.ISO_8859_1)
        }
}

/** A host that stands for an address a recipe page may not come from (thrown by the lookup or the socket). */
internal class NonPublicAddressException(
    message: String,
) : UnknownHostException(message)

/** Whether the request failed because an address was refused, wherever OkHttp put that failure. */
private fun Throwable.isRefusedAddress(): Boolean {
    val seen = mutableSetOf<Throwable>()

    fun visit(error: Throwable?): Boolean {
        if (error == null || !seen.add(error)) return false
        return error is NonPublicAddressException || visit(error.cause) || error.suppressed.any(::visit)
    }
    return visit(this)
}

/** Looks a name up through [delegate] and refuses it when any address it gives isn't public: OkHttp connects to exactly these. */
internal class PublicDns(
    private val delegate: Dns,
    private val isPublicAddress: (InetAddress) -> Boolean,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty()) throw UnknownHostException(hostname)
        addresses.firstOrNull { !isPublicAddress(it) }?.let { throw NonPublicAddressException("$hostname is ${it.hostAddress}") }
        return addresses
    }
}

/** Sockets that refuse to connect to an address that isn't public, whichever way it was arrived at. */
internal class PublicSocketFactory(
    private val isPublicAddress: (InetAddress) -> Boolean,
) : SocketFactory() {
    override fun createSocket(): Socket = CheckedSocket()

    override fun createSocket(
        host: String,
        port: Int,
    ): Socket = CheckedSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket =
        CheckedSocket().apply {
            bind(InetSocketAddress(localHost, localPort))
            connect(InetSocketAddress(host, port))
        }

    override fun createSocket(
        host: InetAddress,
        port: Int,
    ): Socket = CheckedSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket =
        CheckedSocket().apply {
            bind(InetSocketAddress(localAddress, localPort))
            connect(InetSocketAddress(address, port))
        }

    private inner class CheckedSocket : Socket() {
        override fun connect(
            endpoint: SocketAddress?,
            timeout: Int,
        ) {
            val address = (endpoint as? InetSocketAddress)?.address
            if (address == null || !isPublicAddress(address)) throw NonPublicAddressException("$endpoint is not a public address")
            super.connect(endpoint, timeout)
        }
    }
}
