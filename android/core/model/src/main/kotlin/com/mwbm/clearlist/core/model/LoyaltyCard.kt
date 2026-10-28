package com.mwbm.clearlist.core.model

import java.time.Duration
import java.time.Instant
import java.util.UUID

/** A store loyalty card (iOS `LoyaltyCard`, `ModelsLoyaltyCard.swift`). Stays on the device. */
public data class LoyaltyCard(
    val id: UUID = UUID.randomUUID(),
    val cardName: String,
    val storeName: String,
    val cardNumber: String? = null,
    val cardBarcode: String? = null,
    val barcodeFormat: String? = null,
    val accentColorHex: String = "#2DD4BF",
    val emoji: String = "💳",
    val pointsName: String = "Points",
    /** Points earned per pound (or unit of the app's currency) spent. */
    val pointsPerPound: Double = 1.0,
    /** What one point is worth, in pence. */
    val pointValue: Double = 1.0,
    val createdAt: Instant = Instant.now(),
) {
    /** Points for spending [amount]; 0 for an unusable amount or rate. */
    public fun estimatedPoints(amount: Double): Double {
        if (!amount.isFinite()) return 0.0
        val rate = sanitizedRate(pointsPerPound) ?: return 0.0
        return (amount * rate).takeIf { it.isFinite() } ?: 0.0
    }

    /** The points' value in pounds (point value is in pence). */
    public fun estimatedValue(amount: Double): Double {
        val value = sanitizedRate(pointValue) ?: return 0.0
        return estimatedPoints(amount) * value / 100.0
    }

    /** A card the Add Card sheet can start from. */
    public data class Template(
        val cardName: String,
        val storeName: String,
        val accentColorHex: String,
        val emoji: String,
        val pointsName: String,
        val pointsPerPound: Double,
        val pointValue: Double,
        val barcodeFormat: String?,
    )

    public companion object {
        /** Largest rate kept; beyond it a synced or typed rate is a mistake. */
        public const val MAX_RATE: Double = 10_000.0

        public fun sanitizedRate(value: Double?): Double? = value?.takeIf { it.isFinite() && it >= 0 && it <= MAX_RATE }

        public val ukTemplates: List<Template> =
            listOf(
                Template("Tesco Clubcard", "Tesco", "#00539F", "🟦", "Clubcard Points", 1.0, 1.0, "ean13"),
                Template("Sainsbury's Nectar", "Sainsbury's", "#6A0DAD", "🟣", "Nectar Points", 1.0, 0.5, "code128"),
                Template("Morrisons More", "Morrisons", "#006B3F", "🟢", "More Points", 5.0, 1.0, "code128"),
                Template("Lidl Plus", "Lidl", "#0050AA", "🔵", "Lidl Plus Coupons", 0.0, 0.0, "qr"),
                Template("Co-op Membership", "Co-op", "#00B2A9", "🟡", "Co-op Rewards", 2.0, 1.0, "code128"),
            )
    }
}

/** Open Food Facts figures for a product key (iOS `NutritionCache`). */
public data class NutritionCache(
    val id: UUID = UUID.randomUUID(),
    val normalizedItemName: String,
    val barcode: String? = null,
    val caloriesPer100g: Double? = null,
    val proteinPer100g: Double? = null,
    val fatPer100g: Double? = null,
    val saturatedFatPer100g: Double? = null,
    val carbsPer100g: Double? = null,
    val sugarsPer100g: Double? = null,
    val fiberPer100g: Double? = null,
    val saltPer100g: Double? = null,
    val nutriScore: NutriScore = NutriScore.UNKNOWN,
    val novaGroup: Int? = null,
    val productName: String? = null,
    val brandName: String? = null,
    val fetchedAt: Instant = Instant.now(),
    /** The lookup found nothing; cached so it isn't repeated. */
    val isEmptyResult: Boolean = false,
) {
    val nova: NovaGroup? get() = NovaGroup.fromValue(novaGroup)

    public fun isExpired(now: Instant = Instant.now()): Boolean = Duration.between(fetchedAt, now) > Duration.ofDays(30)

    val plausibleCalories: Double get() = plausible(caloriesPer100g, MAX_CALORIES_PER_100G) ?: 0.0
    val plausibleProtein: Double get() = plausible(proteinPer100g, MAX_GRAMS_PER_100G) ?: 0.0
    val plausibleCarbs: Double get() = plausible(carbsPer100g, MAX_GRAMS_PER_100G) ?: 0.0
    val plausibleFat: Double get() = plausible(fatPer100g, MAX_GRAMS_PER_100G) ?: 0.0

    public companion object {
        public const val MAX_CALORIES_PER_100G: Double = 1_000.0
        public const val MAX_GRAMS_PER_100G: Double = 100.0

        /** A finite, non-negative figure no larger than [limit]; a misread or corrupt value is null. */
        public fun plausible(
            value: Double?,
            limit: Double,
        ): Double? = value?.takeIf { it.isFinite() && it >= 0 && it <= limit }
    }
}
