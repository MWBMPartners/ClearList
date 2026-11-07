package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.ReceiptEntity
import com.mwbm.clearlist.core.database.entity.ReceiptItemEntity
import com.mwbm.clearlist.core.database.entity.ReceiptWithItems
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.util.UUID

@Dao
public interface ReceiptDao {
    @Upsert
    public suspend fun upsertReceipt(receipt: ReceiptEntity)

    @Upsert
    public suspend fun upsertItems(items: List<ReceiptItemEntity>)

    /** Every receipt line (the launch's product-key rebuild). */
    @Query("SELECT * FROM receipt_items")
    public suspend fun allItems(): List<ReceiptItemEntity>

    /**
     * Up to [limit] lines whose product key contains [key], in the order stored (the add bar's "From receipts:";
     * `instr` matches case-sensitively, as iOS's `contains` does, with no `LIKE` wildcards).
     */
    @Query("SELECT * FROM receipt_items WHERE instr(normalizedName, :key) > 0 LIMIT :limit")
    public suspend fun itemsContaining(
        key: String,
        limit: Int,
    ): List<ReceiptItemEntity>

    @Query("DELETE FROM receipt_items WHERE receiptId = :receiptId")
    public suspend fun deleteItems(receiptId: UUID): Int

    /** Saves a receipt with exactly these lines: lines no longer on it are removed. */
    @Transaction
    public suspend fun save(
        receipt: ReceiptEntity,
        items: List<ReceiptItemEntity>,
    ) {
        upsertReceipt(receipt)
        deleteItems(receipt.id)
        upsertItems(items)
    }

    @Transaction
    @Query("SELECT * FROM receipts WHERE id = :id")
    public suspend fun receipt(id: UUID): ReceiptWithItems?

    /** Every receipt, newest first (iOS receipts history, analytics, Buy Again). */
    @Transaction
    @Query("SELECT * FROM receipts ORDER BY receiptDate DESC")
    public fun observeReceipts(): Flow<List<ReceiptWithItems>>

    /** One receipt with its lines, again after every change; null once it has gone (Receipts' detail). */
    @Transaction
    @Query("SELECT * FROM receipts WHERE id = :id")
    public fun observeReceipt(id: UUID): Flow<ReceiptWithItems?>

    /** Only the newest receipt: the one that can drive Home's Buy Again card (iOS `HomeView.latestReceiptDescriptor`). */
    @Transaction
    @Query("SELECT * FROM receipts ORDER BY receiptDate DESC LIMIT 1")
    public fun observeLatestReceipt(): Flow<ReceiptWithItems?>

    /** The [limit] newest receipts (New List's suggested budget, iOS `AnalyticsService.suggestedBudget`). */
    @Transaction
    @Query("SELECT * FROM receipts ORDER BY receiptDate DESC LIMIT :limit")
    public suspend fun newestReceipts(limit: Int): List<ReceiptWithItems>

    /** Receipts dated in `[from, to)`, newest first. */
    @Transaction
    @Query("SELECT * FROM receipts WHERE receiptDate >= :from AND receiptDate < :to ORDER BY receiptDate DESC")
    public suspend fun receiptsBetween(
        from: Instant,
        to: Instant,
    ): List<ReceiptWithItems>

    /** Moves receipts credited to one household member to another (the single-"You" repair). */
    @Query("UPDATE receipts SET householdMemberId = :to WHERE householdMemberId = :from")
    public suspend fun reassignHouseholdMember(
        from: UUID,
        to: UUID,
    ): Int

    /** Deletes a receipt and its lines. */
    @Query("DELETE FROM receipts WHERE id = :id")
    public suspend fun delete(id: UUID): Int

    /** Whether the receipt [id] is stored. */
    @Query("SELECT EXISTS(SELECT 1 FROM receipts WHERE id = :id)")
    public suspend fun exists(id: UUID): Boolean

    /** A saved receipt's calorie estimate, with nutrition data available; how many receipts took it (0 once it's gone). */
    @Query("UPDATE receipts SET estimatedTotalCalories = :calories, nutritionDataAvailable = 1 WHERE id = :id")
    public suspend fun setNutrition(
        id: UUID,
        calories: Double,
    ): Int

    @Query("DELETE FROM receipt_items WHERE id = :id")
    public suspend fun deleteItem(id: UUID): Int
}
