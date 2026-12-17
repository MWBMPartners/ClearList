package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.featureslogic.BarcodeProduct
import com.mwbm.clearlist.core.featureslogic.BarcodeScanError
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.network.BarcodeLookupClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The barcode scanner's lookups (iOS `BarcodeScannerService.lookup` and `BarcodeScannerSheet`'s `lookup`): a product
 * found adds it, a miss or no connection shows why for 2.5 s and then lets the code be tried again, a code read again
 * and again is looked up once, and Cancel drops a lookup under way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BarcodeScanningTest {
    private val requests = mutableListOf<String>()
    private var answer: suspend () -> HttpResponse = { HttpResponse(200, PRODUCT) }

    private val transport =
        HttpTransport { request, _ ->
            requests += request.url.encodedPath
            answer()
        }
    private val lookup = BarcodeLookup(BarcodeLookupClient(transport))

    private fun TestScope.session(found: MutableList<BarcodeProduct>) = BarcodeScanSession(backgroundScope, lookup::product) { found += it }

    @Test
    fun `a found product has its name, the catalog's emoji and Open Food Facts' aisle`() =
        runTest {
            val product = lookup.product("5000112548167").getOrThrow()
            // The emoji is whatever the catalog gives the name (iOS `CustomEmojiService.resolve`, AddSourcesTest's).
            val emoji = ItemEmoji.resolve("Semi Skimmed Milk", null, null, AisleCategory.DAIRY).first
            assertEquals(BarcodeProduct("Semi Skimmed Milk", emoji, AisleCategory.DAIRY), product)
            assertEquals(listOf("/api/v2/product/5000112548167.json"), requests)
        }

    @Test
    fun `a missing product says to add it by name`() {
        assertEquals("Product not found. Try adding it by name instead.", BarcodeScanError.PRODUCT_NOT_FOUND.message)
    }

    @Test
    fun `a miss and no connection say why, as iOS does`() =
        runTest {
            answer = { HttpResponse(404, "{}") }
            assertEquals(BarcodeScanError.PRODUCT_NOT_FOUND.message, lookup.product("1").exceptionOrNull()?.message)
            answer = { HttpResponse(200, """{"status":0}""") }
            assertEquals(BarcodeScanError.PRODUCT_NOT_FOUND.message, lookup.product("1").exceptionOrNull()?.message)
            answer = { throw IOException("offline") }
            assertEquals(BarcodeScanError.NETWORK_ERROR.message, lookup.product("1").exceptionOrNull()?.message)
            answer = { throw IllegalStateException("anything else") }
            assertEquals(BarcodeScanError.NETWORK_ERROR.message, lookup.product("1").exceptionOrNull()?.message)
            assertEquals("Product not found. Try adding it by name instead.", BarcodeScanError.PRODUCT_NOT_FOUND.message)
            assertEquals("Network error. Check your connection and try again.", BarcodeScanError.NETWORK_ERROR.message)
        }

    @Test
    fun `a read code is looked up once while it's in view, and found it goes to the list`() =
        runTest {
            val held = CompletableDeferred<Unit>()
            answer = {
                held.await()
                HttpResponse(200, PRODUCT)
            }
            val found = mutableListOf<BarcodeProduct>()
            val session = session(found)
            session.detected("5000112548167")
            session.detected("5000112548167")
            runCurrent()
            assertEquals(BarcodeScanSession.Status(isLookingUp = true), session.status.value)
            // Another code while one is being looked up is ignored too.
            session.detected("96385074")
            runCurrent()
            held.complete(Unit)
            runCurrent()
            assertEquals(listOf("Semi Skimmed Milk"), found.map { it.name })
            assertEquals(1, requests.size)
            // Found, the scanner is done: nothing more is looked up.
            session.detected("96385074")
            runCurrent()
            assertEquals(1, requests.size)
        }

    @Test
    fun `a miss shows why for two and a half seconds, then the same code can be tried again`() =
        runTest {
            answer = { HttpResponse(404, "{}") }
            val found = mutableListOf<BarcodeProduct>()
            val session = session(found)
            session.detected("123")
            runCurrent()
            assertEquals(BarcodeScanSession.Status(error = BarcodeScanError.PRODUCT_NOT_FOUND.message), session.status.value)
            // The same code still in view isn't looked up again while the reason shows.
            session.detected("123")
            runCurrent()
            assertEquals(1, requests.size)
            advanceTimeBy(BarcodeScanSession.ERROR_SHOWN_MILLIS - 1)
            runCurrent()
            assertEquals(BarcodeScanError.PRODUCT_NOT_FOUND.message, session.status.value.error)
            advanceTimeBy(2)
            runCurrent()
            assertEquals(BarcodeScanSession.Status(), session.status.value)
            answer = { HttpResponse(200, PRODUCT) }
            session.detected("123")
            runCurrent()
            assertEquals(2, requests.size)
            assertEquals(1, found.size)
        }

    @Test
    fun `while a reason shows another code is looked up at once`() =
        runTest {
            answer = { throw IOException("offline") }
            val found = mutableListOf<BarcodeProduct>()
            val session = session(found)
            session.detected("123")
            runCurrent()
            assertEquals(BarcodeScanError.NETWORK_ERROR.message, session.status.value.error)
            answer = { HttpResponse(200, PRODUCT) }
            session.detected("456")
            runCurrent()
            assertEquals(1, found.size)
        }

    @Test
    fun `cancel drops a lookup under way, so nothing is added after`() =
        runTest {
            val held = CompletableDeferred<Unit>()
            answer = {
                held.await()
                HttpResponse(200, PRODUCT)
            }
            val found = mutableListOf<BarcodeProduct>()
            val session = session(found)
            session.detected("5000112548167")
            runCurrent()
            session.cancel()
            held.complete(Unit)
            runCurrent()
            assertTrue(found.isEmpty())
            session.detected("96385074")
            runCurrent()
            assertEquals(1, requests.size)
        }

    @Test
    fun `shown again, the scanner starts over`() =
        runTest {
            val found = mutableListOf<BarcodeProduct>()
            val session = session(found)
            session.detected("5000112548167")
            runCurrent()
            assertEquals(1, found.size)
            session.reopen()
            assertEquals(BarcodeScanSession.Status(), session.status.value)
            // The same code is looked up again, as by a new sheet.
            session.detected("5000112548167")
            runCurrent()
            assertEquals(2, found.size)
            assertEquals(2, requests.size)
        }

    private companion object {
        const val PRODUCT =
            """{"status":1,"product":{"product_name":"Semi Skimmed Milk","product_name_en":"","categories_tags":["en:dairies","en:milks"]}}"""
    }
}
