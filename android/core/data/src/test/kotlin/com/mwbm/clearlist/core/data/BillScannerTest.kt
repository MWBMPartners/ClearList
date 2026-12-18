package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.OcrLine
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.featureslogic.ParsedReceiptItem
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.featureslogic.PhotoRedactionRefused
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.BillScanError
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.RedactPlan
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.ScanLimitError
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Request
import okio.Buffer
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Reading a bill (holiday plan M7 §3, §5.3, §8.3): parse-receipt's bill reply decodes to a bounded draft, its refusals map
 * as a receipt scan's do, an older server's grocery reply falls back to on-device OCR, OCR's receipt becomes lines in
 * minor units, and the request carries the mode and the currency hint. No network: a scripted transport. Ports of iOS
 * `BillScanTests` (ClearlistTests/BillScanTests.swift), under the same names.
 */
class BillScannerTest {
    /** The design's sample reply (§3.4). */
    private val sample =
        """{"bill":{"merchant":"Dishoom Covent Garden","date":"2026-11-07","currency":"GBP","currencyFromReceipt":true,
        "lines":[{"name":"Peroni","quantity":3,"unitPriceMinor":550,"totalMinor":1650},
                 {"name":"House Black Dal","quantity":1,"unitPriceMinor":null,"totalMinor":895}],
        "subtotalMinor":9840,"serviceMinor":1230,"tipMinor":null,"taxMinor":null,"taxIncludedMinor":1640,
        "discountMinor":null,"totalMinor":11070},
        "freeScansRemaining":2,"freeScansPerMonth":4,"resetsAt":"2026-12-01T00:00:00Z"}"""

    @Test
    fun `bill replies decode to drafts`() {
        val response = SupabaseRpc.billResponse(200, sample)
        assertEquals(ScanBalance(2, 4, SupabaseTimestamp.parse("2026-12-01T00:00:00Z")), response.balance)
        val draft = BillScanner.draft(response.bill, "EUR")
        assertEquals(BillSource.SCAN, draft.source)
        assertEquals("GBP", draft.currency)
        assert(draft.currencyFromReceipt)
        assertEquals("Dishoom Covent Garden", draft.merchant)
        assertEquals("2026-11-07", draft.billDate)
        assertEquals(listOf("Peroni", "House Black Dal"), draft.lines.map { it.name })
        assertEquals(listOf(3L, 1L), draft.lines.map { it.quantity })
        assertEquals(listOf(1650L, 895L), draft.lines.map { it.totalMinor })
        assertEquals(listOf(550L, null), draft.lines.map { it.unitPriceMinor })
        assertEquals(BillMath.Extra(1230, BillSplit.PRO_RATA), draft.service)
        assertEquals(BillMath.Extra.ZERO, draft.tip)
        assertEquals(BillMath.Extra.ZERO, draft.tax)
        assertEquals(BillMath.Extra.ZERO, draft.discount)
        assertEquals(1640L, draft.taxIncludedMinor)
        assertEquals(11070L, draft.receiptTotalMinor)

        // What the device trusts no server for: bounds, a real date, a valid currency, readable lines.
        val lines =
            listOf(
                """{"name":"${"é".repeat(250)}","quantity":5000,"unitPriceMinor":-5,"totalMinor":100}""",
                """{"name":"Chai","quantity":null,"unitPriceMinor":null,"totalMinor":2000000000}""",
                """{"name":"   ","quantity":1,"unitPriceMinor":null,"totalMinor":300}""",
                """{"name":"Broken","quantity":1,"totalMinor":"lots"}""",
            ) + (0 until 320).map { """{"name":"Line $it","quantity":1,"unitPriceMinor":null,"totalMinor":1}""" }
        val odd =
            """{"bill":{"merchant":"  ","date":"2026-02-30","currency":"xx1","currencyFromReceipt":true,
            "lines":[${lines.joinToString(",")}],"discountMinor":-200}}"""
        val bounded = BillScanner.draft(SupabaseRpc.billResponse(200, odd).bill, "EUR")
        assertEquals("EUR", bounded.currency, "An unreadable currency is the hint, and flagged")
        assertFalse(bounded.currencyFromReceipt)
        assertNull(bounded.merchant)
        assertNull(bounded.billDate)
        assertEquals("2024-02-29", BillDraft.validDate("2024-02-29"), "A real date in the server's range, written yyyy-MM-dd")
        assertNull(BillDraft.validDate("1969-12-31"))
        assertNull(BillDraft.validDate("2026-1-07"))
        assertEquals(
            ServerBounds.BILL_MAX_LINES,
            bounded.lines.size,
            "At most 300 lines; an empty name and an undecodable line are dropped",
        )
        assertEquals(ServerBounds.BILL_LINE_NAME_LENGTH, bounded.lines[0].name.codePointCount(0, bounded.lines[0].name.length))
        assertEquals(999L, bounded.lines[0].quantity)
        assertNull(bounded.lines[0].unitPriceMinor)
        assertEquals(1L, bounded.lines[1].quantity)
        assertEquals(ServerBounds.BILL_MAX_MINOR, bounded.lines[1].totalMinor)
        assertEquals("Line 0", bounded.lines[2].name)
        assertEquals(200L, bounded.discount.amountMinor)
        val guessed =
            BillScanner.draft(
                SupabaseRpc.billResponse(200, """{"bill":{"currency":null,"lines":[{"name":"Tea","totalMinor":250}]}}""").bill,
                null,
            )
        assertEquals("GBP", guessed.currency)
        assertFalse(guessed.currencyFromReceipt)
        assertEquals(1L, guessed.lines[0].quantity)
    }

    @Test
    fun `scan limit and rate limit map as for receipts`() =
        runTest {
            val limit =
                """{"code":"scan_limit","error":"You've used your 4 free AI scans this month.","freeScansRemaining":0,
                "freeScansPerMonth":4,"resetsAt":"2026-12-01T00:00:00Z"}"""
            // The receipt path's own refusals map the same way for a bill.
            val receiptLimit = assertFailsWith<ScanLimitError> { SupabaseRpc.receiptResponse(402, limit) }
            val billLimit = assertFailsWith<ScanLimitError> { SupabaseRpc.billResponse(402, limit) }
            assertEquals(0, billLimit.balance.remaining)
            assertEquals(4, billLimit.balance.perMonth)
            assertEquals(receiptLimit.message, billLimit.message)
            val rateLimited =
                assertFailsWith<SupabaseError.RateLimited> { SupabaseRpc.billResponse(429, """{"error":"Too many scan attempts."}""") }
            assertEquals("Too many scan attempts.", rateLimited.message)
            val refused =
                assertFailsWith<SupabaseError.Http> {
                    SupabaseRpc.billResponse(
                        422,
                        """{"error":"Couldn't find any items on this bill."}""",
                    )
                }
            assertEquals(422, refused.status)
            assertEquals("Couldn't find any items on this bill.", refused.serverMessage)

            // A refused AI scan says why, and OCR reads the bill.
            val ocr =
                BillDraft(currency = "GBP", source = BillSource.SCAN, lines = listOf(BillDraft.Line(name = "Peroni", totalMinor = 550)))
            val outcome = BillScanner.outcome(signedIn = true, ai = { throw billLimit }, ocr = { ocr })
            assertEquals(ocr, outcome.draft)
            assertEquals(billLimit.message, outcome.aiFallbackMessage)
        }

    @Test
    fun `an old server reply falls back to OCR`() =
        runTest {
            // A server before bill mode reads it as a grocery receipt.
            val grocery = """{"receipt":{"storeName":"Tesco","items":[]},"freeScansRemaining":3}"""
            assertFailsWith<BillScanError.Unavailable> { SupabaseRpc.billResponse(200, grocery) }
            assertEquals("Bill reading isn't available yet.", BillScanError.Unavailable().message)

            val ocr = BillDraft(currency = "GBP", source = BillSource.SCAN, lines = listOf(BillDraft.Line(name = "Dal", totalMinor = 895)))
            val fallback =
                BillScanner.outcome(signedIn = true, ai = {
                    SupabaseRpc.billResponse(200, grocery)
                    BillDraft()
                }, ocr = { ocr })
            assertEquals(ocr, fallback.draft)
            assertEquals("Bill reading isn't available yet.", fallback.aiFallbackMessage)

            // Signed out: OCR only, with nothing to explain, and the AI is never asked.
            var asked = false
            val signedOut =
                BillScanner.outcome(signedIn = false, ai = {
                    asked = true
                    BillDraft()
                }, ocr = { ocr })
            assertFalse(asked)
            assertNull(signedOut.aiFallbackMessage)
            assertEquals(ocr, signedOut.draft)
            // The AI's draft when it reads the bill.
            val read =
                BillDraft(currency = "EUR", source = BillSource.SCAN, lines = listOf(BillDraft.Line(name = "Vino", totalMinor = 2400)))
            val ai = BillScanner.outcome(signedIn = true, ai = { read }, ocr = { ocr })
            assertEquals(read, ai.draft)
            assertNull(ai.aiFallbackMessage)
        }

    @Test
    fun `OCR lines become draft lines in minor units`() {
        fun item(
            name: String,
            quantity: Int,
            total: Double,
            unit: Double? = null,
        ) = ParsedReceiptItem(
            name = name,
            normalizedName = name.lowercase(),
            emoji = "🍽️",
            category = AisleCategory.OTHER,
            quantity = quantity,
            unitPrice = unit ?: (total / maxOf(quantity, 1)),
            totalPrice = total,
            confidence = 0.9,
            needsReview = false,
        )
        val receipt =
            ParsedReceipt(
                items =
                    listOf(
                        item("Peroni", 3, 16.5, unit = 5.5),
                        item("Dal", 1, 8.95),
                        item("Promo", 1, -2.0),
                        item("Naan", 0, 2.125),
                        item("Feast", 5000, 120.0),
                    ),
                total = 146.13,
            )
        val draft = BillScanner.draft(receipt, "GBP")
        assertEquals(BillSource.SCAN, draft.source)
        assertEquals("GBP", draft.currency)
        assertFalse(draft.currencyFromReceipt)
        assertNull(draft.merchant, "\"Unknown Store\" isn't a merchant")
        assertEquals(listOf("Peroni", "Dal", "Naan", "Feast"), draft.lines.map { it.name })
        assertEquals(listOf(1650L, 895L, 213L, 12000L), draft.lines.map { it.totalMinor }, "Rounded half up at the ISO exponent")
        assertEquals(listOf(3L, 1L, 1L, 999L), draft.lines.map { it.quantity })
        assertEquals(550L, draft.lines[0].unitPriceMinor)
        assertNull(draft.lines[1].unitPriceMinor)
        assertEquals(200L, draft.discount.amountMinor, "A negative line comes off as discount")
        assertEquals(14613L, draft.receiptTotalMinor)

        val yen = BillScanner.draft(receipt.copy(storeName = "Dishoom", items = listOf(item("Ramen", 1, 1500.0)), total = null), "JPY")
        assertEquals("Dishoom", yen.merchant)
        assertEquals(1500L, yen.lines[0].totalMinor)
        assertNull(yen.receiptTotalMinor)
        assertEquals(12346L, BillScanner.ocrMinor(12.3456, "KWD"))
        assertNull(BillScanner.ocrMinor(Double.NaN, "GBP"))
        assertNull(BillScanner.ocrMinor(Double.POSITIVE_INFINITY, "GBP"))
    }

    @Test
    fun `requests carry the mode and currency hint`() =
        runTest {
            val requests = mutableListOf<Pair<Request, Duration>>()
            val transport = HttpTransport { request, timeout -> HttpResponse(200, sample).also { requests += request to timeout } }
            val config = SupabaseConfig("https://example.invalid", "anon")
            val auth =
                AuthClient(
                    config,
                    transport,
                    InMemorySessionStore(SupabaseSession("token", "refresh", 4_102_444_800, "u1")),
                    backgroundScope,
                )
            val rpc = SupabaseRpc(config, auth, SupabaseRest(config, auth, InMemoryInviteTokenStore()))

            val response = rpc.parseBill("/9j/AA==", "EUR")
            assertEquals(2, response.bill.lines.size)
            val (request, timeout) = requests.last()
            assertEquals("/functions/v1/parse-receipt", request.url.encodedPath)
            assertEquals("POST", request.method)
            assertEquals(90.seconds, timeout)
            assertEquals("Bearer token", request.header("Authorization"))
            assertEquals(Json.parseToJsonElement("""{"mode":"bill","imageBase64":"/9j/AA==","currencyHint":"EUR"}"""), body(request))

            // A hint the server would drop isn't sent.
            for (hint in listOf("eur", "EURO", "", null)) {
                rpc.parseBill("/9j/AA==", hint)
                assertEquals(setOf("mode", "imageBase64"), (body(requests.last().first) as JsonObject).keys, "hint $hint")
            }

            // The announcement's request (M7 §4.1).
            rpc.notifyBill(UUID.fromString("00000000-0000-4000-8000-0000000000B1"), UUID.fromString("00000000-0000-4000-8000-0000000000C1"))
            val (notify, notifyTimeout) = requests.last()
            assertEquals("/functions/v1/list-notify", notify.url.encodedPath)
            assertEquals(20.seconds, notifyTimeout)
            assertEquals(
                Json.parseToJsonElement(
                    """{"listId":"00000000-0000-4000-8000-0000000000b1","kind":"bill","billId":"00000000-0000-4000-8000-0000000000c1"}""",
                ),
                body(notify),
            )
        }

    /** The scanner end to end (iOS `scan(image:)`): signed in, the allowance the server reports is recorded; then OCR. */
    @Test
    fun `a scan records the allowance it reports and falls back to the device's reading`() =
        runTest {
            val transport = HttpTransport { _, _ -> HttpResponse(200, sample) }
            val config = SupabaseConfig("https://example.invalid", "anon")
            val auth =
                AuthClient(
                    config,
                    transport,
                    InMemorySessionStore(SupabaseSession("token", "refresh", 4_102_444_800, "u1")),
                    backgroundScope,
                )
            val rpc = SupabaseRpc(config, auth, SupabaseRest(config, auth, InMemoryInviteTokenStore()))
            val allowance = ScanAllowance(auth, { ScanBalance.of(1) }, backgroundScope)
            val photo =
                object : ReceiptPhoto {
                    var jpeg: ByteArray? = byteArrayOf(1, 2, 3)

                    override suspend fun uploadJpeg(): ByteArray? = jpeg

                    // Painted: the same three bytes stand for the painted JPEG; a photo that can't be encoded has no text.
                    override suspend fun redactable(): RedactablePhoto? =
                        jpeg?.let {
                            object : RedactablePhoto {
                                override val lines: List<String> = listOf("DISHOOM")

                                override suspend fun paint(plan: RedactPlan): ByteArray = it
                            }
                        }

                    override suspend fun recognisedLines(): List<OcrLine> = emptyList()
                }
            val hints = mutableListOf<String?>()
            val scanner =
                BillScanner(auth, { base64, hint, redaction ->
                    hints += hint
                    assertEquals("AQID", base64)
                    assertEquals("DISHOOM", redaction?.ocrText)
                    rpc.parseBill(base64, hint, redaction)
                }, allowance, PhotoRedaction { RedactPlan(1, emptyList(), "0758d3e6bad84d88a95f4c36403d7d44") }, { "EUR" })
            val read = scanner.scan(photo)
            assertEquals("Dishoom Covent Garden", read.draft.merchant)
            assertNull(read.aiFallbackMessage)
            assertEquals(ScanBalance(2, 4, SupabaseTimestamp.parse("2026-12-01T00:00:00Z")), allowance.current)
            assertEquals(listOf<String?>("EUR"), hints)

            photo.jpeg = null
            val fallback = scanner.scan(photo)
            assertEquals("EUR", fallback.draft.currency)
            assertEquals(emptyList(), fallback.draft.lines)
            assertEquals(PhotoRedactionRefused.MESSAGE, fallback.aiFallbackMessage)
        }

    private fun body(request: Request) = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
}
