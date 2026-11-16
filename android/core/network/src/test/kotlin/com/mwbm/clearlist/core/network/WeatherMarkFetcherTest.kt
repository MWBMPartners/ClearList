package com.mwbm.clearlist.core.network

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import java.net.UnknownHostException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Apple's Weather mark on the device (iOS `WeatherMarkLoader`, ServicesWeatherService.swift:715-784), against a local
 * https server standing in for weatherkit.apple.com: only Apple's branding path, never a redirect, a 200 PNG of at most
 * 256 KiB. Names are looked up by a fake resolver, so no test asks the real one.
 */
class WeatherMarkFetcherTest {
    private val light = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png"
    private val dark = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png"
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D)
    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("weatherkit.apple.com").build()
    private val server = MockWebServer()
    private lateinit var client: OkHttpClient

    private val resolver =
        Dns { host -> if (host == "weatherkit.apple.com") listOf(server.socketAddress.address) else throw UnknownHostException(host) }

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
                .protocols(listOf(Protocol.HTTP_1_1))
                .build()
    }

    @AfterTest
    fun stop() = server.close()

    private fun fetcher() = WeatherMarkFetcher(client, resolver, port = server.port)

    private fun reply(
        bytes: ByteArray = png,
        type: String? = "image/png",
        code: Int = 200,
        location: String? = null,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(Buffer().write(bytes))
            .apply { type?.let { addHeader("Content-Type", it) } }
            .apply { location?.let { addHeader("Location", it) } }
            .build(),
    )

    /** Port of iOS `WeatherTests.marksLoadOnlyFromApplesBrandingPath` (WeatherTests.swift:544-601), the loader's half. */
    @Test
    fun `marks load only from Apple's branding path`() =
        runBlocking<Unit> {
            assertTrue(WeatherMarkFetcher.allows(light) && WeatherMarkFetcher.allows(dark))
            for (refused in listOf(
                "http://weatherkit.apple.com/assets/branding/en/x.png",
                "https://weatherkit.apple.com.evil.test/assets/branding/x.png",
                "https://evil.test/assets/branding/x.png",
                "https://weatherkit.apple.com/assets/branding/../../legal.png",
                "https://weatherkit.apple.com/assets/branding/x.png?size=9999",
                "https://weatherkit.apple.com/assets/branding/x.png#a.png",
                "https://weatherkit.apple.com/assets/branding/x%2e%2e.png",
                "https://weatherkit.apple.com/assets/branding/x.svg",
                "https://weatherkit.apple.com/attribution/en.png",
                "https://weatherkit.apple.com/assets/branding/ x.png",
                "https://weatherkit.apple.com/legal-attribution.html",
            )) {
                assertFalse(WeatherMarkFetcher.allows(refused), refused)
            }
            assertTrue(WeatherMarkFetcher.accepts(200, "image/png", 4_000))
            assertTrue(WeatherMarkFetcher.accepts(200, "IMAGE/PNG", -1))
            assertFalse(WeatherMarkFetcher.accepts(302, "image/png", 4_000))
            assertFalse(WeatherMarkFetcher.accepts(200, "image/svg+xml", 4_000))
            assertFalse(WeatherMarkFetcher.accepts(200, "image/png", 256L * 1024 + 1))
            assertTrue(WeatherMarkFetcher.isPng(png))
            assertFalse(WeatherMarkFetcher.isPng("<svg/>".toByteArray()))

            // A refused URL never reaches the network.
            assertNull(fetcher().fetch("https://evil.test/assets/branding/x.png"))
            assertEquals(0, server.requestCount)

            // Apple's mark loads; the request asks for a PNG at the exact path.
            reply()
            assertContentEquals(png, fetcher().fetch(light))
            val request = server.takeRequest()
            assertEquals("/assets/branding/en/Apple_Weather_blk_en_3X_090122.png", request.url.encodedPath)
            assertEquals("image/png", request.headers["Accept"])

            // Redirects are never followed; other types, non-PNG bytes and anything over 256 KiB are refused.
            reply(code = 302, location = "/assets/branding/other.png")
            assertNull(fetcher().fetch(light))
            reply(type = "image/svg+xml")
            assertNull(fetcher().fetch(light))
            reply(bytes = "<svg/>".toByteArray())
            assertNull(fetcher().fetch(light))
            reply(bytes = png + ByteArray(WeatherMarkFetcher.MAX_BYTES))
            assertNull(fetcher().fetch(light))
            assertEquals(5, server.requestCount)
        }
}
