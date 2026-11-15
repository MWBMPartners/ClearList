package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.BillClaimEntity
import com.mwbm.clearlist.core.database.entity.BillEntity
import com.mwbm.clearlist.core.database.entity.BillLineEntity
import com.mwbm.clearlist.core.database.entity.BillParticipantEntity
import com.mwbm.clearlist.core.database.entity.BillSettlementEntity
import com.mwbm.clearlist.core.database.entity.BillWithRows
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/** Personal bills (holiday plan M7 §1.6), in the conventions of [ReceiptDao]. */
@Dao
public interface BillDao {
    @Upsert
    public suspend fun upsertBill(bill: BillEntity)

    @Upsert
    public suspend fun upsertLines(lines: List<BillLineEntity>)

    @Upsert
    public suspend fun upsertParticipants(participants: List<BillParticipantEntity>)

    @Upsert
    public suspend fun upsertClaims(claims: List<BillClaimEntity>)

    @Upsert
    public suspend fun upsertSettlement(settlement: BillSettlementEntity)

    /** A payment's rows together: all of them or none (M8 §2.6). */
    @Upsert
    public suspend fun upsertSettlements(settlements: List<BillSettlementEntity>)

    @Query("DELETE FROM bill_lines WHERE billId = :billId")
    public suspend fun deleteLines(billId: UUID): Int

    @Query("DELETE FROM bill_participants WHERE billId = :billId")
    public suspend fun deleteParticipants(billId: UUID): Int

    @Query("DELETE FROM bill_claims WHERE billId = :billId")
    public suspend fun deleteClaims(billId: UUID): Int

    /**
     * Saves a bill with exactly these lines, people and claims: rows no longer on it are removed (iOS `Bill.apply`, which
     * deletes the records not in the snapshot).
     */
    @Transaction
    public suspend fun save(
        bill: BillEntity,
        lines: List<BillLineEntity>,
        participants: List<BillParticipantEntity>,
        claims: List<BillClaimEntity>,
    ) {
        upsertBill(bill)
        deleteClaims(bill.id)
        deleteLines(bill.id)
        deleteParticipants(bill.id)
        upsertLines(lines)
        upsertParticipants(participants)
        upsertClaims(claims)
    }

    @Transaction
    @Query("SELECT * FROM bills WHERE id = :id")
    public suspend fun bill(id: UUID): BillWithRows?

    /** A list's bills, newest first (iOS `LocalBillStore.bills(listID:)`). */
    @Transaction
    @Query("SELECT * FROM bills WHERE listId = :listId ORDER BY createdAt DESC")
    public suspend fun bills(listId: UUID): List<BillWithRows>

    /** Every personal bill, whatever its list, newest first (Receipts ▸ Bills; iOS `allBills()`). */
    @Transaction
    @Query("SELECT * FROM bills ORDER BY createdAt DESC")
    public suspend fun allBills(): List<BillWithRows>

    @Transaction
    @Query("SELECT * FROM bills WHERE listId = :listId ORDER BY createdAt DESC")
    public fun observeBills(listId: UUID): Flow<List<BillWithRows>>

    @Transaction
    @Query("SELECT * FROM bills ORDER BY createdAt DESC")
    public fun observeAllBills(): Flow<List<BillWithRows>>

    /** How many bills there are, without reading their rows. */
    @Query("SELECT COUNT(*) FROM bills")
    public fun observeBillCount(): Flow<Int>

    /** One bill with its rows, again after every change; null once it has gone. */
    @Transaction
    @Query("SELECT * FROM bills WHERE id = :id")
    public fun observeBill(id: UUID): Flow<BillWithRows?>

    /** Deletes a bill with its lines, people and claims. */
    @Query("DELETE FROM bills WHERE id = :id")
    public suspend fun deleteBill(id: UUID): Int

    /** Every settlement, newest first. */
    @Query("SELECT * FROM bill_settlements ORDER BY createdAt DESC")
    public suspend fun settlements(): List<BillSettlementEntity>

    /** The settlements recorded on [listId] (`IS` matches the unlisted ones for null), newest first. */
    @Query("SELECT * FROM bill_settlements WHERE listId IS :listId ORDER BY createdAt DESC")
    public suspend fun settlements(listId: UUID?): List<BillSettlementEntity>

    /** Every settlement, newest first, again after every change to them, whoever wrote it (M8 milestone review). */
    @Query("SELECT * FROM bill_settlements ORDER BY createdAt DESC")
    public fun observeSettlements(): Flow<List<BillSettlementEntity>>

    @Query("DELETE FROM bill_settlements WHERE id = :id")
    public suspend fun deleteSettlement(id: UUID): Int

    /** A payment taken back: these rows and the rest of their groups (M8 §2.6). */
    @Query("DELETE FROM bill_settlements WHERE id IN (:ids) OR groupId IN (:groups)")
    public suspend fun deleteSettlements(
        ids: List<UUID>,
        groups: List<UUID>,
    ): Int

    /** Bills started from list [old] are now [new]'s: the list was given new ids (seams review S5). */
    @Query("UPDATE bills SET listId = :new WHERE listId = :old")
    public suspend fun rekeyBills(
        old: UUID,
        new: UUID,
    ): Int

    /** Settlements recorded on list [old] are now [new]'s. */
    @Query("UPDATE bill_settlements SET listId = :new WHERE listId = :old")
    public suspend fun rekeySettlements(
        old: UUID,
        new: UUID,
    ): Int
}
