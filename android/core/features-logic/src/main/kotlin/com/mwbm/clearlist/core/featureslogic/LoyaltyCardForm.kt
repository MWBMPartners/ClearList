package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.SwiftDouble
import com.mwbm.clearlist.core.model.LoyaltyCard
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * The Add Loyalty Card sheet's fields (iOS `AddLoyaltyCardSheet`, ViewsLoyaltyCardsView.swift:168-323): what's typed,
 * and what a template set that has no field (emoji, colour, barcode format). The rates are kept as typed.
 */
public data class LoyaltyCardForm(
    val cardName: String = "",
    val storeName: String = "",
    val cardNumber: String = "",
    val emoji: String = DEFAULT_EMOJI,
    val accentHex: String = DEFAULT_ACCENT,
    val pointsName: String = DEFAULT_POINTS_NAME,
    val pointsPerPound: String = DEFAULT_RATE,
    val pointValue: String = DEFAULT_RATE,
    val barcodeFormat: String = DEFAULT_FORMAT,
    val selectedTemplate: LoyaltyCard.Template? = null,
) {
    /** A template's row is ticked while it's the one chosen. */
    public fun isChosen(template: LoyaltyCard.Template): Boolean = selectedTemplate?.cardName == template.cardName

    /** Custom is ticked once no template is chosen and a name has been typed (iOS checks `!cardName.isEmpty`). */
    val isCustomChosen: Boolean get() = selectedTemplate == null && cardName.isNotEmpty()

    /** Save is off until there's a card name and a store name (iOS `isEmpty`: a space counts). */
    val canSave: Boolean get() = cardName.isNotEmpty() && storeName.isNotEmpty()

    /** iOS `applyTemplate`: every field the template has, its rates as Swift writes them ("1.0", "0.5"). */
    public fun applying(template: LoyaltyCard.Template): LoyaltyCardForm =
        copy(
            selectedTemplate = template,
            cardName = template.cardName,
            storeName = template.storeName,
            emoji = template.emoji,
            accentHex = template.accentColorHex,
            pointsName = template.pointsName,
            pointsPerPound = template.pointsPerPound.toString(),
            pointValue = template.pointValue.toString(),
            barcodeFormat = template.barcodeFormat ?: DEFAULT_FORMAT,
        )

    /**
     * Custom (iOS's button, :211-219): the template's name, store, emoji and points go back to the sheet's own; the
     * colour, the barcode format and a typed number stay as they were, as on iOS.
     */
    public fun custom(): LoyaltyCardForm =
        copy(
            selectedTemplate = null,
            cardName = "",
            storeName = "",
            emoji = DEFAULT_EMOJI,
            pointsName = DEFAULT_POINTS_NAME,
            pointsPerPound = DEFAULT_RATE,
            pointValue = DEFAULT_RATE,
        )

    /** iOS `saveCard`: the card as typed, no number when the field is empty, each rate read by [rate]. */
    public fun card(
        locale: Locale = Locale.getDefault(),
        id: UUID = UUID.randomUUID(),
        createdAt: Instant = Instant.now(),
    ): LoyaltyCard =
        LoyaltyCard(
            id = id,
            cardName = cardName,
            storeName = storeName,
            cardNumber = cardNumber.ifEmpty { null },
            barcodeFormat = barcodeFormat,
            accentColorHex = accentHex,
            emoji = emoji,
            pointsName = pointsName,
            pointsPerPound = rate(pointsPerPound, locale),
            pointValue = rate(pointValue, locale),
            createdAt = createdAt,
        )

    public companion object {
        public const val DEFAULT_EMOJI: String = "💳"
        public const val DEFAULT_ACCENT: String = "#2DD4BF"
        public const val DEFAULT_POINTS_NAME: String = "Points"
        public const val DEFAULT_RATE: String = "1.0"
        public const val DEFAULT_FORMAT: String = "code128"

        /**
         * A typed rate (iOS `AddLoyaltyCardSheet.rate(from:)`): in the user's decimal format, else as Swift's
         * `Double(String)` reads it ("1e2"); 1.0 when blank or not a usable rate (NaN, infinite, negative, over
         * [LoyaltyCard.MAX_RATE]).
         */
        public fun rate(
            text: String,
            locale: Locale = Locale.getDefault(),
        ): Double = LoyaltyCard.sanitizedRate(CurrencyFormat.parseInput(text, locale) ?: SwiftDouble.parse(text)) ?: 1.0
    }
}

/** What a card's detail shows of its points (iOS `LoyaltyCardDetailView`, ViewsLoyaltyCardsView.swift:401-421). */
public object LoyaltyCardPoints {
    /**
     * Points per unit spent with one decimal, in [locale]'s digits and separator as iOS's `.formatted(.number.precision(
     * .fractionLength(1)))` writes it: "1.0" and "0.5", "1,5" for a German reader. Half to even, as ICU rounds.
     */
    public fun perUnit(
        card: LoyaltyCard,
        locale: Locale = Locale.getDefault(),
    ): String =
        NumberFormat
            .getNumberInstance(locale)
            .apply {
                minimumFractionDigits = 1
                maximumFractionDigits = 1
                roundingMode = RoundingMode.HALF_EVEN
            }.format(card.pointsPerPound)

    /** A point's value: "0.5p" for GBP, "0.5 cents" otherwise ([PointValue]). */
    public fun value(
        card: LoyaltyCard,
        currencyCode: String,
    ): String = PointValue.text(card.pointValue, currencyCode)
}
