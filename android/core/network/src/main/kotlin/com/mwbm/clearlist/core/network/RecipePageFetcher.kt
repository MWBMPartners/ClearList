package com.mwbm.clearlist.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit

/** What a recipe page fetch came back with (iOS `RecipeImportError` cases before parsing). */
public sealed interface RecipePage {
    /** The page as text: UTF-8, or Latin-1 when it isn't valid UTF-8. */
    public data class Html(
        val html: String,
    ) : RecipePage

    /** Not an https URL to a public host. */
    public data object InvalidUrl : RecipePage

    /** The connection failed; [message] says why. */
    public data class FetchFailed(
        val message: String,
    ) : RecipePage

    /** Larger than the cap, so not parsed. */
    public data object TooLarge : RecipePage
}

/**
 * Fetches a recipe page safely (iOS `RecipeImportService.importRecipe`): only
 * https to a public host ([isPublicHost], the SSRF guard), every redirect
 * checked again, at most [maxBytes], no cookies or cache. A redirect the guard
 * refuses isn't followed: its own reply is the page (it then holds no recipe),
 * as on iOS.
 */
public class RecipePageFetcher(
    private val isPublicHost: (String) -> Boolean,
    client: OkHttpClient = OkHttpClient(),
    private val maxBytes: Long = 5L * 1024 * 1024,
    private val maxRedirects: Int = 16,
) {
    private val client: OkHttpClient =
        client
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .cache(null)
            .build()

    public companion object {
        /** A phone browser's User-Agent: recipe sites serve their full markup (with JSON-LD) to browsers. */
        public const val USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
    }

    /** Whether [url] may be fetched: https to a public host. */
    public fun isAllowed(url: HttpUrl): Boolean = url.isHttps && isPublicHost(url.host)

    public suspend fun fetch(urlString: String): RecipePage {
        var url = urlString.toHttpUrlOrNull()?.takeIf { it.scheme == "https" && isAllowed(it) } ?: return RecipePage.InvalidUrl
        return withContext(Dispatchers.IO) {
            try {
                repeat(maxRedirects + 1) {
                    val request =
                        Request
                            .Builder()
                            .url(url)
                            .header("User-Agent", USER_AGENT)
                            .build()
                    client.newCall(request).execute().use { response ->
                        val next = response.redirectTarget()
                        if (next == null || !isAllowed(next)) return@withContext page(response)
                        url = next
                    }
                }
                RecipePage.FetchFailed("Too many redirects")
            } catch (e: IOException) {
                RecipePage.FetchFailed(e.message ?: e.javaClass.simpleName)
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
