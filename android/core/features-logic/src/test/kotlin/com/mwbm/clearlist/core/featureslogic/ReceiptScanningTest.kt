package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The receipt scanner's pure parts (M11b): the PDF render size (iOS `ReceiptPDF`), the upload size, and the on-device
 * read: the recognised text of three synthetic receipts (RecordedReceiptOcr, Apple Vision's output on
 * tools/generate_receipt_fixtures.py's images) put back into printed lines ([OcrLayout]) and parsed ([ReceiptParser]).
 */
class ReceiptScanningTest {
    private val london = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-10-29T10:00:00Z")

    private fun day(date: String): Instant = LocalDate.parse(date).atStartOfDay(london).toInstant()

    private fun quad(
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
    ) = OcrQuad(left, top, right, top, right, bottom, left, bottom)

    // PDF pages and uploads

    /** iOS Round2ShoppingTests `pdfPagesRenderAtABoundedSize`. */
    @Test
    fun `pdf pages render at a bounded size`() {
        assertEquals(2.0, ReceiptPdf.renderScale(595.0, 842.0))
        val poster = ReceiptPdf.renderScale(14_400.0, 14_400.0) ?: 0.0
        assertTrue(poster * 14_400 <= ReceiptPdf.MAX_PIXEL_DIMENSION)
        assertNull(ReceiptPdf.renderScale(0.0, 0.0))
        assertNull(ReceiptPdf.renderScale(Double.NaN, 10.0))
    }

    @Test
    fun `a page renders at twice its size in points, its sides rounded, and a long one fits 4096`() {
        assertEquals(1190 to 1684, ReceiptPdf.renderSize(595.0, 842.0))
        assertEquals(1225 to 1585, ReceiptPdf.renderSize(612.5, 792.25))
        // A till roll exported as one tall page: the longest side fits, the other in proportion.
        assertEquals(309 to 4096, ReceiptPdf.renderSize(226.0, 3000.0))
        assertNull(ReceiptPdf.renderSize(0.5, 800.0))
        assertNull(ReceiptPdf.renderSize(Double.POSITIVE_INFINITY, 800.0))
    }

    @Test
    fun `an upload is at most 2000 pixels on its longest side and tries 85 percent first`() {
        assertEquals(1500 to 2000, ReceiptUpload.targetSize(3024, 4032))
        assertEquals(2000 to 1500, ReceiptUpload.targetSize(4032, 3024))
        assertEquals(1179 to 1500, ReceiptUpload.targetSize(1179, 1500))
        // A very thin panorama still has a pixel to draw.
        assertEquals(2000 to 1, ReceiptUpload.targetSize(40_000, 2))
        assertEquals(listOf(85, 75, 65, 55, 45, 35, 25, 15, 10), ReceiptUpload.qualities)
        assertEquals(4_194_304, ReceiptUpload.MAX_BYTES)
    }

    // Putting the lines back together

    @Test
    fun `a till receipt's price column joins its names line by line`() {
        val lines = OcrLayout.lines(RecordedReceiptOcr.tescoTill).map { it.text }
        assertEquals(
            listOf(
                "TESCO",
                "Express Islington",
                "VAT No: GB 220 4302 31",
                "BRITISH SEMI SKIMMED MILK 1.45",
                "HOVIS SOFT WHITE BREAD 1.40",
                "2 x FREE RANGE EGGS 6PK 3.70",
                "BANANAS LOOSE 0.95",
                "MATURE CHEDDAR 400G 3.25",
                "WEETABIX 24 2.85",
                "SUBTOTAL 13.60",
                "TOTAL 13.60",
                "VISA CONTACTLESS 13.60",
                "14/10/2026 18:42 TILL 3",
                "THANK YOU FOR SHOPPING",
            ),
            lines,
        )
    }

    @Test
    fun `a tilted photo's lines are found once the tilt is taken out`() {
        val lines = OcrLayout.lines(RecordedReceiptOcr.sainsburysPhoto).map { it.text }
        assertEquals(
            listOf(
                "Sainsbury's",
                "Camden Town",
                "SAINSBURYS CHICKEN BREAST 4.50",
                "BASMATI RICE 1KG 2.10",
                "RED PEPPERS X3 1.60",
                "LEMONADE 2L 0.75",
                "NECTAR PRICE SAVING -0.50",
                "WHOLE MILK 4 PINTS 1.65",
                "BALANCE DUE 10.10",
                "DEBIT CARD 10.10",
                "21-10-2026 09:15",
                "Thank you",
            ),
            lines,
        )
    }

    @Test
    fun `a line keeps the lowest confidence of its parts, and parts with no position come last`() {
        val lines =
            OcrLayout.lines(
                listOf(
                    OcrFragment("1.20", 0.6f, quad(400.0, 100.0, 460.0, 126.0)),
                    OcrFragment("unplaced", 0.9f, null),
                    OcrFragment("  ", 1f, quad(0.0, 0.0, 10.0, 10.0)),
                    OcrFragment(" MILK ", 0.98f, quad(20.0, 101.0, 120.0, 125.0)),
                    OcrFragment("TESCO", 1f, quad(20.0, 40.0, 140.0, 70.0)),
                ),
            )
        assertEquals(listOf(OcrLine("TESCO", 1f), OcrLine("MILK 1.20", 0.6f), OcrLine("unplaced", 0.9f)), lines)
    }

    @Test
    fun `rows a little apart stay apart, however the photo is turned`() {
        // Two rows 36 px apart, each a name and a price, turned 4 degrees about the origin.
        val turn = Math.toRadians(4.0)

        fun turned(
            text: String,
            left: Double,
            top: Double,
            right: Double,
            bottom: Double,
        ): OcrFragment {
            fun x(
                px: Double,
                py: Double,
            ) = px * cos(turn) - py * sin(turn)

            fun y(
                px: Double,
                py: Double,
            ) = px * sin(turn) + py * cos(turn)
            return OcrFragment(
                text,
                1f,
                OcrQuad(
                    x(left, top),
                    y(left, top),
                    x(right, top),
                    y(right, top),
                    x(right, bottom),
                    y(right, bottom),
                    x(left, bottom),
                    y(left, bottom),
                ),
            )
        }
        val fragments =
            listOf(
                turned("1.45", 480.0, 200.0, 540.0, 226.0),
                turned("2.10", 480.0, 236.0, 540.0, 262.0),
                turned("SEMI SKIMMED MILK", 20.0, 200.0, 300.0, 226.0),
                turned("BASMATI RICE", 20.0, 236.0, 220.0, 262.0),
            )
        assertEquals(listOf("SEMI SKIMMED MILK 1.45", "BASMATI RICE 2.10"), OcrLayout.lines(fragments).map { it.text })
    }

    // Reading the receipts

    @Test
    fun `a till receipt reads as six items, its date, payment and totals`() {
        val receipt = ReceiptParser.parse(OcrLayout.lines(RecordedReceiptOcr.tescoTill), now, london)
        assertEquals("TESCO", receipt.storeName)
        assertEquals(day("2026-10-14"), receipt.receiptDate)
        assertEquals("Contactless", receipt.paymentMethod)
        assertEquals(13.60, receipt.subtotal)
        assertEquals(13.60, receipt.total)
        assertNull(receipt.tax)
        assertEquals(
            listOf(
                "BRITISH SEMI SKIMMED MILK",
                "HOVIS SOFT WHITE BREAD",
                "FREE RANGE EGGS 6PK",
                "BANANAS LOOSE",
                "MATURE CHEDDAR 400G",
                "WEETABIX 24",
            ),
            receipt.items.map { it.name },
        )
        assertEquals(listOf(1, 1, 2, 1, 1, 1), receipt.items.map { it.quantity })
        assertEquals(listOf(1.45, 1.40, 3.70, 0.95, 3.25, 2.85), receipt.items.map { it.totalPrice })
        assertEquals(1.85, receipt.items[2].unitPrice)
        // Vision was sure of every line, so none needs review.
        assertTrue(receipt.items.none { it.needsReview })
    }

    @Test
    fun `a photographed receipt reads its lines, skips the loyalty saving and takes the balance due`() {
        val receipt = ReceiptParser.parse(OcrLayout.lines(RecordedReceiptOcr.sainsburysPhoto), now, london)
        assertEquals("Sainsbury's", receipt.storeName)
        assertEquals(day("2026-10-21"), receipt.receiptDate)
        assertEquals("Debit Card", receipt.paymentMethod)
        assertEquals(10.10, receipt.total)
        assertEquals(
            listOf("SAINSBURYS CHICKEN BREAST", "BASMATI RICE 1KG", "RED PEPPERS", "LEMONADE 2L", "WHOLE MILK 4 PINTS"),
            receipt.items.map { it.name },
        )
        assertEquals(3, receipt.items[2].quantity)
        assertEquals(1.60, receipt.items[2].totalPrice)
    }

    @Test
    fun `a screenshot of an emailed receipt reads its written date and Apple Pay`() {
        val receipt = ReceiptParser.parse(OcrLayout.lines(RecordedReceiptOcr.cornerShopScreenshot), now, london)
        assertEquals("Corner Shop", receipt.storeName)
        assertEquals(day("2026-10-12"), receipt.receiptDate)
        assertEquals("Apple Pay", receipt.paymentMethod)
        assertEquals(9.09, receipt.subtotal)
        assertEquals(9.09, receipt.total)
        assertEquals(
            listOf("Semi skimmed milk 2 pints", "Free range eggs 6 pack", "Bananas", "Sourdough loaf", "Orange juice 1L"),
            receipt.items.map { it.name },
        )
        assertEquals(listOf(1.30, 2.20, 0.89, 2.75, 1.95), receipt.items.map { it.totalPrice })
    }

    @Test
    fun `Vision's observations in its own order, as iOS parses them, leave the prices off the names`() {
        // iOS hands Vision's observations to the parser as they come (ServicesReceiptScannerService.swift:63-66): the
        // names column, then the prices, so a till receipt's lines have no prices and nothing reads as an item.
        val asIosReadsIt = RecordedReceiptOcr.tescoTill.map { OcrLine(it.text, it.confidence) }
        val receipt = ReceiptParser.parse(asIosReadsIt, now, london)
        assertEquals(emptyList(), receipt.items)
        assertEquals("TESCO", receipt.storeName)
    }
}
