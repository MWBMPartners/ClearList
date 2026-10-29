package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.HouseholdMemberEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
public interface HouseholdMemberDao {
    @Upsert
    public suspend fun upsert(member: HouseholdMemberEntity)

    /** Oldest first (iOS `HouseholdView`). */
    @Query("SELECT * FROM household_members ORDER BY createdAt, id")
    public suspend fun all(): List<HouseholdMemberEntity>

    @Query("SELECT * FROM household_members ORDER BY createdAt, id")
    public fun observeAll(): Flow<List<HouseholdMemberEntity>>

    /** Every "You" row, oldest first: more than one needs the single-"You" repair. */
    @Query("SELECT * FROM household_members WHERE isCurrentUser = 1 ORDER BY createdAt, id")
    public suspend fun currentUsers(): List<HouseholdMemberEntity>

    /** The same, as it changes: Home counts the items given to the first one's name (iOS `HomeView.householdMe`). */
    @Query("SELECT * FROM household_members WHERE isCurrentUser = 1 ORDER BY createdAt, id")
    public fun observeCurrentUsers(): Flow<List<HouseholdMemberEntity>>

    @Query("DELETE FROM household_members WHERE id = :id")
    public suspend fun delete(id: UUID): Int

    /** Deletes [id] unless it's the user (iOS `PendingMemberDeletion.delete` never deletes "You"). */
    @Query("DELETE FROM household_members WHERE id = :id AND isCurrentUser = 0")
    public suspend fun deleteUnlessCurrentUser(id: UUID): Int
}
