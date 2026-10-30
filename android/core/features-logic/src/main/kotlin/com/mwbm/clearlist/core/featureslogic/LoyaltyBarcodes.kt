package com.mwbm.clearlist.core.featureslogic

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.WriterException
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale

/** EAN-13 bars: 95 modules (start guard, six left digits, centre guard, six right digits, end guard), as iOS `EAN13` draws them. */
public object Ean13 {
    /** Left-hand odd-parity ("L") patterns for 0–9. "R" is the complement, "G" is "R" reversed. */
    private val lPatterns: List<List<Boolean>> =
        listOf("0001101", "0011001", "0010011", "0111101", "0100011", "0110001", "0101111", "0111011", "0110111", "0001011")
            .map { pattern -> pattern.map { it == '1' } }

    /** L/G parity of the six left digits, chosen by the first (implicit) digit. */
    private val leftParity = listOf("LLLLLL", "LLGLGG", "LLGGLG", "LLGGGL", "LGLLGG", "LGGLLG", "LGGGLL", "LGLGLG", "LGLGGL", "LGGLGL")

    /** Modules (true = bar) for a 13-digit code; null unless it's 13 ASCII digits with the right check digit. */
    public fun modules(code: String): List<Boolean>? {
        if (code.length != 13 || code.any { it !in '0'..'9' }) return null
        val digits = code.map { it - '0' }
        if (checkDigit(digits.take(12)) != digits[12]) return null
        val parity = leftParity[digits[0]]
        val modules = mutableListOf(true, false, true)
        for ((index, digit) in digits.subList(1, 7).withIndex()) {
            val l = lPatterns[digit]
            modules += if (parity[index] == 'L') l else l.reversed().map { !it }
        }
        modules += listOf(false, true, false, true, false)
        for (digit in digits.subList(7, 13)) modules += lPatterns[digit].map { !it }
        modules += listOf(true, false, true)
        return modules
    }

    /** The check digit for the first 12 digits (weights 1, 3, 1, 3, …). */
    public fun checkDigit(digits: List<Int>): Int {
        val sum = digits.withIndex().sumOf { (index, digit) -> digit * if (index % 2 == 0) 1 else 3 }
        return (10 - sum % 10) % 10
    }
}

/** A loyalty card's barcode, made once per card number (iOS `LoyaltyBarcode`). */
public sealed interface LoyaltyBarcode {
    /** EAN-13 bars, drawn by [BarLayout]. */
    public data class Ean13Bars(
        val modules: List<Boolean>,
    ) : LoyaltyBarcode

    /** A generated Code 128 (one row) or QR code (a square): [rows] of [width] modules each, true = dark. */
    public data class Matrix(
        val width: Int,
        val rows: List<List<Boolean>>,
    ) : LoyaltyBarcode {
        /** A Code 128's single row of bars, rather than a QR code's square. */
        val isBars: Boolean get() = rows.size == 1

        /**
         * The quiet zone Core Image draws around the code, in modules (iOS `CICode128BarcodeGenerator`'s
         * `inputQuietSpace`, 10, on every side; `CIQRCodeGenerator`'s one-module margin).
         */
        val quietZone: Int get() = if (isBars) CODE_128_QUIET_ZONE else QR_QUIET_ZONE

        /** The picture's width in modules, quiet zone included (Core Image's 143 for a 16-digit Code 128, 23 for a small QR). */
        val imageWidth: Int get() = width + 2 * quietZone

        /** Its height: a Code 128's bars are 32 modules tall (`inputBarcodeHeight`), so 52 with the quiet zone. */
        val imageHeight: Int get() = (if (isBars) CODE_128_HEIGHT else rows.size) + 2 * quietZone

        /** Whether the module at ([x], [y]) of the picture (quiet zone included, top left first) is dark. */
        public fun isDark(
            x: Int,
            y: Int,
        ): Boolean {
            val column = x - quietZone
            val row = y - quietZone
            if (column !in 0 until width || row < 0 || row >= imageHeight - 2 * quietZone) return false
            return rows[if (isBars) 0 else row][column]
        }

        private companion object {
            const val CODE_128_QUIET_ZONE = 10
            const val CODE_128_HEIGHT = 32
            const val QR_QUIET_ZONE = 1
        }
    }

    public companion object {
        /**
         * "qr" makes a QR code; "ean13" encodes a valid EAN-13 (spaces ignored)
         * and falls back to Code 128 for anything else, such as a longer member
         * number; every other format is Code 128. Null when the number can't be
         * encoded (Code 128 and QR take ASCII, as on iOS).
         */
        public fun make(
            number: String,
            format: String?,
        ): LoyaltyBarcode? {
            if (number.isEmpty() || number.any { it.code > 127 }) return null
            return when (format?.lowercase(Locale.ROOT)) {
                "qr" -> generated(number, BarcodeFormat.QR_CODE)
                "ean13" ->
                    Ean13.modules(number.filter { !it.isWhitespace() })?.let(::Ean13Bars)
                        ?: generated(number, BarcodeFormat.CODE_128)
                else -> generated(number, BarcodeFormat.CODE_128)
            }
        }

        private fun generated(
            message: String,
            format: BarcodeFormat,
        ): Matrix? {
            val hints =
                buildMap<EncodeHintType, Any> {
                    put(EncodeHintType.MARGIN, 0)
                    // Core Image's default QR correction level.
                    if (format == BarcodeFormat.QR_CODE) put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M)
                }
            val matrix =
                try {
                    MultiFormatWriter().encode(message, format, 0, 0, hints)
                } catch (_: WriterException) {
                    return null
                } catch (_: IllegalArgumentException) {
                    return null
                }
            val height = if (format == BarcodeFormat.CODE_128) 1 else matrix.height
            return Matrix(matrix.width, (0 until height).map { y -> (0 until matrix.width).map { x -> matrix[x, y] } })
        }
    }
}

/** Where EAN-13 bars go: whole-unit module widths inside a quiet zone of nine modules each side (iOS `EAN13BarcodeView`). */
public data class BarLayout(
    val moduleWidth: Int,
    val originX: Int,
) {
    public companion object {
        public const val QUIET_ZONE_MODULES: Int = 9

        public fun of(
            modules: Int,
            availableWidth: Int,
        ): BarLayout {
            val moduleWidth = maxOf(1, availableWidth / (modules + QUIET_ZONE_MODULES * 2))
            return BarLayout(moduleWidth, Math.floorDiv(availableWidth - moduleWidth * modules, 2))
        }
    }
}

/** A point's value is stored in hundredths of the currency: pence for GBP, cents otherwise (iOS `PointValue`). */
public object PointValue {
    public fun unit(currencyCode: String): String = if (currencyCode == "GBP") "pence" else "cents"

    /** "0.5p" for GBP, "0.5 cents" otherwise. */
    public fun text(
        value: Double,
        currencyCode: String,
    ): String {
        val number = CsvExport.printf(value, 1)
        return if (currencyCode == "GBP") "${number}p" else "$number cents"
    }
}
