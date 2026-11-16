package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.RecipeImport
import com.mwbm.clearlist.core.network.RecipePage
import com.mwbm.clearlist.core.network.RecipePageFetcher
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/**
 * Ports of iOS `RecipeImportTests` (RecipeImportTests.swift, IOS-T31), the network half: the host guard on a real URL, an unsafe
 * address refused before any request, and the redirect guard (iOS `RecipeRedirectGuard`). Android's fetch is
 * [RecipePageFetcher] with the app's guard ([RecipeImport.isPublicHost], as NetworkModule wires it): it follows redirects itself, one
 * checked hop at a time, and a redirect it refuses isn't followed (its own reply is the page, which holds no recipe), as iOS's
 * guard answers `nil`.
 *
 * Every reply comes from an OkHttp interceptor in front of the network: no name is looked up and no socket opened.
 */
class RecipeRedirectPortTest {
    /** The URLs asked for, in order; each answered by [replies] (by URL), or a failure when it has none. */
    private val asked = mutableListOf<String>()
    private val replies = mutableMapOf<String, Pair<Int, String?>>()

    private val client =
        OkHttpClient
            .Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    synchronized(asked) { asked += url }
                    val (code, location) = replies[url] ?: throw IOException("no reply scripted for $url")
                    Response
                        .Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("")
                        .apply { location?.let { header("Location", it) } }
                        .body((if (code in 300..399) "moved" else "the recipe").toResponseBody())
                        .build()
                },
            ).build()

    private val fetcher = RecipePageFetcher(RecipeImport::isPublicHost, client)

    // The host guard

    /** OkHttp's host drops the brackets of an IPv6 literal (as `URL.host` does), which is the form the guard sees. */
    @Test
    fun theGuardReadsTheHostOfARealURL() {
        assertEquals("::1", "https://[::1]/recipe".toHttpUrl().host)
        for (link in listOf(
            "https://[::1]/r",
            "https://127.0.0.1/r",
            "https://10.1.2.3:8443/r",
            "https://169.254.169.254/latest/meta-data",
            "https://[fd00::1]/r",
            "https://LocalHost/r",
        )) {
            val url = link.toHttpUrl()
            assertFalse(RecipeImport.isPublicHost(url.host), link)
            assertFalse(fetcher.isAllowed(url), link)
        }
    }

    @Test
    fun importRefusesAnUnsafeAddressBeforeAnyRequest() =
        runBlocking<Unit> {
            for (link in listOf(
                "http://example.com/r",
                "ftp://example.com/r",
                "https://localhost/r",
                "https://169.254.169.254/latest",
                "https://192.168.1.1/r",
                "file:///etc/passwd",
                "not a url",
                "",
            )) {
                assertEquals(RecipePage.InvalidUrl, fetcher.fetch(link), link)
            }
            assertEquals(emptyList(), asked)
        }

    // The redirect guard

    /** What a fetch of the recipe does when its first reply redirects to [target]. */
    private fun redirect(target: String): RecipePage =
        runBlocking {
            asked.clear()
            replies.clear()
            replies["https://example.com/recipe"] = 302 to target
            replies[target] = 200 to null
            fetcher.fetch("https://example.com/recipe")
        }

    @Test
    fun aRedirectToAPublicHttpsHostIsFollowed() {
        assertEquals("the recipe", assertIs<RecipePage.Html>(redirect("https://www.example.org/recipe")).html)
        assertEquals(listOf("https://example.com/recipe", "https://www.example.org/recipe"), asked)
    }

    @Test
    fun aRedirectToAnUnsafeTargetIsCancelled() {
        for (target in listOf(
            "http://example.org/recipe",
            "https://127.0.0.1/admin",
            "https://169.254.169.254/latest/meta-data",
            "https://10.0.0.5/r",
            "https://192.168.0.1/r",
            "https://localhost/r",
            "https://[::1]/r",
            "https://nas.local/r",
            "ftp://example.org/r",
        )) {
            // Not followed: the redirect's own reply is the page, and nothing more is asked.
            assertEquals("moved", assertIs<RecipePage.Html>(redirect(target)).html, "$target must be cancelled")
            assertEquals(listOf("https://example.com/recipe"), asked, target)
        }
    }
}
