package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.HouseholdMember
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * The household Settings ▸ Household lists, adds to and deletes from (iOS `HouseholdView`'s `@Query` and model context;
 * Room implements it). Device-only on Android (iOS syncs it through CloudKit). The same members are who a list's items
 * can go to ([ListStore.householdMembers], Someone Else adds to them) and whom receipts are credited to (Analytics'
 * Household Spending and the receipt review's By picker, [AnalyticsStore.householdMembers]).
 */
public interface HouseholdStore {
    /** Oldest first, now and after each change (iOS `@Query(sort: \HouseholdMember.createdAt)`). */
    public fun members(): Flow<List<HouseholdMember>>

    /** Adds [member] (Add Member ▸ Add). */
    public suspend fun add(member: HouseholdMember)

    /**
     * iOS `PendingMemberDeletion.delete`: whoever still carries [id] goes, if anyone does (another device's change may
     * have removed them while the question was up), and never the user.
     */
    public suspend fun delete(id: UUID)

    /**
     * iOS `HouseholdMember.ensureSingleCurrentUser`, as Household opens: exactly one "You". With none, a "You" is added;
     * of several, the oldest stays (the id breaks a tie, so every device keeps the same one) and the receipts credited
     * to the others move to it before they go, all in one write.
     */
    public suspend fun ensureSingleCurrentUser()
}
