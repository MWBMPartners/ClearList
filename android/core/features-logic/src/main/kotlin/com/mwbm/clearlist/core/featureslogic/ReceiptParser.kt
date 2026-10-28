package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.common.CurrencyFormat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.util.Locale
import java.util.regex.Pattern
import kotlinx.serialization.json.Json as KotlinJson

/** A regex with ICU's (iOS `NSRegularExpression`) Unicode classes: `\\s`, `\\d` and `\\b` cover all of Unicode. */
internal fun icu(
    pattern: String,
    ignoreCase: Boolean = false,
): Regex = Pattern.compile(pattern, Pattern.UNICODE_CHARACTER_CLASS or (if (ignoreCase) Pattern.CASE_INSENSITIVE else 0)).toRegex()

/** One recognised text line and the OCR engine's confidence in it (0–1). */
public data class OcrLine(
    val text: String,
    val confidence: Float,
)

/**
 * Turns on-device OCR lines into a receipt (iOS `ReceiptScannerService.parse`).
 * Pure text rules, so ML Kit on Android reads receipts the way Vision does on iOS.
 */
public object ReceiptParser {
    /** Lines read with less confidence than this are flagged for review. */
    public const val REVIEW_BELOW: Double = 0.85

    public fun parse(
        lines: List<OcrLine>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ParsedReceipt {
        val texts = lines.map { it.text }
        val items = extractItems(lines)
        return ParsedReceipt(
            storeName = storeName(texts),
            // A misread can land in the future; a receipt never does.
            receiptDate = extractDate(texts, now, zone)?.let { ReceiptDates.clamped(it, now) } ?: now,
            paymentMethod = paymentMethod(texts),
            subtotal = amount(texts, listOf("subtotal", "sub total", "sub-total")),
            tax = amount(texts, listOf("vat", "tax")),
            total =
                amount(texts, listOf("total", "amount due", "balance", "to pay")) ?: items.takeIf { it.isNotEmpty() }?.let { found ->
                    CurrencyFormat.sum(found.map { it.totalPrice })
                },
            items = items,
        )
    }

    /**
     * Names a receipt line can match a list item by (compare with the item's
     * [ProductName.canonical]): the parser's normalised name and the printed name.
     */
    public fun matchKeys(
        name: String,
        normalizedName: String,
    ): Set<String> = listOf(normalizedName, name).map(ProductName::canonical).filter { it.isNotEmpty() }.toSet()

    // Store name

    private val knownStores =
        listOf(
            "tesco",
            "sainsbury",
            "asda",
            "aldi",
            "lidl",
            "morrisons",
            "waitrose",
            "co-op",
            "coop",
            "m&s",
            "marks & spencer",
            "iceland",
            "ocado",
            "amazon",
            "costco",
            "whole foods",
        )

    private fun storeName(lines: List<String>): String {
        lines.take(5).firstOrNull { line -> knownStores.any { it in line.lowercase() } }?.let { return it.trim() }
        return lines.take(3).map { it.trim() }.firstOrNull { it.graphemeCount() in 3..40 } ?: "Unknown Store"
    }

    // Date

    private val months = "Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec"

    private fun formatter(pattern: String): DateTimeFormatter =
        DateTimeFormatter.ofPattern(pattern, Locale.UK).withResolverStyle(ResolverStyle.STRICT)

    /** Two-digit years land in the 100 years starting 80 years ago, as ICU's `yy` does on iOS. */
    private fun shortYear(
        separator: Char,
        now: LocalDate,
    ): DateTimeFormatter =
        DateTimeFormatterBuilder()
            .appendPattern("dd${separator}MM$separator")
            .appendValueReduced(ChronoField.YEAR, 2, 2, now.year - 80)
            .toFormatter(Locale.UK)
            .withResolverStyle(ResolverStyle.STRICT)

    private fun extractDate(
        lines: List<String>,
        now: Instant,
        zone: ZoneId,
    ): Instant? {
        val today = now.atZone(zone).toLocalDate()
        val numeric =
            listOf(
                icu("""\b(\d{2})/(\d{2})/(\d{4})\b""") to formatter("dd/MM/uuuu"),
                icu("""\b(\d{2})-(\d{2})-(\d{4})\b""") to formatter("dd-MM-uuuu"),
                icu("""\b(\d{2})/(\d{2})/(\d{2})\b""") to shortYear('/', today),
                icu("""\b(\d{2})-(\d{2})-(\d{2})\b""") to shortYear('-', today),
                icu("""\b(\d{4})-(\d{2})-(\d{2})\b""") to formatter("uuuu-MM-dd"),
            )
        for (line in lines) {
            for ((regex, format) in numeric) {
                val match = regex.find(line) ?: continue
                try {
                    return LocalDate.parse(match.value, format).atStartOfDay(zone).toInstant()
                } catch (_: DateTimeParseException) {
                    // An impossible date ("31/02/2026"): try the next pattern, as iOS does.
                }
            }
            writtenDate(line)?.let { return it.atStartOfDay(zone).toInstant() }
        }
        return null
    }

    /**
     * "12 Oct 2026", "12th October 2026", "Oct 12, 2026". iOS falls back to
     * `NSDataDetector` for written dates; these are the forms receipts print.
     */
    private fun writtenDate(line: String): LocalDate? {
        val dayFirst = icu("""\b(\d{1,2})(?:st|nd|rd|th)?\s+($months)\w*\.?,?\s+(\d{4})\b""", ignoreCase = true)
        val monthFirst = icu("""\b($months)\w*\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})\b""", ignoreCase = true)
        dayFirst.find(line)?.let { match ->
            val (day, month, year) = match.destructured
            date(year, month, day)?.let { return it }
        }
        monthFirst.find(line)?.let { match ->
            val (month, day, year) = match.destructured
            date(year, month, day)?.let { return it }
        }
        return null
    }

    private fun date(
        year: String,
        month: String,
        day: String,
    ): LocalDate? {
        val monthNumber = months.split('|').indexOfFirst { it.equals(month.take(3), ignoreCase = true) } + 1
        return try {
            LocalDate.of(year.toInt(), monthNumber, day.toInt())
        } catch (_: java.time.DateTimeException) {
            null
        }
    }

    // Payment method

    private val paymentKeywords =
        listOf(
            "apple pay" to "Apple Pay",
            "contactless" to "Contactless",
            "visa" to "Card (Visa)",
            "mastercard" to "Card (Mastercard)",
            "amex" to "Card (Amex)",
            "debit" to "Debit Card",
            "credit" to "Credit Card",
            "card" to "Card",
            "cash" to "Cash",
        )

    private fun paymentMethod(lines: List<String>): String? {
        for (line in lines) {
            val lower = line.lowercase()
            paymentKeywords.firstOrNull { it.first in lower }?.let { return it.second }
        }
        return null
    }

    // Amounts

    /** The last keyword line with a price: receipts print running subtotals before the real total. */
    private fun amount(
        lines: List<String>,
        keywords: List<String>,
    ): Double? {
        var last: Double? = null
        for (line in lines) {
            val lower = line.lowercase()
            if (keywords.none { it in lower }) continue
            // Totals are never negative: skip savings lines such as "TOTAL SAVINGS -1.50".
            price(line)?.takeIf { it >= 0 }?.let { last = it }
        }
        return last
    }

    private val pricePattern = icu("""(-)?[£$€]?\s*(-)?(\d+\.\d{2})""")

    /** The rightmost price on a line ("£12.50", "12.50"); a discount ("-£0.50", "£-0.50") stays negative. */
    private fun price(text: String): Double? {
        val last = pricePattern.findAll(text).lastOrNull() ?: return null
        val value = ReceiptAmount.sanitized(last.groupValues[3].toDoubleOrNull()) ?: return null
        val isNegative = last.groups[1] != null || last.groups[2] != null
        return if (isNegative) -value else value
    }

    // Items

    private val skipKeywords =
        listOf(
            "subtotal",
            "sub total",
            "sub-total",
            "total",
            "amount due",
            "balance",
            "vat",
            "tax",
            "change",
            "cash",
            "card",
            "visa",
            "mastercard",
            "contactless",
            "apple pay",
            "points",
            "clubcard",
            "nectar",
            "thank you",
            "thank",
            "receipt",
            "tel:",
            "www.",
            "http",
            "served by",
            "cashier",
            "till",
            "transaction",
        )

    private fun extractItems(lines: List<OcrLine>): List<ParsedReceiptItem> =
        lines.mapNotNull { (text, confidence) ->
            val trimmed = text.trim()
            val lower = trimmed.lowercase()
            if (trimmed.graphemeCount() < 3 || skipKeywords.any { it in lower }) return@mapNotNull null
            val price = price(trimmed) ?: return@mapNotNull null
            val nameRaw = itemName(trimmed).ifEmpty { return@mapNotNull null }
            val (quantity, name) = quantity(nameRaw)
            val normalizedName = ProductName.canonical(name)
            val (emoji, category) = ItemEmoji.resolve(normalizedName, null)
            ParsedReceiptItem(
                name = name,
                normalizedName = normalizedName,
                emoji = emoji,
                category = category,
                quantity = quantity,
                unitPrice = if (quantity > 1) price / quantity else price,
                totalPrice = price,
                confidence = confidence.toDouble(),
                needsReview = confidence < REVIEW_BELOW,
            )
        }

    private val trailingPrice = icu("""\s*-?\s*[£$€]?\s*-?\d+\.\d{2}\s*[A-Za-z]?\s*$""")

    /** Leading product codes, but not "2 x" quantities. */
    private val leadingCode = icu("""^\d+\s+(?![xX×]\s)""")

    private fun itemName(line: String): String = leadingCode.replace(trailingPrice.replace(line, "").trim(), "").trim()

    /** "2 x Milk", "Milk x 2", "QTY 2 Milk"; a pack size ("WEETABIX 24") or a size ("3XL TEE") is not a quantity. */
    private val quantityPatterns =
        listOf(
            icu("""^(\d+)\s*[xX×]\s+(.+)$""", ignoreCase = true) to 1,
            icu("""^(.+?)\s+[xX×]\s*(\d+)$""", ignoreCase = true) to 2,
            icu("""^QTY\s*(\d+)\s+(.+)$""", ignoreCase = true) to 1,
        )

    private fun quantity(name: String): Pair<Int, String> {
        for ((regex, quantityGroup) in quantityPatterns) {
            val match = regex.find(name) ?: continue
            // Digits beyond a 64-bit count don't parse (iOS: Int); absurd counts are clamped.
            val quantity = ReceiptQuantity.clamped(match.groupValues[quantityGroup].toLongOrNull() ?: 1)
            return quantity to match.groupValues[if (quantityGroup == 1) 2 else 1].trim()
        }
        return 1 to name
    }
}

/**
 * The AI receipt reader's answer as a receipt (iOS `ClaudeReceiptService`):
 * the `parse-receipt` Edge Function's rows and a personal-key reply's JSON.
 * Every amount is sanitised and every product key is re-derived on the device,
 * so lines compare across stores whichever prompt version read them.
 */
public object AiReceipt {
    /** One line as the model reported it; missing fields fall back as iOS does. */
    public data class Line(
        val name: String,
        val normalizedName: String?,
        val quantity: Long?,
        val unitPrice: Double?,
        val totalPrice: Double?,
        val confidence: Double?,
    )

    /** Confidence when the model gives none: below 1, above the review line. */
    public const val DEFAULT_CONFIDENCE: Double = 0.9

    public fun parsed(
        storeName: String?,
        date: String?,
        paymentMethod: String?,
        subtotal: Double?,
        tax: Double?,
        total: Double?,
        lines: List<Line>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ParsedReceipt {
        val items = lines.mapNotNull(::item)
        return ParsedReceipt(
            storeName = storeName ?: "Unknown Store",
            receiptDate = receiptDate(date, now, zone),
            items = items,
            subtotal = ReceiptAmount.sanitized(subtotal),
            tax = ReceiptAmount.sanitized(tax),
            total =
                ReceiptAmount.sanitized(total)
                    ?: items.takeIf { it.isNotEmpty() }?.let { found -> CurrencyFormat.sum(found.map { it.totalPrice }) },
            paymentMethod = paymentMethod,
        )
    }

    /** A personal-key reply's text: JSON, possibly inside a Markdown fence. Null when it isn't a JSON object. */
    public fun parseJson(
        json: String,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ParsedReceipt? {
        val cleaned =
            json
                .trim()
                .replace("```json", "")
                .replace("```", "")
                .trim()
        val root = runCatching { KotlinJson.parseToJsonElement(cleaned) }.getOrNull() as? JsonObject ?: return null
        val lines =
            (root["items"] as? JsonArray).orEmpty().mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                Line(
                    name = row.string("name") ?: return@mapNotNull null,
                    normalizedName = row.string("normalizedName"),
                    quantity = row.wholeNumber("quantity"),
                    unitPrice = row.number("unitPrice"),
                    totalPrice = row.number("totalPrice"),
                    confidence = row.number("confidence"),
                )
            }
        return parsed(
            root.string("storeName"),
            root.string("date"),
            root.string("paymentMethod"),
            root.number("subtotal"),
            root.number("tax"),
            root.number("total"),
            lines,
            now,
            zone,
        )
    }

    /** "YYYY-MM-DD" from the model, never later than now; now when missing or unreadable. */
    public fun receiptDate(
        string: String?,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant {
        val parsed =
            string?.let {
                try {
                    LocalDate
                        .parse(
                            it,
                            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT),
                        ).atStartOfDay(zone)
                        .toInstant()
                } catch (_: DateTimeParseException) {
                    null
                }
            }
        return ReceiptDates.clamped(parsed ?: now, now)
    }

    private fun item(line: Line): ParsedReceiptItem? {
        val totalPrice = ReceiptAmount.sanitized(line.totalPrice) ?: return null
        val normalizedName = ProductName.canonical(line.normalizedName?.trim()?.ifEmpty { null } ?: line.name)
        val quantity = ReceiptQuantity.clamped(line.quantity ?: 1)
        val confidence = (line.confidence ?: DEFAULT_CONFIDENCE).let { if (it.isFinite()) it.coerceIn(0.0, 1.0) else 0.0 }
        val (emoji, category) = ItemEmoji.resolve(normalizedName, null)
        return ParsedReceiptItem(
            name = line.name,
            normalizedName = normalizedName,
            emoji = emoji,
            category = category,
            quantity = quantity,
            unitPrice = ReceiptAmount.sanitized(line.unitPrice) ?: (totalPrice / quantity),
            totalPrice = totalPrice,
            confidence = confidence,
            needsReview = confidence < ReceiptParser.REVIEW_BELOW,
        )
    }

    private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.content

    /** A JSON number (never a string, as Swift's `as? Double` on a decoded object). */
    private fun JsonObject.number(key: String): Double? = primitive(key)?.takeIf { !it.isString }?.doubleOrNull

    /** A JSON number that is a whole 64-bit count (Swift's `as? Int`); null otherwise. */
    private fun JsonObject.wholeNumber(key: String): Long? {
        val value = number(key) ?: return null
        return if (value % 1.0 == 0.0 && value >= Long.MIN_VALUE && value < Long.MAX_VALUE) value.toLong() else null
    }
}

/** Whether OCR text from a photo looks like a receipt (iOS `ReceiptPhotoDetector.looksLikeReceipt`). */
public object ReceiptPhotoDetector {
    private val keywords = listOf("total", "subtotal", "vat", "tax", "change", "cash", "card", "receipt", "items", "qty", "price")

    /** At least three receipt words and a currency marker for the app's currency (pounds always count). */
    public fun looksLikeReceipt(
        lines: List<String>,
        currencyMarkers: Set<String>,
    ): Boolean {
        val joined = lines.joinToString(" ").lowercase()
        val hasCurrency = currencyMarkers.any { it.isNotEmpty() && it in joined }
        return keywords.count { it in joined } >= 3 && hasCurrency
    }

    /** "£" and "gbp" always; the currency's code and symbol, and a symbol's bare sign ("US$" → "$"). */
    public fun currencyMarkers(
        code: String,
        symbol: String,
    ): Set<String> {
        val bareSign = symbol.filter { !it.isLetter() && !it.isWhitespace() }
        return setOf("£", "gbp", code.lowercase(), symbol.lowercase(), bareSign).filter { it.isNotEmpty() }.toSet()
    }
}
