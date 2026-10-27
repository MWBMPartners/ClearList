package com.mwbm.clearlist.core.network

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** The barcode lookup request (iOS `BarcodeScannerService.lookup`). */
class BarcodeLookupTest {
    private val server = MockWebServer()

    @BeforeTest
    fun start() = server.start()

    @AfterTest
    fun stop() = server.close()

    @Test
    fun `a scanned code is one escaped path segment`() {
        val url = BarcodeLookupClient.url(" 5000112548167 ")!!
        assertEquals(
            "https://world.openfoodfacts.org/api/v2/product/5000112548167.json?fields=product_name%2Cproduct_name_en%2Ccategories_tags",
            url.toString(),
        )
        // Code 128 can carry anything: "/", "?" and "#" can't reshape the request.
        val odd = BarcodeLookupClient.url("a/b?c#d é")!!
        assertEquals("/api/v2/product/a%2Fb%3Fc%23d%20%C3%A9.json", odd.encodedPath)
        assertEquals(listOf("api", "v2", "product", "a/b?c#d é.json"), odd.pathSegments)
        assertNull(BarcodeLookupClient.url("   "))
        assertNull(BarcodeLookupClient.url("1".repeat(65)))
        assertEquals("1".repeat(64) + ".json", BarcodeLookupClient.url("1".repeat(64))!!.pathSegments.last())
    }

    @Test
    fun `lookups name the app and report what happened`() =
        runBlocking<Unit> {
            val client = BarcodeLookupClient(OkHttpTransport(), server.url("/api/v2/product").toString().trimEnd('/'))
            server.enqueue(MockResponse.Builder().body("""{"status":1}""").build())
            assertEquals(BarcodeLookupResult.Found("""{"status":1}"""), client.lookup("123"))
            val request = server.takeRequest()
            assertEquals(BarcodeLookupClient.USER_AGENT, request.headers["User-Agent"])
            assertEquals("/api/v2/product/123.json?fields=product_name%2Cproduct_name_en%2Ccategories_tags", request.target)

            server.enqueue(
                MockResponse
                    .Builder()
                    .code(404)
                    .body("{}")
                    .build(),
            )
            assertEquals(BarcodeLookupResult.NotFound, client.lookup("123"))
            assertEquals(BarcodeLookupResult.NotFound, client.lookup(" "))
            server.close()
            assertIs<BarcodeLookupResult.NetworkError>(client.lookup("123"))
        }
}
