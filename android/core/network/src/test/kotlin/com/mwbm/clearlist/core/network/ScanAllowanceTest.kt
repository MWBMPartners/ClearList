package com.mwbm.clearlist.core.network

import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS ScanReceiptResponseTests and ScanBalanceTests (the personal-key rule comes with receipts, M11). */
class ScanAllowanceTest {
    private val receipt =
        """"receipt": {"storeName": "Tesco", "date": "2026-10-15", "paymentMethod": null, "subtotal": null, "tax": null,
            "total": 1.5, "items": [{"name": "Milk", "normalizedName": "milk", "quantity": 1,
                                     "unitPrice": 1.5, "totalPrice": 1.5, "confidence": 0.95}]}"""
    private val gb = Locale.UK
    private val nov1: Instant = Instant.parse("2026-11-01T00:00:00Z")

    @Test
    fun `older servers without allowance fields still decode`() {
        val response = SupabaseRpc.receiptResponse(200, """{$receipt, "scansUsedToday": 3, "scansRemaining": 17}""")
        assertEquals(listOf("Milk"), response.receipt.items.map { it.name })
        assertNull(response.balance)
    }

    @Test
    fun `new servers report the allowance`() {
        val body =
            """{$receipt, "scansUsedToday": 1, "scansRemaining": 3, "freeScansRemaining": 3,
               "freeScansPerMonth": 4, "resetsAt": "2026-11-01T00:00:00.000Z"}"""
        assertEquals(ScanBalance(3, 4, nov1), SupabaseRpc.receiptResponse(200, body).balance)
    }

    @Test
    fun `scan limit refusal is typed with the reset date`() {
        val body =
            """{"error": "You've used your 4 free AI scans this month.", "code": "scan_limit", "freeScansRemaining": 0,
               "freeScansPerMonth": 4, "resetsAt": "2026-11-01T00:00:00Z"}"""
        val limit = assertFailsWith<ScanLimitError> { SupabaseRpc.receiptResponse(402, body) }
        assertEquals("You've used your 4 free AI scans this month.", limit.serverMessage)
        assertEquals(0, limit.balance.remaining)
        assertEquals(nov1, limit.balance.resetsAt)
        assertTrue(limit.message!!.startsWith("You've used your 4 free AI scans this month. Resets "))
    }

    @Test
    fun `other refusals keep their existing errors`() {
        assertNull(ScanLimitError.from(402, """{"error": "Payment required"}"""))
        assertNull(ScanLimitError.from(403, """{"code": "scan_limit"}"""))
        assertFailsWith<SupabaseError.Http> { SupabaseRpc.receiptResponse(402, """{"error": "Payment required"}""") }
        val limited =
            assertFailsWith<SupabaseError.RateLimited> { SupabaseRpc.receiptResponse(429, """{"error": "Too many failed scans"}""") }
        assertEquals("Too many failed scans", limited.message)
        assertEquals(
            "Too many scan attempts. Try again later.",
            assertFailsWith<SupabaseError.RateLimited> {
                SupabaseRpc.receiptResponse(429, "")
            }.message,
        )
    }

    @Test
    fun `a scan limit without an allowance or message still reads plainly`() {
        val limit = ScanLimitError.from(402, """{"code":"scan_limit","error":""}""")!!
        assertEquals(ScanBalance(0, 4, null), limit.balance)
        assertEquals("You've used your 4 free AI scans this month.", limit.serverMessage)
    }

    @Test
    fun `balance RPC decodes an object or a row`() {
        assertEquals(
            3,
            ScanBalance.decodeRpc("""{"freeScansRemaining": 3, "freeScansPerMonth": 4, "resetsAt": "2026-11-01T00:00:00Z"}""").remaining,
        )
        val fromRow = ScanBalance.decodeRpc("""[{"freeScansRemaining": 5}]""")
        assertEquals(ScanBalance.DEFAULT_PER_MONTH, fromRow.perMonth)
        assertNull(fromRow.resetsAt)
        assertFailsWith<SupabaseError> { ScanBalance.decodeRpc("[]") }
    }

    @Test
    fun `negative counts read as zero`() {
        val balance = ScanBalance.decodeRpc("""{"freeScansRemaining": -2, "freeScansPerMonth": -4}""")
        assertEquals(0, balance.remaining)
        assertEquals(0, balance.perMonth)
    }

    @Test
    fun `allowance text`() {
        val balance = ScanBalance(3, 4, nov1)
        assertEquals("3 of 4 left this month", ScanBalanceText.summary(balance))
        assertEquals("AI scans: 3 of 4 left this month", ScanBalanceText.scannerLine(balance))
        assertTrue(ScanBalanceText.scannerLine(ScanBalance(0, resetsAt = nov1), locale = gb).startsWith("No AI scans left · Resets "))
    }

    @Test
    fun `reset date is the first of next month in UTC`() {
        assertEquals("Resets 1 Nov", ScanBalanceText.resets(ScanBalance(0, resetsAt = nov1), locale = gb))
        // Older servers send no date: the next UTC month start, even late on the last day.
        val unknown = ScanBalance(3, resetsAt = null)
        assertEquals("Resets 1 Nov", ScanBalanceText.resets(unknown, Instant.parse("2026-10-31T23:30:00Z"), gb))
        assertEquals("Resets 1 Jan", ScanBalanceText.resets(unknown, Instant.parse("2026-12-16T09:00:00Z"), gb))
        assertEquals(nov1, ScanBalance.startOfNextMonthUtc(Instant.parse("2026-10-16T12:00:00Z")))
    }
}
