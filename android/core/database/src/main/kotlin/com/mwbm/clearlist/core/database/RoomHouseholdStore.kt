package com.mwbm.clearlist.core.database

import androidx.room3.withWriteTransaction
import com.mwbm.clearlist.core.data.HouseholdStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.HouseholdMember
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

/**
 * The household on Room (iOS `HouseholdMember` rows), the table the lists' people, Analytics and the receipt review read
 * too. [clock] dates a "You" the repair adds.
 */
public class RoomHouseholdStore(
    private val db: ClearlistDatabase,
    private val clock: () -> Instant = Instant::now,
) : HouseholdStore {
    private val dao = db.householdMemberDao()
    private val receipts = db.receiptDao()

    /** Room tells of every write to the table; the members are told only when they change. */
    override fun members(): Flow<List<HouseholdMember>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }.distinctUntilChanged()

    override suspend fun add(member: HouseholdMember) {
        dao.upsert(member.toEntity())
    }

    override suspend fun delete(id: UUID) {
        dao.deleteUnlessCurrentUser(id)
    }

    override suspend fun ensureSingleCurrentUser() {
        db.withWriteTransaction {
            val currentUsers = dao.currentUsers().map { it.toDomain() }
            val survivor = HouseholdMember.currentUserSurvivor(currentUsers)
            if (survivor == null) {
                dao.upsert(HouseholdMember(name = HouseholdMember.CURRENT_USER_NAME, isCurrentUser = true, createdAt = clock()).toEntity())
                return@withWriteTransaction
            }
            for (duplicate in currentUsers) {
                if (duplicate.id == survivor.id) continue
                receipts.reassignHouseholdMember(from = duplicate.id, to = survivor.id)
                dao.delete(duplicate.id)
            }
        }
    }
}
