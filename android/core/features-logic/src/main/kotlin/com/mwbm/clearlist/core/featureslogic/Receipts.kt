package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/** Quantities a receipt line can carry (iOS `ReceiptQuantity`): absurd counts are clamped so sums stay far from overflow. */
public object ReceiptQuantity {
    public val range: IntRange = 1..999

    public fun clamped(quantity: Long): Int = quantity.coerceIn(range.first.toLong(), range.last.toLong()).toInt()

    public fun clamped(quantity: Int): Int = quantity.coerceIn(range)
}

/** A receipt can't be from the future (iOS `ReceiptDates`). */
public object ReceiptDates {
    public fun clamped(
        date: Instant,
        now: Instant = Instant.now(),
    ): Instant = minOf(date, now)
}

/** Money read from outside the app (OCR, AI, synced rows): finite or nothing (iOS `ReceiptAmount`). */
public object ReceiptAmount {
    /** Largest amount kept; beyond this a value is a misread, and sums stay exact in pennies. */
    public const val LIMIT: Double = 10_000_000.0

    public fun sanitized(value: Double?): Double? = value?.takeIf { it.isFinite() && abs(it) <= LIMIT }
}

/** One line of a stored receipt (iOS `ReceiptItem`). */
public data class ReceiptItem(
    val id: UUID = UUID.randomUUID(),
    val name: String,
    /** The cross-store product key ([ProductName.canonical]). */
    val normalizedName: String = ProductName.canonical(name),
    val emoji: String = "📦",
    val category: AisleCategory = AisleCategory.OTHER,
    val quantity: Int = 1,
    val unitPrice: Double,
    val totalPrice: Double = quantity * unitPrice,
    val confidence: Double = 1.0,
    val needsReview: Boolean = false,
    val isVerified: Boolean = false,
) {
    /**
     * A product bought: a finite, positive line. Savings, coupons and refunds
     * (zero or negative lines) still count toward the total, but not as purchases.
     */
    val isPurchaseLine: Boolean
        get() = (ReceiptAmount.sanitized(totalPrice) ?: 0.0) > 0 && ReceiptAmount.sanitized(unitPrice) != null

    /** The quantity within [ReceiptQuantity.range], whatever an old or synced row holds. */
    val safeQuantity: Int get() = ReceiptQuantity.clamped(quantity)

    public companion object {
        /** iOS's initialiser: the key from the name when none is given, and low confidence always flagged. */
        public fun create(
            name: String,
            normalizedName: String? = null,
            emoji: String = "📦",
            category: AisleCategory = AisleCategory.OTHER,
            quantity: Int = 1,
            unitPrice: Double,
            totalPrice: Double? = null,
            confidence: Double = 1.0,
            needsReview: Boolean = false,
            isVerified: Boolean = false,
        ): ReceiptItem =
            ReceiptItem(
                name = name,
                normalizedName = normalizedName ?: ProductName.canonical(name),
                emoji = emoji,
                category = category,
                quantity = quantity,
                unitPrice = unitPrice,
                totalPrice = totalPrice ?: (quantity * unitPrice),
                confidence = confidence,
                needsReview = needsReview || confidence < ReceiptParser.REVIEW_BELOW,
                isVerified = isVerified,
            )
    }
}

/**
 * A stored receipt: only what was read from it, never the photo (iOS `Receipt`;
 * iOS once stored photos and clears them at launch, Android never stored any).
 */
public data class Receipt(
    val id: UUID = UUID.randomUUID(),
    val storeName: String,
    val storeAddress: String? = null,
    val receiptDate: Instant = Instant.now(),
    val subtotal: Double? = null,
    val tax: Double? = null,
    val total: Double,
    val currency: String = "GBP",
    val paymentMethod: String? = null,
    val isFullyVerified: Boolean = false,
    val notes: String? = null,
    val loyaltyCardId: UUID? = null,
    val householdMemberId: UUID? = null,
    val createdAt: Instant = Instant.now(),
    val estimatedTotalCalories: Double? = null,
    val nutritionDataAvailable: Boolean = false,
    val items: List<ReceiptItem> = emptyList(),
) {
    /** The lines to show: each id once (a synced line can briefly appear twice). */
    val uniqueItems: List<ReceiptItem> get() = items.distinctBy { it.id }

    val itemCount: Int get() = uniqueItems.size

    /** 🏪 for a known supermarket, else 🧾. */
    val storeEmoji: String
        get() {
            val lower = storeName.lowercase()
            val known = listOf("tesco", "sainsbury", "asda", "aldi", "lidl", "morrisons", "waitrose", "co-op", "coop", "m&s", "marks")
            return if (known.any { it in lower }) "🏪" else "🧾"
        }

    /** Plain-text export of the receipt (iOS `exportText`), amounts in the app's currency. */
    public fun exportText(
        currencyCode: String,
        locale: Locale = Locale.getDefault(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        fun money(value: Double) = CurrencyFormat.asCurrency(value, currencyCode, locale)
        val lines = mutableListOf<String>()
        lines += "$storeEmoji $storeName"
        lines +=
            DateTimeFormatter
                .ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(locale)
                .withZone(zone)
                .format(receiptDate)
        lines += ""
        for (item in uniqueItems.sortedBy { it.category.raw }) {
            val quantity = if (item.quantity > 1) "${item.quantity}x " else ""
            lines += "${item.emoji} $quantity${item.name}  ${money(item.totalPrice)}"
        }
        lines += ""
        subtotal?.let { lines += "Subtotal: ${money(it)}" }
        tax?.let { lines += "Tax: ${money(it)}" }
        lines += "Total: ${money(total)}"
        return lines.joinToString("\n")
    }

    public companion object {
        /** The receipts list's total sort: a non-finite total sorts as zero (iOS `ReceiptsHistoryView.sortAmount`). */
        public fun sortAmount(receipt: Receipt): Double = ReceiptAmount.sanitized(receipt.total) ?: 0.0
    }
}

/** A receipt as read, before review (iOS `ParsedReceipt`). */
public data class ParsedReceipt(
    val storeName: String = "Unknown Store",
    val storeAddress: String? = null,
    val receiptDate: Instant = Instant.now(),
    val items: List<ParsedReceiptItem> = emptyList(),
    val subtotal: Double? = null,
    val tax: Double? = null,
    val total: Double? = null,
    val paymentMethod: String? = null,
)

/** One line as read (iOS `ParsedReceiptItem`). */
public data class ParsedReceiptItem(
    val id: UUID = UUID.randomUUID(),
    val name: String,
    val normalizedName: String,
    val emoji: String,
    val category: AisleCategory,
    val quantity: Int,
    val unitPrice: Double,
    val totalPrice: Double,
    val confidence: Double,
    val needsReview: Boolean,
)

/** A row on the review screen (iOS `EditableReceiptItem`). */
public data class EditableReceiptItem(
    val id: UUID = UUID.randomUUID(),
    val name: String,
    /** Key shared with past receipts for price history and basket tracking. */
    val normalizedName: String,
    val emoji: String,
    val category: AisleCategory,
    val quantity: Int,
    val unitPrice: Double,
    val unitPriceText: String,
    val totalPrice: Double,
    val confidence: Double,
    val needsReview: Boolean,
    val isVerified: Boolean = false,
) {
    /** The total from quantity × unit price. */
    public fun recalculated(): EditableReceiptItem = copy(totalPrice = quantity * unitPrice)

    /** The unit price from its text field (kept when unreadable), then the total. */
    public fun recalculatedFromUnitPrice(locale: Locale = Locale.getDefault()): EditableReceiptItem =
        copy(unitPrice = CurrencyFormat.parseInput(unitPriceText, locale) ?: unitPrice).recalculated()

    public companion object {
        public fun from(parsed: ParsedReceiptItem): EditableReceiptItem =
            EditableReceiptItem(
                id = parsed.id,
                name = parsed.name,
                normalizedName = parsed.normalizedName.ifEmpty { ProductName.canonical(parsed.name) },
                emoji = parsed.emoji,
                category = parsed.category,
                quantity = parsed.quantity,
                unitPrice = parsed.unitPrice,
                unitPriceText = priceText(parsed.unitPrice),
                totalPrice = parsed.totalPrice,
                confidence = parsed.confidence,
                needsReview = parsed.needsReview,
            )

        /** A line the user adds by hand. */
        public fun typed(
            name: String,
            unitPrice: Double,
            confidence: Double,
            needsReview: Boolean,
        ): EditableReceiptItem {
            val (emoji, category) =
                com.mwbm.clearlist.core.catalog.ItemEmoji
                    .resolve(name, null)
            return EditableReceiptItem(
                name = name,
                normalizedName = ProductName.canonical(name),
                emoji = emoji,
                category = category,
                quantity = 1,
                unitPrice = unitPrice,
                unitPriceText = priceText(unitPrice),
                totalPrice = unitPrice,
                confidence = confidence,
                needsReview = needsReview,
            )
        }

        /** Swift's `String(format: "%.2f")`: always a dot, whatever the locale, the binary value rounded half to even. */
        private fun priceText(value: Double) = CsvExport.printf(value, 2)
    }
}

/** The review screen's edits (iOS `ReceiptReviewEditing`). */
public object ReceiptReviewEditing {
    public val standardPaymentOptions: List<String> =
        listOf("", "Card", "Cash", "Contactless", "Apple Pay", "Card (Visa)", "Card (Mastercard)", "Debit Card", "Credit Card")

    /** The rows with [id]'s replaced by [value]; null when that row was removed (a late write is dropped). */
    public fun update(
        items: List<EditableReceiptItem>,
        id: UUID,
        value: EditableReceiptItem,
    ): List<EditableReceiptItem>? {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return null
        return items.toMutableList().also { it[index] = value }
    }

    public fun remove(
        items: List<EditableReceiptItem>,
        id: UUID,
    ): List<EditableReceiptItem> = items.filter { it.id != id }

    /** The picker's choices, with a parsed method that isn't one of them added. */
    public fun paymentOptions(parsed: String?): List<String> =
        if (parsed == null || parsed in standardPaymentOptions) standardPaymentOptions else standardPaymentOptions + parsed

    /** % change of each priced row against its name's median, for moves of 5% or more. */
    public fun priceDeltas(
        items: List<EditableReceiptItem>,
        medians: Map<String, Double>,
    ): Map<UUID, Double> {
        val deltas = LinkedHashMap<UUID, Double>()
        for (item in items) {
            if (!item.unitPrice.isFinite()) continue
            val median = medians[item.normalizedName]?.takeIf { it.isFinite() && it > 0 } ?: continue
            val delta = (item.unitPrice - median) / median * 100
            if (delta.isFinite() && abs(delta) >= 5) deltas[item.id] = delta
        }
        return deltas
    }
}
