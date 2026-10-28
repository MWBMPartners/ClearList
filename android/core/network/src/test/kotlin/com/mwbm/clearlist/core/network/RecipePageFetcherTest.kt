package com.mwbm.clearlist.core.network

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The recipe page fetch (iOS `RecipeImportService.importRecipe` and its
 * `RecipeRedirectGuard`), against a local https server: only https public
 * hosts, every redirect re-checked, the size cap, the text decoding.
 */
class RecipePageFetcherTest {
    private val certificate =
        HeldCertificate
            .Builder()
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName(InetAddress.getByName("localhost").canonicalHostName)
            .build()
    private val server = MockWebServer()
    private lateinit var client: OkHttpClient

    /** Allows the test server; refuses the private address the tests try to bounce into. */
    private val guard: (String) -> Boolean = { it != "10.0.0.1" && it != "169.254.169.254" }

    @BeforeTest
    fun start() {
        server.useHttps(
            HandshakeCertificates
                .Builder()
                .heldCertificate(certificate)
                .build()
                .sslSocketFactory(),
        )
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
    }

    @AfterTest
    fun stop() = server.close()

    private fun fetcher(maxBytes: Long = 5L * 1024 * 1024) = RecipePageFetcher(guard, client, maxBytes, maxRedirects = 3)

    private fun reply(
        code: Int = 200,
        body: String = "",
        location: String? = null,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .apply { location?.let { addHeader("Location", it) } }
            .build(),
    )

    @Test
    fun `only https urls to public hosts are fetched`() =
        runBlocking<Unit> {
            val f = RecipePageFetcher(isPublicHost = { it != "localhost" && it != "10.0.0.1" }, client = client)
            for (url in listOf(
                "http://www.bbcgoodfood.com/recipe",
                "https://10.0.0.1/admin",
                "not a url",
                "ftp://example.com/x",
                server.url("/").toString(),
            )) {
                assertEquals(RecipePage.InvalidUrl, f.fetch(url), url)
            }
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `a page is read as UTF-8 with a browser user agent`() =
        runBlocking<Unit> {
            reply(body = """<script type="application/ld+json">{"name": "Crème brûlée"}</script>""")
            val page = assertIs<RecipePage.Html>(fetcher().fetch(server.url("/recipes/creme").toString()))
            assertTrue("Crème brûlée" in page.html)
            val request = server.takeRequest()
            assertEquals(RecipePageFetcher.USER_AGENT, request.headers["User-Agent"])
            assertEquals(null, request.headers["Cookie"])
        }

    @Test
    fun `a page that isn't UTF-8 falls back to Latin-1`() =
        runBlocking<Unit> {
            // "Crème" in ISO-8859-1: 0xE8 alone is invalid UTF-8.
            server.enqueue(MockResponse.Builder().body(Buffer().write(byteArrayOf(0x43, 0x72, 0xE8.toByte(), 0x6D, 0x65))).build())
            assertEquals("Crème", assertIs<RecipePage.Html>(fetcher().fetch(server.url("/").toString())).html)
        }

    @Test
    fun `redirects within public https hosts are followed`() =
        runBlocking<Unit> {
            reply(301, location = "/recipes/soup")
            reply(body = "the soup page")
            assertEquals("the soup page", assertIs<RecipePage.Html>(fetcher().fetch(server.url("/r/123").toString())).html)
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `a redirect to http or a private host isn't followed`() =
        runBlocking<Unit> {
            reply(302, body = "moved", location = "http://" + server.hostName + ":" + server.port + "/plain")
            assertEquals("moved", assertIs<RecipePage.Html>(fetcher().fetch(server.url("/a").toString())).html)
            reply(302, body = "moved again", location = "https://169.254.169.254/latest/meta-data")
            assertEquals("moved again", assertIs<RecipePage.Html>(fetcher().fetch(server.url("/b").toString())).html)
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `a redirect loop gives up`() =
        runBlocking<Unit> {
            repeat(4) { reply(302, location = "/loop") }
            assertEquals(RecipePage.FetchFailed("Too many redirects"), fetcher().fetch(server.url("/loop").toString()))
            assertEquals(4, server.requestCount)
        }

    @Test
    fun `pages over the cap aren't read`() =
        runBlocking<Unit> {
            reply(body = "x".repeat(1_001))
            assertEquals(RecipePage.TooLarge, fetcher(maxBytes = 1_000).fetch(server.url("/declared").toString()))
            // No length declared: the read stops past the cap.
            server.enqueue(MockResponse.Builder().chunkedBody("y".repeat(5_000), 100).build())
            assertEquals(RecipePage.TooLarge, fetcher(maxBytes = 1_000).fetch(server.url("/chunked").toString()))
            reply(body = "z".repeat(1_000))
            assertIs<RecipePage.Html>(fetcher(maxBytes = 1_000).fetch(server.url("/exact").toString()))
        }

    @Test
    fun `a declared size over the cap is refused before downloading`() =
        runBlocking<Unit> {
            // 100 bytes a second: reading past a 1,000-byte cap would take ten seconds.
            server.enqueue(
                MockResponse
                    .Builder()
                    .body("x".repeat(5_000))
                    .throttleBody(100, 1, TimeUnit.SECONDS)
                    .build(),
            )
            val started = System.nanoTime()
            assertEquals(RecipePage.TooLarge, fetcher(maxBytes = 1_000).fetch(server.url("/slow").toString()))
            assertTrue(System.nanoTime() - started < 3_000_000_000L)
        }

    @Test
    fun `an error page is still a page and a dead server is a fetch failure`() =
        runBlocking<Unit> {
            reply(404, body = "Not found")
            assertEquals("Not found", assertIs<RecipePage.Html>(fetcher().fetch(server.url("/gone").toString())).html)
            val url = server.url("/down").toString()
            server.close()
            assertIs<RecipePage.FetchFailed>(fetcher().fetch(url))
        }
}
