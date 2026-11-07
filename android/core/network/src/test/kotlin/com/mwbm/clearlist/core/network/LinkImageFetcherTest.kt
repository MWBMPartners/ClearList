package com.mwbm.clearlist.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A preview's picture (iOS `LinkImageLoader` and `PublicRedirectGuard`), against a local https server: only https
 * links the link rules accept, on hosts whose addresses are public, every redirect re-checked, image types other than
 * SVG, the 2 MiB cap. Names are looked up by a fake resolver (no test may ask the real one), and every connection the
 * client starts is recorded, as in `RecipePageFetcherTest`.
 */
class LinkImageFetcherTest {
    private val certificate =
        HeldCertificate
            .Builder()
            .addSubjectAlternativeName("images.example")
            .addSubjectAlternativeName("cdn.example")
            .build()
    private val server = MockWebServer()
    private lateinit var client: OkHttpClient

    /** Where the client started connecting to. */
    private val connections = mutableListOf<InetSocketAddress>()

    private fun address(text: String): InetAddress = InetAddress.getByAddress(text, PublicAddress.literal(text)!!.single())

    /** The fake resolver: the test server's names, and names that stand for addresses on this device or its network. */
    private val names: Map<String, List<InetAddress>> by lazy {
        mapOf(
            "images.example" to listOf(server.socketAddress.address),
            "cdn.example" to listOf(server.socketAddress.address),
            "intranet.example" to listOf(address("10.0.0.5")),
            "metadata.example" to listOf(address("169.254.169.254")),
            "rebind.example" to listOf(address("93.184.216.34"), address("127.0.0.1")),
        )
    }

    private val resolver = Dns { host -> names[host] ?: throw UnknownHostException(host) }

    /** The test server is on this machine: allowed, with every public address. */
    private val testServerOrPublic: (InetAddress) -> Boolean = { it == server.socketAddress.address || PublicAddress.isPublic(it) }

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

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
                // HTTP/1.1, so a chunked reply is chunked (over HTTP/2 the test server would send the framing as data).
                .protocols(listOf(Protocol.HTTP_1_1))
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

    private fun fetcher(maxBytes: Long = LinkImageFetcher.MAX_BYTES) =
        LinkImageFetcher(client, maxBytes, dns = resolver, isPublicAddress = testServerOrPublic, port = server.port)

    private fun image(
        bytes: ByteArray = jpeg,
        type: String? = "image/jpeg",
        code: Int = 200,
        location: String? = null,
        chunked: Boolean = false,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .apply { if (chunked) chunkedBody(Buffer().write(bytes), 1024) else body(Buffer().write(bytes)) }
            .apply { type?.let { addHeader("Content-Type", it) } }
            .apply { location?.let { addHeader("Location", it) } }
            .build(),
    )

    /** iOS `LinkPreviewTests.previewPicturesLoadOnlyFromPublicHttpsLinks` (LinkPreviewTests.swift:336-350). */
    @Test
    fun `preview pictures load only from public https links`() =
        runBlocking<Unit> {
            assertTrue(LinkImageFetcher.isAllowedImage("image/jpeg"))
            assertTrue(LinkImageFetcher.isAllowedImage("IMAGE/PNG"))
            assertFalse(LinkImageFetcher.isAllowedImage("image/svg+xml"))
            assertFalse(LinkImageFetcher.isAllowedImage("text/html"))
            assertFalse(LinkImageFetcher.isAllowedImage(null))
            // Refused before any request.
            for (url in listOf(
                "http://media.example.com/p.jpg",
                "https://localhost/p.jpg",
                "https://169.254.169.254/latest",
                "https://printer.local/p.jpg",
                "https://images.example:8443/p.jpg",
                "not a link",
            )) {
                assertNull(fetcher().fetch(url), url)
            }
            assertEquals(0, server.requestCount)
            assertTrue(connections.isEmpty())
        }

    @Test
    fun `only https images on public addresses are fetched`() =
        runBlocking<Unit> {
            image()
            assertContentEquals(jpeg, fetcher().fetch("https://images.example/p.jpg"))
            val request = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("image/*", request.headers["Accept"])
            assertNull(request.headers["Cookie"])
            assertEquals("/p.jpg", request.target)
            // Names standing for this device's network, or mixing one in, are refused before connecting.
            for (host in listOf("intranet.example", "metadata.example")) {
                assertNull(fetcher().fetch("https://$host/p.jpg"), host)
            }
            // A public address with this machine's: the whole answer is refused (the app's check, no test server allowed).
            assertNull(LinkImageFetcher(client, dns = resolver, port = server.port).fetch("https://rebind.example/p.jpg"))
            assertEquals(1, connections.size)
            assertEquals(1, server.requestCount)
            // The last pictures are kept: the same link again asks nothing.
            val kept = fetcher()
            image()
            assertContentEquals(jpeg, kept.fetch("https://images.example/q.jpg"))
            assertContentEquals(jpeg, kept.fetch("https://IMAGES.example:443/q.jpg"))
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `a redirect to a private address isn't followed`() =
        runBlocking<Unit> {
            // A redirect within public https hosts is followed, and checked again.
            image(code = 302, type = null, location = "https://cdn.example/p.jpg")
            image()
            assertContentEquals(jpeg, fetcher().fetch("https://images.example/a.jpg"))
            assertEquals(2, server.requestCount)
            // To http, to a local name, to a name on this network: not followed, and the redirect isn't an image.
            for (target in listOf("http://cdn.example/p.jpg", "https://printer.local/p.jpg", "https://intranet.example/p.jpg")) {
                image(code = 302, type = null, location = target)
                assertNull(fetcher().fetch("https://images.example/b.jpg"), target)
            }
            assertEquals(5, server.requestCount)
            assertTrue(connections.all { it.address == server.socketAddress.address })
            // At most five redirects.
            repeat(6) { image(code = 301, type = null, location = "https://images.example/loop") }
            assertNull(fetcher().fetch("https://images.example/loop"))
            assertEquals(11, server.requestCount)
        }

    @Test
    fun `images over 2 MiB and svg are refused`() =
        runBlocking<Unit> {
            // Exactly at the cap is fine.
            image(bytes = ByteArray(2048) { 7 }, chunked = true)
            assertEquals(2048, fetcher(maxBytes = 2048).fetch("https://images.example/fits.jpg")?.size)
            image(bytes = "<svg/>".toByteArray(), type = "image/svg+xml")
            assertNull(fetcher().fetch("https://images.example/icon.svg"))
            image(bytes = "<html>".toByteArray(), type = "text/html")
            assertNull(fetcher().fetch("https://images.example/page"))
            image(type = null)
            assertNull(fetcher().fetch("https://images.example/untyped"))
            image(code = 404)
            assertNull(fetcher().fetch("https://images.example/missing.jpg"))
            image(bytes = ByteArray(0))
            assertNull(fetcher().fetch("https://images.example/empty.jpg"))
            // Declared over the cap, and streamed over it with no length.
            image(bytes = ByteArray(LinkImageFetcher.MAX_BYTES.toInt() + 1))
            assertNull(fetcher().fetch("https://images.example/huge.jpg"))
            image(bytes = ByteArray(4096), chunked = true)
            assertNull(fetcher(maxBytes = 2048).fetch("https://images.example/streamed.jpg"))
        }

    /** A host that trickles its picture can't hold a thread: cancelling the coroutine cancels the blocking call (review 5). */
    @Test
    fun `cancelling a fetch cancels its call at once`() =
        runBlocking<Unit> {
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(200)
                    .addHeader("Content-Type", "image/jpeg")
                    .body(Buffer().write(ByteArray(64 * 1024)))
                    .throttleBody(1, 1, TimeUnit.SECONDS)
                    .build(),
            )
            val job = async(Dispatchers.Default) { fetcher().fetch("https://images.example/slow.jpg") }
            // Long enough for the connection and the first bytes.
            delay(1_000)
            val started = System.nanoTime()
            withTimeout(5_000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(3), "took ${(System.nanoTime() - started) / 1_000_000} ms")
        }
}
