package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.model.LoyaltyCard
import java.time.Instant
import java.util.UUID

/**
 * A store loyalty card (iOS `LoyaltyCard`, `ModelsLoyaltyCard.swift`).
 * Device-only. The defaults are iOS's stored-property defaults; a new card
 * takes [LoyaltyCard]'s (iOS's initialiser: teal, "Points", 1 a pound, 1p).
 */
@Entity(tableName = "loyalty_cards")
public data class LoyaltyCardEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val cardName: String = "",
    val storeName: String = "",
    val cardNumber: String? = null,
    val cardBarcode: String? = null,
    /** "ean13", "code128" or "qr". */
    val barcodeFormat: String? = null,
    val accentColorHex: String = "#007AFF",
    val emoji: String = "💳",
    val pointsName: String = "points",
    val pointsPerPound: Double = 0.0,
    /** Hundredths of the currency per point. */
    val pointValue: Double = 0.0,
    val createdAt: Instant = Instant.now(),
)

public fun LoyaltyCardEntity.toDomain(): LoyaltyCard =
    LoyaltyCard(
        id = id,
        cardName = cardName,
        storeName = storeName,
        cardNumber = cardNumber,
        cardBarcode = cardBarcode,
        barcodeFormat = barcodeFormat,
        accentColorHex = accentColorHex,
        emoji = emoji,
        pointsName = pointsName,
        pointsPerPound = pointsPerPound,
        pointValue = pointValue,
        createdAt = createdAt,
    )

public fun LoyaltyCard.toEntity(): LoyaltyCardEntity =
    LoyaltyCardEntity(
        id = id,
        cardName = cardName,
        storeName = storeName,
        cardNumber = cardNumber,
        cardBarcode = cardBarcode,
        barcodeFormat = barcodeFormat,
        accentColorHex = accentColorHex,
        emoji = emoji,
        pointsName = pointsName,
        pointsPerPound = pointsPerPound,
        pointValue = pointValue,
        createdAt = createdAt,
    )
