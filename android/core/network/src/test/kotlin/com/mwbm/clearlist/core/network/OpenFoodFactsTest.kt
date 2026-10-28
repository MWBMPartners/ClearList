package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.NutriScore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import java.io.IOException
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS Cycle1NutritionServiceTests (search URL, lenient decoding), plus the client, mapping and rate limit. */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenFoodFactsTest {
    private val server = MockWebServer()

    @BeforeTest
    fun start() = server.start()

    @AfterTest
    fun stop() = server.close()

    @Test
    fun `search uses the full-text endpoint and encodes the term`() {
        val url = OpenFoodFacts.searchUrl("m&s semi skimmed milk")
        assertEquals("/cgi/search.pl", url.encodedPath)
        assertEquals("uk.openfoodfacts.org", url.host)
        assertEquals("https", url.scheme)
        assertEquals("m&s semi skimmed milk", url.queryParameter("search_terms"))
        assertEquals("1", url.queryParameter("search_simple"))
        assertEquals("process", url.queryParameter("action"))
        assertEquals("1", url.queryParameter("json"))
        assertEquals("5", url.queryParameter("page_size"))
        assertNull(url.queryParameter("tagtype_0"))
        assertTrue(url.queryParameter("fields")!!.contains("nutriments"))
        assertTrue("m%26s" in url.toString())
    }

    @Test
    fun `search response tolerates string numbers and missing fields`() {
        val json =
            """
            {"count": "2", "products": [
              {"code": "1", "product_name": "Bananas", "nova_group": "1",
               "nutriments": {"energy-kcal_100g": "89", "proteins_100g": 1.1, "fat_100g": "n/a"}},
              {"product_name": "Unknown"}
            ]}
            """.trimIndent()
        val products = OpenFoodFacts.decodeSearch(json)
        assertEquals(2, products.size)
        val banana = products[0]
        assertEquals(1, banana.novaGroup)
        assertEquals(89.0, banana.nutriments?.energyKcal100g)
        assertEquals(1.1, banana.nutriments?.proteins100g)
        assertNull(banana.nutriments?.fat100g)
        assertNull(products[1].nutriments)
    }

    @Test
    fun `only finite plausible figures survive`() {
        val json =
            """
            {"products": [{"code": 12, "nova_group": 2.5, "nutriscore_grade": "B",
              "nutriments": {"energy-kcal_100g": "nan", "proteins_100g": "inf", "fat_100g": 150, "salt_100g": " 1",
                             "sugars_100g": "4f", "fiber_100g": -1, "carbohydrates_100g": true, "saturated-fat_100g": "2.5"}}]}
            """.trimIndent()
        val product = OpenFoodFacts.decodeSearch(json).single()
        assertNull(product.code) // a number isn't a code
        assertNull(product.novaGroup)
        val n = product.nutriments!!
        assertEquals(
            listOf<Double?>(null, null, null, null, null, null, null),
            listOf(n.energyKcal100g, n.proteins100g, n.fat100g, n.salt100g, n.sugars100g, n.fiber100g, n.carbohydrates100g),
        )
        assertEquals(2.5, n.saturatedFat100g)
        assertNull(OpenFoodFacts.decodeSearch("""{"products": [{"nova_group": 7}]}""").single().novaGroup)
    }

    @Test
    fun `replies that aren't searches are errors`() {
        listOf("<html>", "[]", """{"count": 0}""", """{"products": [1]}""").forEach { body ->
            assertFailsWith<IOException>(body) { OpenFoodFacts.decodeSearch(body) }
        }
        assertEquals(emptyList(), OpenFoodFacts.decodeSearch("""{"products": []}"""))
    }

    @Test
    fun `the first product with calories becomes the cache row`() {
        val now = Instant.parse("2026-10-27T12:00:00Z")
        val products =
            listOf(
                OffProduct(productName = "No figures"),
                OffProduct(
                    code = "5000",
                    productName = "Bananas",
                    brands = "Tesco",
                    nutriscoreGrade = "A",
                    novaGroup = 1,
                    nutriments = OffNutriments(energyKcal100g = 89.0, proteins100g = 1.1, salt100g = 0.0),
                ),
            )
        val row = OpenFoodFacts.cacheRow(products, "bananas", now)
        assertEquals("bananas", row.normalizedItemName)
        assertEquals("5000", row.barcode)
        assertEquals(89.0, row.caloriesPer100g)
        assertEquals(0.0, row.saltPer100g)
        assertEquals(NutriScore.A, row.nutriScore)
        assertEquals(1, row.novaGroup)
        assertEquals("Tesco", row.brandName)
        assertEquals(now, row.fetchedAt)
        assertTrue(!row.isEmptyResult)
        val empty = OpenFoodFacts.cacheRow(listOf(OffProduct(productName = "No figures")), "x", now)
        assertTrue(empty.isEmptyResult)
        assertNull(empty.caloriesPer100g)
    }

    private fun reply(
        code: Int,
        body: String,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    @Test
    fun `the client names itself and never treats a failure as no data`() =
        runBlocking<Unit> {
            val client = OpenFoodFactsClient(OkHttpTransport(), RateLimiter(), server.url("/cgi/search.pl").toString())
            reply(200, """{"products": [{"product_name": "Milk", "nutriments": {"energy-kcal_100g": 64}}]}""")
            val found = assertIs<OffSearchResult.Found>(client.search("milk"))
            assertEquals("Milk", found.products.single().productName)
            val request = server.takeRequest()
            assertEquals(OpenFoodFacts.USER_AGENT, request.headers["User-Agent"])
            assertEquals("milk", request.url.queryParameter("search_terms"))

            reply(503, "Service Unavailable")
            assertEquals(OffSearchResult.Failed, client.search("milk"))
            // Even a well-formed body on an error status is a failure, never "no data".
            reply(503, """{"products": []}""")
            assertEquals(OffSearchResult.Failed, client.search("milk"))
            reply(200, "<html>maintenance</html>")
            assertEquals(OffSearchResult.Failed, client.search("milk"))
        }

    @Test
    fun `ten searches a minute, the eleventh waits for the oldest to age out`() =
        runTest {
            val limiter = RateLimiter(nowMillis = { testScheduler.currentTime })
            repeat(10) { limiter.waitForSlot() }
            assertEquals(0, testScheduler.currentTime)
            testScheduler.advanceTimeBy(5_000)
            val eleventh = async { limiter.waitForSlot() }
            testScheduler.runCurrent()
            assertTrue(!eleventh.isCompleted)
            eleventh.await()
            // The oldest went out at 60 s; the wait adds a 100 ms margin.
            assertEquals(60_100, testScheduler.currentTime)
        }
}
