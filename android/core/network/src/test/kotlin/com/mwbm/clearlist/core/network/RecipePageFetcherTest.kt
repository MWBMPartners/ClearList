package com.mwbm.clearlist.core.network

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The recipe page fetch (iOS `RecipeImportService.importRecipe` and its
 * `RecipeRedirectGuard`), against a local https server: only https public
 * hosts, every redirect re-checked, the size cap, the text decoding; and the
 * addresses behind a host, checked before connecting on every hop. Names are
 * looked up by a fake resolver (no test may ask the real one), and every
 * connection the client starts is recorded.
 */
class RecipePageFetcherTest {
    private val certificate =
        HeldCertificate
            .Builder()
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName(InetAddress.getByName("localhost").canonicalHostName)
            .addSubjectAlternativeName("recipes.example")
            .build()
    private val server = MockWebServer()
    private lateinit var client: OkHttpClient

    /** Allows the test server; refuses the private address the tests try to bounce into. */
    private val guard: (String) -> Boolean = { it != "10.0.0.1" && it != "169.254.169.254" }

    /** The names the fake resolver was asked for. */
    private val lookups = mutableListOf<String>()

    /** Where the client started connecting to. */
    private val connections = mutableListOf<InetSocketAddress>()

    private fun address(text: String): InetAddress = InetAddress.getByAddress(text, PublicAddress.literal(text)!!.single())

    /** The fake resolver: the test server's name, and names that stand for addresses on this device or its network. */
    private val names: Map<String, List<InetAddress>> by lazy {
        mapOf(
            server.hostName to listOf(server.socketAddress.address),
            "recipes.example" to listOf(server.socketAddress.address),
            "loopback.example" to listOf(address("127.0.0.1")),
            "intranet.example" to listOf(address("10.0.0.5")),
            "router.example" to listOf(address("192.168.1.1")),
            "metadata.example" to listOf(address("169.254.169.254")),
            "carrier.example" to listOf(address("100.64.0.1")),
            "unspecified.example" to listOf(address("::")),
            "mapped.example" to listOf(address("::ffff:127.0.0.1")),
            "ula.example" to listOf(address("fd00::1")),
            "linklocal.example" to listOf(address("fe80::1")),
            "nat64.example" to listOf(address("64:ff9b::7f00:1")),
            // A public address first, then this device's: the whole answer is refused.
            "rebind.example" to listOf(address("93.184.216.34"), address("127.0.0.1")),
        )
    }

    private val resolver =
        Dns { host ->
            synchronized(lookups) { lookups += host }
            names[host] ?: throw UnknownHostException(host)
        }

    /** The test server is on this machine: allowed, with every public address. */
    private val testServerOrPublic: (InetAddress) -> Boolean = { it == server.socketAddress.address || PublicAddress.isPublic(it) }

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
        client =
            OkHttpClient
                .Builder()
                .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .eventListener(
                    object : EventListener() {
                        override fun connectStart(
                            call: Call,
                            inetSocketAddress: InetSocketAddress,
                            proxy: Proxy,
                        ) {
                            synchronized(connections) { connections += inetSocketAddress }
                            // A test never connects anywhere but the test server, even when a check it tests is broken.
                            if (inetSocketAddress.address != server.socketAddress.address) {
                                throw IOException("The test refused to connect to $inetSocketAddress")
                            }
                        }
                    },
                ).build()
    }

    @AfterTest
    fun stop() = server.close()

    private fun fetcher(
        maxBytes: Long = 5L * 1024 * 1024,
        isPublicAddress: (InetAddress) -> Boolean = testServerOrPublic,
    ) = RecipePageFetcher(guard, client, maxBytes, maxRedirects = 3, dns = resolver, isPublicAddress = isPublicAddress)

    /** The checks as the app has them, the host guard aside: no address on this machine, the test server's included. */
    private fun strictFetcher() = RecipePageFetcher({ true }, client, dns = resolver)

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
            assertEquals(RecipePage.FetchFailed("too many HTTP redirects"), fetcher().fetch(server.url("/loop").toString()))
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
            // In iOS's words (NSURLErrorCannotConnectToHost).
            assertEquals(RecipePage.FetchFailed("Could not connect to the server."), fetcher().fetch(url))
        }

    @Test
    fun `addresses on this device are refused before connecting, however they are written`() =
        runBlocking<Unit> {
            val port = server.port
            for (host in listOf(
                // IPv4-mapped and unspecified IPv6: both reach the device itself (iOS's isPublicHost lets them through).
                "[::ffff:127.0.0.1]",
                "[::]",
                // 127.0.0.1 as the JDK's InetAddress reads it, which OkHttp asks for a host of digits and dots.
                "127.1",
                "2130706433",
                // 127.0.0.1 as the C resolver's inet_aton reads it.
                "0x7f.1",
                "0177.0.0.1",
                "127.0.0.1.",
                "[::127.0.0.1]",
                "0",
                "[64:ff9b::7f00:1]",
                // Digits and dots that make no address: OkHttp would hand them to the platform's resolver.
                "1.2.3.4.5",
            )) {
                assertEquals(RecipePage.InvalidUrl, strictFetcher().fetch("https://$host:$port/recipe"), host)
            }
            assertEquals(emptyList(), lookups)
            assertEquals(emptyList(), connections)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `a name that resolves to an address on this device or its network is refused before connecting`() =
        runBlocking<Unit> {
            val refused =
                listOf(
                    "loopback.example",
                    "intranet.example",
                    "router.example",
                    "metadata.example",
                    "carrier.example",
                    "unspecified.example",
                    "mapped.example",
                    "ula.example",
                    "linklocal.example",
                    "nat64.example",
                    "rebind.example",
                )
            for (host in refused) {
                assertEquals(RecipePage.InvalidUrl, strictFetcher().fetch("https://$host:${server.port}/recipe"), host)
            }
            assertEquals(refused, lookups)
            assertEquals(emptyList(), connections)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `a name that resolves to public addresses is fetched from them`() =
        runBlocking<Unit> {
            reply(body = "the page")
            // The test server stands in for a public one.
            val page = fetcher(isPublicAddress = { it == server.socketAddress.address }).fetch("https://recipes.example:${server.port}/r")
            assertEquals("the page", assertIs<RecipePage.Html>(page).html)
            assertEquals(listOf("recipes.example"), lookups)
            assertEquals(listOf(InetSocketAddress(server.socketAddress.address, server.port)), connections)
        }

    @Test
    fun `a redirect to a name or address on this device or its network isn't followed`() =
        runBlocking<Unit> {
            val port = server.port
            val targets = listOf("intranet.example", "router.example", "[::]", "2130706434", "0x7f.0.0.2")
            for (target in targets) {
                reply(302, body = "moved to $target", location = "https://$target:$port/admin")
                assertEquals(RecipePage.Html("moved to $target"), fetcher().fetch(server.url("/r").toString()), target)
            }
            // Only the test server was reached, once for each redirect; the two names were looked up and refused.
            assertEquals(targets.size, server.requestCount)
            assertTrue(connections.all { it.address == server.socketAddress.address }, connections.toString())
            assertEquals(listOf("intranet.example", "router.example"), lookups.filter { it != server.hostName })
        }

    @Test
    fun `the socket checks the address it connects to, even one the lookup passed`() =
        runBlocking<Unit> {
            // Public when the name is looked up, not when the socket connects: the socket's own check stops it.
            var asked = 0
            val page = fetcher(isPublicAddress = { asked++ == 0 }).fetch("https://recipes.example:${server.port}/r")
            assertEquals(RecipePage.InvalidUrl, page)
            assertEquals(2, asked)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `the fetcher's sockets never connect to an address that isn't public`() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 200
            val sockets = PublicSocketFactory(PublicAddress::isPublic)
            for (address in listOf(
                InetSocketAddress(InetAddress.getLoopbackAddress(), listener.localPort),
                InetSocketAddress.createUnresolved("localhost", listener.localPort),
            )) {
                sockets.createSocket().use { socket -> assertFailsWith<NonPublicAddressException> { socket.connect(address, 1_000) } }
            }
            assertFailsWith<NonPublicAddressException> { sockets.createSocket(InetAddress.getLoopbackAddress(), listener.localPort) }
            assertFailsWith<SocketTimeoutException> { listener.accept() }
            // Allowed, it connects.
            PublicSocketFactory { true }
                .createSocket(
                    InetAddress.getLoopbackAddress(),
                    listener.localPort,
                ).use { listener.accept().close() }
        }
    }
}
