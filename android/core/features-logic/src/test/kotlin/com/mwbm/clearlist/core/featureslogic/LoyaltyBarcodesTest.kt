package com.mwbm.clearlist.core.featureslogic

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Port of iOS Cycle1EAN13Tests, plus each barcode read back by an independent
 * decoder (so a scanner at the till accepts it), the format fallbacks, the
 * bar layout and the point-value wording.
 */
class LoyaltyBarcodesTest {
    @Test
    fun `encodes the known EAN-13 bit pattern`() {
        val modules = assertNotNull(Ean13.modules("4006381333931"))
        val expected =
            "101" +
                "0001101" + "0100111" + "0101111" + "0111101" + "0001001" + "0110011" + // 0L 0G 6L 3L 8G 1G
                "01010" +
                "1000010" + "1000010" + "1000010" + "1110100" + "1000010" + "1100110" + // 3 3 3 9 3 1 (R)
                "101"
        assertEquals(95, modules.size)
        assertEquals(expected, modules.joinToString("") { if (it) "1" else "0" })
    }

    @Test
    fun `check digit matches the standard`() {
        assertEquals(1, Ean13.checkDigit(listOf(4, 0, 0, 6, 3, 8, 1, 3, 3, 3, 9, 3)))
        assertEquals(0, Ean13.checkDigit(listOf(5, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0)))
        assertEquals(95, Ean13.modules("5012345678900")?.size)
    }

    @Test
    fun `rejects codes that are not valid EAN-13`() {
        assertNull(Ean13.modules("4006381333932")) // wrong check digit
        assertNull(Ean13.modules("400638133393")) // 12 digits
        assertNull(Ean13.modules("634004012345678901")) // 18-digit member number
        assertNull(Ean13.modules("40063813339A1"))
        // ':' is "10" to a naive digit reading, so this passes the check sum; it still isn't a digit.
        assertNull(Ean13.modules(":006381333935"))
        assertNull(Ean13.modules("٤٠٠٦٣٨١٣٣٣٩٣١")) // Arabic-Indic digits aren't ASCII
        assertNull(Ean13.modules(""))
    }

    /** Draws rows of modules as pixels (4 per module, with a quiet zone) and decodes them. */
    private fun decode(
        rows: List<List<Boolean>>,
        format: BarcodeFormat,
    ): String {
        val scale = 4
        val quiet = 12
        val height = if (rows.size == 1) 40 else rows.size
        val width = (rows[0].size + quiet * 2) * scale
        val pixelsHigh = (height + quiet * 2) * scale
        val pixels = IntArray(width * pixelsHigh) { 0xFFFFFF }
        for (y in 0 until pixelsHigh) {
            val row = rows[if (rows.size == 1) 0 else (y / scale - quiet).coerceIn(0, rows.size - 1)]
            val inside = y / scale in quiet until quiet + height
            for (x in 0 until width) {
                val module = x / scale - quiet
                if (inside && module in row.indices && row[module]) pixels[y * width + x] = 0
            }
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, pixelsHigh, pixels)))
        return MultiFormatReader()
            .decode(
                bitmap,
                mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(format), DecodeHintType.TRY_HARDER to true),
            ).text
    }

    @Test
    fun `every barcode reads back as its number`() {
        val ean = assertIs<LoyaltyBarcode.Ean13Bars>(LoyaltyBarcode.make("4006381333931", "EAN13"))
        assertEquals("4006381333931", decode(listOf(ean.modules), BarcodeFormat.EAN_13))
        // Every first digit picks its own L/G parity for the left half; all of them scan.
        for (code in listOf(
            "0006381333935",
            "1006381333934",
            "2006381333933",
            "3006381333932",
            "4006381333931",
            "5006381333930",
            "6006381333939",
            "7006381333938",
            "8006381333937",
            "9006381333936",
        )) {
            assertEquals(code, decode(listOf(assertNotNull(Ean13.modules(code))), BarcodeFormat.EAN_13))
        }
        // Spaces as printed on the card are ignored.
        assertIs<LoyaltyBarcode.Ean13Bars>(LoyaltyBarcode.make("4006381 333931", "ean13"))

        val member = assertIs<LoyaltyBarcode.Matrix>(LoyaltyBarcode.make("634004012345678901", "ean13"))
        assertEquals(1, member.rows.size)
        assertEquals("634004012345678901", decode(member.rows, BarcodeFormat.CODE_128))

        val nectar = assertIs<LoyaltyBarcode.Matrix>(LoyaltyBarcode.make("98263000123456", "code128"))
        assertEquals("98263000123456", decode(nectar.rows, BarcodeFormat.CODE_128))
        assertIs<LoyaltyBarcode.Matrix>(LoyaltyBarcode.make("ABC-123", null))

        val lidl = assertIs<LoyaltyBarcode.Matrix>(LoyaltyBarcode.make("LIDLPLUS:12345", "QR"))
        assertEquals(lidl.width, lidl.rows.size)
        assertEquals("LIDLPLUS:12345", decode(lidl.rows, BarcodeFormat.QR_CODE))
    }

    @Test
    fun `numbers that can't be encoded give no barcode`() {
        assertNull(LoyaltyBarcode.make("", "code128"))
        assertNull(LoyaltyBarcode.make("café", "qr"))
        assertNull(LoyaltyBarcode.make("１２３", "code128")) // full-width digits aren't ASCII
    }

    @Test
    fun `bars snap to whole units and centre in the quiet zone`() {
        // 95 modules + 18 quiet = 113 units: 340 px gives 3 px modules, centred.
        assertEquals(BarLayout(3, 27), BarLayout.of(95, 340))
        assertEquals(BarLayout(3, 27), BarLayout.of(95, 339))
        assertEquals(BarLayout(2, 66), BarLayout.of(95, 322))
        // Narrower than the code: one unit per module, overflowing evenly.
        assertEquals(BarLayout(1, -18), BarLayout.of(95, 60))
    }

    /** [matrix]'s picture, quiet zone included, a row of '#' (dark) and '.' per line. */
    private fun picture(matrix: LoyaltyBarcode.Matrix): List<String> =
        (0 until matrix.imageHeight).map { y ->
            (0 until matrix.imageWidth).joinToString("") { x -> if (matrix.isDark(x, y)) "#" else "." }
        }

    /**
     * Core Image's pictures (iOS `CICode128BarcodeGenerator` and `CIQRCodeGenerator` with their default inputs, as
     * `LoyaltyBarcode.generated` uses them), printed on macOS 26 for the debug gallery's Nectar and Lidl Plus numbers.
     * The Code 128 is Core Image's module for module, in the same quiet zone. The QR code is the same size with the
     * same one-module margin, but not the same modules: Core Image encodes the number's bytes, and ZXing writes digits
     * in its numeric mode (both read back as the number; a long number can make Core Image's code a size larger).
     */
    @Test
    fun `Code 128 pictures are Core Image's, module for module, and QR codes its size`() {
        val nectar = assertIs<LoyaltyBarcode.Matrix>(LoyaltyBarcode.make("9826300012345678", "code128"))
        assertEquals(143, nectar.imageWidth)
        assertEquals(52, nectar.imageHeight)
        val bars =
            "..........##.#..###..####.#...#.###..#..##.##.##.##...##.##..##..#.##..###..#...#.##...###...#.##.##" +
                "....#.#..#.#..####..##...###.#.##.........."
        val blank = ".".repeat(143)
        assertEquals(List(10) { blank } + List(32) { bars } + List(10) { blank }, picture(nectar))

        val lidl = assertIs<LoyaltyBarcode.Matrix>(LoyaltyBarcode.make("4821773019", "qr"))
        val coreImage =
            listOf(
                ".......................",
                ".#######...###.#######.",
                ".#.....#.#...#.#.....#.",
                ".#.###.#...###.#.###.#.",
                ".#.###.#..#....#.###.#.",
                ".#.###.#.#.#.#.#.###.#.",
                ".#.....#.....#.#.....#.",
                ".#######.#.#.#.#######.",
                "............##.........",
                ".#.#.#.#....#....#..#..",
                ".#..###.##.#...#..#.##.",
                ".##.##.#.##..#...#...#.",
                ".#.##....###...#...###.",
                ".....#.##.##.#.#.#.##..",
                ".........#.##.#.#......",
                ".#######..#.#.###.##...",
                ".#.....#..#####.###.##.",
                ".#.###.#.##.#.###....#.",
                ".#.###.#...#...##..##..",
                ".#.###.#.#.#.#...###.#.",
                ".#.....#..#....##.##...",
                ".#######.#...#.#.###.#.",
                ".......................",
            )
        val android = picture(lidl)
        assertEquals(coreImage.size, android.size)
        assertEquals(coreImage[0].length, lidl.imageWidth)
        // The margin, the three finder patterns and their separators, and the timing patterns are the same.
        val fixed: (Int, Int) -> Boolean = { x, y ->
            x == 0 || y == 0 || x == 22 || y == 22 || (x <= 8 && y <= 8) || (x >= 14 && y <= 8) || (x <= 8 && y >= 14) || x == 7 || y == 7
        }
        for (y in 0 until 23) {
            for (x in 0 until 23) {
                if (fixed(x, y)) assertEquals(coreImage[y][x], android[y][x], "($x, $y)")
            }
        }
    }

    @Test
    fun `point values read in pence or cents`() {
        assertEquals("0.5p", PointValue.text(0.5, "GBP"))
        assertEquals("1.0 cents", PointValue.text(1.0, "EUR"))
        assertEquals("pence", PointValue.unit("GBP"))
        assertEquals("cents", PointValue.unit("USD"))
    }
}
