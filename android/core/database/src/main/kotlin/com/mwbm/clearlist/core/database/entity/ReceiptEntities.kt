package com.mwbm.clearlist.core.database.entity

import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import androidx.room3.Relation
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.AisleCategory
import java.time.Instant
import java.util.UUID

/**
 * A stored receipt (iOS `Receipt`, `ModelsReceipt.swift`). Device-only.
 * `receiptImageData` is left out: iOS never writes it any more and Android
 * never stores receipt photos. [loyaltyCardId] and [householdMemberId] are
 * plain ids, as on iOS: removing a card or a member leaves the receipt alone.
 */
@Entity(tableName = "receipts", indices = [Index("receiptDate")])
public data class ReceiptEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val storeName: String = "",
    val storeAddress: String? = null,
    val receiptDate: Instant = Instant.now(),
    val subtotal: Double? = null,
    val tax: Double? = null,
    val total: Double = 0.0,
    val currency: String = "GBP",
    val paymentMethod: String? = null,
    val isFullyVerified: Boolean = false,
    val notes: String? = null,
    val loyaltyCardId: UUID? = null,
    val householdMemberId: UUID? = null,
    val createdAt: Instant = Instant.now(),
    val estimatedTotalCalories: Double? = null,
    val nutritionDataAvailable: Boolean = false,
)

/** One line of a receipt (iOS `ReceiptItem`). Goes when its receipt does (iOS cascade). */
@Entity(
    tableName = "receipt_items",
    foreignKeys = [
        ForeignKey(
            entity = ReceiptEntity::class,
            parentColumns = ["id"],
            childColumns = ["receiptId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("receiptId"), Index("normalizedName")],
)
public data class ReceiptItemEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val receiptId: UUID,
    val name: String = "",
    /** The cross-store product key. */
    val normalizedName: String = "",
    val emoji: String = "📦",
    /** [AisleCategory] raw value. */
    val category: String = AisleCategory.OTHER.raw,
    val quantity: Int = 1,
    val unitPrice: Double = 0.0,
    val totalPrice: Double = 0.0,
    val confidence: Double = 1.0,
    val needsReview: Boolean = false,
    val isVerified: Boolean = false,
)

/** A receipt with its lines, read in one transaction. */
public data class ReceiptWithItems(
    @Embedded val receipt: ReceiptEntity,
    @Relation(parentColumns = ["id"], entityColumns = ["receiptId"])
    val items: List<ReceiptItemEntity>,
)

/** SQLite returns a receipt's lines in no promised order; screens group and sort them (iOS has no order either). */
public fun ReceiptWithItems.toDomain(): Receipt =
    Receipt(
        id = receipt.id,
        storeName = receipt.storeName,
        storeAddress = receipt.storeAddress,
        receiptDate = receipt.receiptDate,
        subtotal = receipt.subtotal,
        tax = receipt.tax,
        total = receipt.total,
        currency = receipt.currency,
        paymentMethod = receipt.paymentMethod,
        isFullyVerified = receipt.isFullyVerified,
        notes = receipt.notes,
        loyaltyCardId = receipt.loyaltyCardId,
        householdMemberId = receipt.householdMemberId,
        createdAt = receipt.createdAt,
        estimatedTotalCalories = receipt.estimatedTotalCalories,
        nutritionDataAvailable = receipt.nutritionDataAvailable,
        items = items.map { it.toDomain() },
    )

public fun ReceiptItemEntity.toDomain(): ReceiptItem =
    ReceiptItem(
        id = id,
        name = name,
        normalizedName = normalizedName,
        emoji = emoji,
        category = AisleCategory.fromRaw(category) ?: AisleCategory.OTHER,
        quantity = quantity,
        unitPrice = unitPrice,
        totalPrice = totalPrice,
        confidence = confidence,
        needsReview = needsReview,
        isVerified = isVerified,
    )

/** The receipt's row; its lines are [Receipt.itemEntities]. */
public fun Receipt.toEntity(): ReceiptEntity =
    ReceiptEntity(
        id = id,
        storeName = storeName,
        storeAddress = storeAddress,
        receiptDate = receiptDate,
        subtotal = subtotal,
        tax = tax,
        total = total,
        currency = currency,
        paymentMethod = paymentMethod,
        isFullyVerified = isFullyVerified,
        notes = notes,
        loyaltyCardId = loyaltyCardId,
        householdMemberId = householdMemberId,
        createdAt = createdAt,
        estimatedTotalCalories = estimatedTotalCalories,
        nutritionDataAvailable = nutritionDataAvailable,
    )

public fun Receipt.itemEntities(): List<ReceiptItemEntity> = items.map { it.toEntity(receiptId = id) }

public fun ReceiptItem.toEntity(receiptId: UUID): ReceiptItemEntity =
    ReceiptItemEntity(
        id = id,
        receiptId = receiptId,
        name = name,
        normalizedName = normalizedName,
        emoji = emoji,
        category = category.raw,
        quantity = quantity,
        unitPrice = unitPrice,
        totalPrice = totalPrice,
        confidence = confidence,
        needsReview = needsReview,
        isVerified = isVerified,
    )
