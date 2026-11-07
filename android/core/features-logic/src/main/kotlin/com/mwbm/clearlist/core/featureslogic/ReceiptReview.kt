package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/**
 * What the receipt review screen holds while it's open (iOS `ReceiptReviewView`'s state, ViewsReceiptReviewView.swift:
 * 27-77): the store, date and payment, the lines, the totals as typed, the line whose editor is open, and the loyalty
 * card and household member the receipt is put down to. Each edit returns the form after it, with iOS's rules; the
 * receipt Save Receipt stores is [receipt]. Reviewing and verifying are one screen on iOS: a line is verified from its
 * editor, or every line at once ([markAllVerified]).
 */
public data class ReceiptReviewForm(
    val storeName: String,
    val receiptDate: Instant,
    /** The payment as picked: "" is "Unknown", saved as none. */
    val paymentMethod: String,
    /** The payment picker's choices (every one tagged, the parsed method among them). */
    val paymentOptions: List<String>,
    val items: List<EditableReceiptItem>,
    val subtotalText: String,
    val taxText: String,
    val totalText: String,
    /** The line whose editor is open, if any. */
    val editingItemId: UUID? = null,
    val loyaltyCardId: UUID? = null,
    val householdMemberId: UUID? = null,
) {
    /** Lines still flagged that nobody has verified ("N items need review"). */
    val reviewCount: Int get() = items.count { it.needsReview && !it.isVerified }

    /** Every line verified: the receipt is saved as fully verified. */
    val isFullyVerified: Boolean get() = items.all { it.isVerified }

    /** The product keys the lines match list items by (iOS `receiptKeys`): each line's printed and normalised names. */
    val receiptKeys: Set<String>
        get() = items.fold(emptySet()) { keys, item -> keys + ReceiptParser.matchKeys(item.name, item.normalizedName) }

    /** The lines added up, in exact minor units (iOS `items.map(\.totalPrice).moneySum`). */
    val itemSum: Double get() = CurrencyFormat.sum(items.map { it.totalPrice })

    /** The lines and the receipt's total, when they're more than 2p apart (iOS's mismatch warning). */
    public data class Mismatch(
        val itemSum: Double,
        val total: Double,
    )

    /**
     * "Items total (…) doesn't match receipt total (…)": shown once the Total field reads as an amount, there are lines,
     * and they come to more than 0.02 away from it.
     */
    public fun mismatch(locale: Locale = Locale.getDefault()): Mismatch? {
        val total = CurrencyFormat.parseInput(totalText, locale) ?: return null
        if (items.isEmpty()) return null
        val sum = itemSum
        return Mismatch(sum, total).takeIf { abs(sum - total) > MISMATCH_TOLERANCE }
    }

    // Store details

    public fun withStoreName(name: String): ReceiptReviewForm = copy(storeName = name)

    /**
     * A day picked in the date picker (iOS `DatePicker(in: ...Date.now, displayedComponents: .date)`): the day
     * changes and the time of day stays, never later than [now].
     */
    public fun withDay(
        day: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
    ): ReceiptReviewForm {
        val time = receiptDate.atZone(zone).toLocalTime()
        val picked = ZonedDateTime.of(day, time, zone).toInstant()
        return copy(receiptDate = ReceiptDates.clamped(picked, now))
    }

    public fun withPaymentMethod(method: String): ReceiptReviewForm = copy(paymentMethod = method)

    public fun withLoyaltyCard(id: UUID?): ReceiptReviewForm = copy(loyaltyCardId = id)

    public fun withHouseholdMember(id: UUID?): ReceiptReviewForm = copy(householdMemberId = id)

    /**
     * The store details as they first appear (iOS `autoSuggestLoyaltyCard`, :688-698): with no card chosen yet, the
     * first of [cards] whose store the receipt's store name contains (ignoring case), and the household's current user.
     * A card with no store name never matches (Foundation's `contains("")` is false).
     */
    public fun suggestingCardAndShopper(
        cards: List<LoyaltyCard>,
        members: List<HouseholdMember>,
    ): ReceiptReviewForm {
        if (loyaltyCardId != null) return this
        val store = storeName.lowercase()
        val card =
            cards.firstOrNull { card ->
                val cardStore = card.storeName.lowercase()
                cardStore.isNotEmpty() && store.contains(cardStore)
            }
        return copy(
            loyaltyCardId = card?.id,
            householdMemberId = householdMemberId ?: members.firstOrNull { it.isCurrentUser }?.id,
        )
    }

    // Lines

    /** A row tapped: its editor opens, or closes if it was open; another row's closes. */
    public fun toggleEditing(id: UUID): ReceiptReviewForm = copy(editingItemId = if (editingItemId == id) null else id)

    /** The name field (iOS `onChange(of: name)`): the emoji, aisle and product key follow the name. */
    public fun rename(
        id: UUID,
        name: String,
    ): ReceiptReviewForm =
        edit(id) {
            val (emoji, category) = ItemEmoji.resolve(name, null)
            it.copy(name = name, emoji = emoji, category = category, normalizedName = ProductName.canonical(name))
        }

    /** − : one fewer, down to one. */
    public fun decrement(id: UUID): ReceiptReviewForm =
        edit(id) {
            if (it.quantity >
                1
            ) {
                it.copy(quantity = it.quantity - 1).recalculated()
            } else {
                it
            }
        }

    /** + : one more, up to [ReceiptQuantity.range]'s last. */
    public fun increment(id: UUID): ReceiptReviewForm =
        edit(id) { if (it.quantity < ReceiptQuantity.range.last) it.copy(quantity = it.quantity + 1).recalculated() else it }

    /** The unit price field: the price follows what reads as an amount (else stays), and the line's total with it. */
    public fun unitPriceTyped(
        id: UUID,
        text: String,
        locale: Locale = Locale.getDefault(),
    ): ReceiptReviewForm = edit(id) { it.copy(unitPriceText = text).recalculatedFromUnitPrice(locale) }

    public fun withCategory(
        id: UUID,
        category: AisleCategory,
    ): ReceiptReviewForm = edit(id) { it.copy(category = category) }

    /** "Verified": the line is checked, no longer flagged, and its editor closes. */
    public fun verify(id: UUID): ReceiptReviewForm {
        val verified = edit(id) { it.copy(isVerified = true, needsReview = false) }
        return verified.copy(editingItemId = null)
    }

    /** "Remove Item": the editor closes, then the line goes. */
    public fun remove(id: UUID): ReceiptReviewForm = copy(editingItemId = null, items = ReceiptReviewEditing.remove(items, id))

    /** "Add Missing Item": a blank line at the foot, its editor open. */
    public fun addMissingItem(): ReceiptReviewForm {
        val item = EditableReceiptItem.typed("", unitPrice = 0.0, confidence = 1.0, needsReview = false)
        return copy(items = items + item, editingItemId = item.id)
    }

    /** "Add Difference": a "Miscellaneous" line for what the lines are short of (or over) the total. */
    public fun addDifference(locale: Locale = Locale.getDefault()): ReceiptReviewForm {
        val mismatch = mismatch(locale) ?: return this
        val item =
            EditableReceiptItem.typed(
                MISCELLANEOUS,
                unitPrice = mismatch.total - mismatch.itemSum,
                confidence = 1.0,
                needsReview = false,
            )
        return copy(items = items + item)
    }

    /** "Mark All Verified". */
    public fun markAllVerified(): ReceiptReviewForm = copy(items = items.map { it.copy(isVerified = true, needsReview = false) })

    // Totals

    public fun withSubtotalText(text: String): ReceiptReviewForm = copy(subtotalText = text)

    public fun withTaxText(text: String): ReceiptReviewForm = copy(taxText = text)

    public fun withTotalText(text: String): ReceiptReviewForm = copy(totalText = text)

    // Saving

    /**
     * The receipt Save Receipt stores (iOS `saveReceipt`, :606-645): only what was read from it. The total as typed, else
     * the lines added up; the subtotal and tax as typed; the payment unless Unknown; fully verified when every line is;
     * the card chosen; the household member chosen, else the current user ([householdMe]). Lines without a name are
     * left out, and a line keeps its product key (or takes its name's); low confidence stays flagged.
     */
    public fun receipt(
        currencyCode: String,
        householdMe: UUID?,
        locale: Locale = Locale.getDefault(),
        id: UUID = UUID.randomUUID(),
        createdAt: Instant = Instant.now(),
    ): Receipt =
        Receipt(
            id = id,
            storeName = storeName,
            receiptDate = receiptDate,
            subtotal = CurrencyFormat.parseInput(subtotalText, locale),
            tax = CurrencyFormat.parseInput(taxText, locale),
            total = CurrencyFormat.parseInput(totalText, locale) ?: itemSum,
            currency = currencyCode,
            paymentMethod = paymentMethod.ifEmpty { null },
            isFullyVerified = isFullyVerified,
            loyaltyCardId = loyaltyCardId,
            householdMemberId = householdMemberId ?: householdMe,
            createdAt = createdAt,
            items =
                items.filter { it.name.isNotEmpty() }.map { item ->
                    ReceiptItem.create(
                        name = item.name,
                        normalizedName = item.normalizedName.ifEmpty { ProductName.canonical(item.name) },
                        emoji = item.emoji,
                        category = item.category,
                        quantity = item.quantity,
                        unitPrice = item.unitPrice,
                        totalPrice = item.totalPrice,
                        confidence = item.confidence,
                        needsReview = item.needsReview,
                        isVerified = item.isVerified,
                    )
                },
        )

    private fun edit(
        id: UUID,
        change: (EditableReceiptItem) -> EditableReceiptItem,
    ): ReceiptReviewForm {
        val current = items.firstOrNull { it.id == id } ?: return this
        return ReceiptReviewEditing.update(items, id, change(current))?.let { copy(items = it) } ?: this
    }

    public companion object {
        /** How far apart the lines and the total may be before the warning shows (iOS `diff > 0.02`). */
        public const val MISMATCH_TOLERANCE: Double = 0.02

        /** The line "Add Difference" adds. */
        public const val MISCELLANEOUS: String = "Miscellaneous"

        /**
         * The form for a receipt just read (iOS `ReceiptReviewView.init`): its store, its date (never later than [now]),
         * its payment ("" when none was read) among the picker's choices, every line, and the totals written with two
         * decimals (Swift's `String(format: "%.2f")`), or blank when not read.
         */
        public fun of(
            parsed: ParsedReceipt,
            now: Instant = Instant.now(),
        ): ReceiptReviewForm =
            ReceiptReviewForm(
                storeName = parsed.storeName,
                receiptDate = ReceiptDates.clamped(parsed.receiptDate, now),
                paymentMethod = parsed.paymentMethod.orEmpty(),
                paymentOptions = ReceiptReviewEditing.paymentOptions(parsed.paymentMethod),
                items = parsed.items.map(EditableReceiptItem::from),
                subtotalText = amountText(parsed.subtotal),
                taxText = amountText(parsed.tax),
                totalText = amountText(parsed.total),
            )

        private fun amountText(value: Double?): String = value?.let { CsvExport.printf(it, 2) }.orEmpty()
    }
}

/** How the review screen writes its dates and price alerts. */
public object ReceiptReviewText {
    /** The date picker's day (iOS's compact `DatePicker`, `.date`): the medium date, "28 Oct 2026" in British English. */
    public fun day(
        date: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(locale)
            .withZone(zone)
            .format(date)

    /** A price alert's size (iOS `Text("\(abs(delta), specifier: "%.0f")%")`): whole percent, rounded as printf rounds. */
    public fun pricePercent(
        delta: Double,
        locale: Locale = Locale.getDefault(),
    ): String = "${AnalyticsText.grouped(abs(delta), locale)}%"
}
