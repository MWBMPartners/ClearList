package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.mwbm.clearlist.core.database.entity.AppliedInboxOperationEntity
import java.util.UUID

/** Markers of companion-queue operations already applied, per account scope (iOS `CompanionInboxApplier.appliedInboxMarkers`). */
@Dao
public interface AppliedInboxOperationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    public suspend fun insert(marker: AppliedInboxOperationEntity)

    /** Which of [ids] [accountScope] already applied. */
    @Query("SELECT operationID FROM applied_inbox_operations WHERE accountScope = :accountScope AND operationID IN (:ids)")
    public suspend fun applied(
        accountScope: String,
        ids: Collection<UUID>,
    ): List<UUID>

    /** Acknowledged operations can't come back, so their markers go. */
    @Query("DELETE FROM applied_inbox_operations WHERE accountScope = :accountScope AND operationID IN (:ids)")
    public suspend fun delete(
        accountScope: String,
        ids: Collection<UUID>,
    ): Int

    /** How many markers are held, whoever's (a test asks that none was written). */
    @Query("SELECT COUNT(*) FROM applied_inbox_operations")
    public suspend fun count(): Int

    /** Every marker of an account (its data was removed). */
    @Query("DELETE FROM applied_inbox_operations WHERE accountScope = :accountScope")
    public suspend fun deleteScope(accountScope: String): Int
}
