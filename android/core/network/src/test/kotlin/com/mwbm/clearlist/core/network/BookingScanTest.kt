package com.mwbm.clearlist.core.network

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The booking scan's request and reply (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.4, §1.8); ports of iOS
 * BookingImportFlowTests `bookingScanBodyIsExact`, `bookingResponseMapsStatuses` and the lenient decode. No test reaches a server.
 */
class BookingScanTest {
    private val gb = Locale.UK

    @Test
    fun `the booking scan body is exactly the contract and never sends a null`() {
        val text =
            SupabaseRpc.bookingScanBody(
                BookingScanSource.Text("Your booking, long enough to read"),
                "2026-05-20",
                gb,
                "2026-06-01",
                "2026-06-09",
            )
        assertEquals(setOf("mode", "text", "today", "locale", "tripStart", "tripEnd"), text.keys)
        assertEquals("booking", text["mode"]?.jsonPrimitive?.content)
        assertEquals("en-GB", text["locale"]?.jsonPrimitive?.content)
        assertEquals("2026-06-09", text["tripEnd"]?.jsonPrimitive?.content)

        val image = SupabaseRpc.bookingScanBody(BookingScanSource.Image("/9j/AAAA"), "2026-05-20", Locale.ENGLISH, null, null)
        assertEquals(setOf("mode", "imageBase64", "today"), image.keys, "no locale without a region, no trip dates without a trip")
        val pdf = SupabaseRpc.bookingScanBody(BookingScanSource.Pdf("JVBERi0AAAA"), "2026-05-20", gb, null, null)
        assertEquals(setOf("mode", "pdfBase64", "today", "locale"), pdf.keys)
        // The trip's days go together or not at all.
        val half = SupabaseRpc.bookingScanBody(BookingScanSource.Image("/9j/AAAA"), "2026-05-20", gb, "2026-06-01", null)
        assertFalse("tripStart" in half || "tripEnd" in half)
        for (body in listOf(text, image, pdf, half)) {
            assertTrue(listOf("ocrText", "currencyHint", "mimeType").none { it in body })
            assertTrue(body.values.none { it is JsonNull }, "a null source answers 422 `<key> must be a string`")
        }
    }

    /**
     * The locale is language-REGION in today's ISO codes, as iOS sends it (`locale.language.languageCode`): ART's `Locale.language`
     * keeps the old ones (`iw`, `in`, `ji`) where the JDK these tests usually run on doesn't, so this is pinned on a device too
     * (`:compat:device`). A script stays out (`zh-Hans-CN` is `zh-CN`), and a region that isn't two letters reaches the server,
     * which drops it, as iOS's does.
     */
    @Test
    fun `the booking locale is language-REGION in today's ISO codes`() {
        fun locale(of: Locale) = SupabaseRpc.bookingScanBody(BookingScanSource.Image("/9j/AAAA"), "2026-05-20", of, null, null)["locale"]

        @Suppress("DEPRECATION")
        val cases =
            listOf(
                Locale("iw", "IL") to "he-IL",
                Locale.forLanguageTag("he-IL") to "he-IL",
                Locale("in", "ID") to "id-ID",
                Locale("ji", "US") to "yi-US",
                Locale.forLanguageTag("zh-Hans-CN") to "zh-CN",
                Locale.forLanguageTag("en-GB-u-ca-gregory") to "en-GB",
                Locale.forLanguageTag("es-419") to "es-419",
                Locale.UK to "en-GB",
            )
        for ((given, sent) in cases) assertEquals(sent, locale(given)?.jsonPrimitive?.content, given.toString())
        assertNull(locale(Locale.ENGLISH))
        assertNull(locale(Locale.ROOT))
    }

    @Test
    fun `a booking reply maps the statuses the server answers`() {
        val limit =
            assertFailsWith<ScanLimitError> {
                SupabaseRpc.bookingResponse(
                    402,
                    """{"error":"Used up","code":"scan_limit","freeScansRemaining":0,"freeScansPerMonth":4}""",
                )
            }
        assertEquals(0, limit.balance.remaining)
        assertFailsWith<SupabaseError.RateLimited> { SupabaseRpc.bookingResponse(429, """{"error":"Slow down"}""") }
        assertFailsWith<BookingImportError.Unavailable> { SupabaseRpc.bookingResponse(422, """{"error":"Unsupported mode"}""") }
        // An old server answers a grocery receipt.
        assertFailsWith<BookingImportError.Unavailable> {
            SupabaseRpc.bookingResponse(
                200,
                """{"receipt":{"items":[]},"freeScansRemaining":3}""",
            )
        }
        val refused =
            assertFailsWith<SupabaseError.Http> { SupabaseRpc.bookingResponse(422, """{"error":"Couldn't read this booking."}""") }
        assertEquals(422, refused.status)
        assertEquals("Couldn't read this booking.", refused.serverMessage)
        val noBody = assertFailsWith<SupabaseError.Http> { SupabaseRpc.bookingResponse(502, "") }
        assertEquals("HTTP 502", noBody.serverMessage)
    }

    @Test
    fun `a booking reply keeps its entries as they came, the truncation and the allowance`() {
        val ok =
            SupabaseRpc.bookingResponse(
                200,
                """{"booking":{"entries":[{"kind":"hotel","title":"Ritz"},{"kind":"hotel"}],"truncated":true},
                    "freeScansRemaining":2,"freeScansPerMonth":4}""",
            )
        assertTrue(ok.truncated)
        assertEquals(2, ok.balance?.remaining)
        // The decoder in :core:features-logic skips the entry with no title; this layer doesn't judge them.
        assertEquals(2, assertNotNull(ok.entries).jsonArray.size)
        val plain = SupabaseRpc.bookingResponse(200, """{"booking":{"entries":[]}}""")
        assertFalse(plain.truncated)
        assertNull(plain.balance)
        assertEquals(JsonArray(emptyList()), plain.entries)
        assertIs<JsonObject>(ok.entries.jsonArray[0])
    }

    @Test
    fun `a redacted photo carries its OCR text and digest, and nothing else does`() {
        val redaction = RedactionAttachment("ELECTRONIC TICKET\nBOOKING REF", "6cb1debfc6f8dbac120e4dd5e394fc41")
        val image = SupabaseRpc.bookingScanBody(BookingScanSource.Image("/9j/AAAA"), "2026-05-20", gb, null, null, redaction)
        assertEquals(setOf("mode", "imageBase64", "today", "locale", "ocrText", "redaction"), image.keys)
        assertEquals("ELECTRONIC TICKET\nBOOKING REF", image["ocrText"]?.jsonPrimitive?.content)
        assertEquals(
            "6cb1debfc6f8dbac120e4dd5e394fc41",
            image["redaction"]
                ?.jsonObject
                ?.get("digest")
                ?.jsonPrimitive
                ?.content,
        )
        // Only a photo: a PDF read whole and pasted text are sent as they were, and the server would ignore ocrText there.
        assertEquals(
            setOf("mode", "pdfBase64", "today", "locale"),
            SupabaseRpc.bookingScanBody(BookingScanSource.Pdf("JVBERi0AAAA"), "2026-05-20", gb, null, null, redaction).keys,
        )
        assertEquals(
            setOf("mode", "text", "today", "locale"),
            SupabaseRpc.bookingScanBody(BookingScanSource.Text("Your booking, long enough"), "2026-05-20", gb, null, null, redaction).keys,
        )
    }
}
