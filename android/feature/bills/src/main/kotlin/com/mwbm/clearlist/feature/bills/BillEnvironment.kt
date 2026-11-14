package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.BillStore
import com.mwbm.clearlist.core.data.BillSyncError
import com.mwbm.clearlist.core.data.HouseholdStore
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.data.SharedBills
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ListShareMember
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Which bill a screen is about, and which store holds it (iOS `BillRef`, ViewsBillClaimView.swift:15-24). */
public data class BillRef(
    val id: UUID,
    val listId: UUID?,
    /** True for a bill of a shared list (server rows); false for a personal one (Room). */
    val isShared: Boolean,
) {
    /** For `rememberSaveable`: "id|list|shared". */
    public fun encode(): String = "$id|${listId ?: ""}|$isShared"

    public companion object {
        public fun decode(text: String): BillRef? {
            val parts = text.split('|')
            if (parts.size != 3) return null
            val id = runCatching { UUID.fromString(parts[0]) }.getOrNull() ?: return null
            return BillRef(
                id,
                parts[1].takeIf { it.isNotEmpty() }?.let { runCatching { UUID.fromString(it) }.getOrNull() },
                parts[2] == "true",
            )
        }
    }
}

/** Where a new bill goes: a shared list's, a personal list's, or no list's (Receipts ▸ Split a Bill). */
public data class BillScope(
    val listId: UUID?,
    val shared: Boolean,
)

/**
 * What the bill screens need from the app beyond a store: the shared bills' refusals and `open`, the list's members, the
 * signed-in user, and the device's currency and household. An interface so view-model tests script it; [AppBillEnvironment]
 * is the app's.
 */
public interface BillEnvironment {
    /** The bill store of a shared list ([SharedBills]) or of the device ([PersonalBillStore]); iOS `BillStores.store`. */
    public fun store(shared: Boolean): BillStore

    /** The outbox's latest refusal (iOS `SharedBills.lastError`). */
    public val refusals: StateFlow<BillSyncError?>

    public fun clearRefusal(shown: BillSyncError)

    /**
     * Whether the server has the "I didn't have any" columns (iOS `SharedBills.shared.extrasAvailable`): null until asked. A shared
     * bill's None control waits for true; a personal bill never asks.
     */
    public val extrasAvailable: StateFlow<Boolean?>

    /** A shared list's bill screen appeared (iOS `SharedBills.shared.open(listID:)`). */
    public fun open(listId: UUID)

    /** [open] for a trip screen's lists in one pull (iOS `SharedBills.shared.open(listIDs:)`). */
    public fun open(listIds: List<UUID>): Unit = listIds.forEach(::open)

    /** The signed-in user's id, lowercase, or null. */
    public val myUserId: String?

    /** The list's members as the sync engine last loaded them; a stop's are its trip's (iOS `members(of:)`, seams review S1). */
    public fun members(listId: UUID?): Flow<List<ListShareMember>>

    /** Whether the device's user can start bills here (iOS `canCreate`, ViewsBillsListView.swift:51-55). */
    public suspend fun canCreate(scope: BillScope): Boolean

    /** The device's currency (Settings ▸ Currency): a manual bill's. */
    public val currency: String

    /** The household's names but the user's own (personal guest suggestions). */
    public fun householdNames(): Flow<List<String>>

    /** Every personal bill, whatever its list (Receipts ▸ Bills). */
    public fun allPersonalBills(): Flow<List<BillSnapshot>>
}

/** [BillEnvironment] over the app's stores. */
public class AppBillEnvironment
    @Inject
    constructor(
        private val shared: SharedBills,
        private val personal: PersonalBillStore,
        private val engine: SharedListSyncEngine,
        private val auth: AuthClient,
        private val settings: AppSettings,
        private val household: HouseholdStore,
    ) : BillEnvironment {
        override fun store(shared: Boolean): BillStore = if (shared) this.shared else personal

        override val refusals: StateFlow<BillSyncError?> get() = shared.lastError

        override fun clearRefusal(shown: BillSyncError): Unit = shared.clearError(shown)

        override val extrasAvailable: StateFlow<Boolean?> get() = shared.extrasAvailable

        override fun open(listId: UUID): Unit = shared.open(listId)

        override fun open(listIds: List<UUID>): Unit = shared.open(listIds)

        override val myUserId: String? get() = auth.currentUserId?.lowercase()

        override fun members(listId: UUID?): Flow<List<ListShareMember>> = listId?.let(engine::membersOf) ?: flowOf(emptyList())

        override suspend fun canCreate(scope: BillScope): Boolean =
            if (scope.shared) scope.listId != null && shared.canCreate(scope.listId) else true

        override val currency: String get() = settings[AppSetting.CURRENCY_CODE]

        override fun householdNames(): Flow<List<String>> =
            household.members().map { all -> all.filter { !it.isCurrentUser }.map { it.name } }

        override fun allPersonalBills(): Flow<List<BillSnapshot>> = personal.observeAllBills()
    }

@Module
@InstallIn(SingletonComponent::class)
public interface BillsUiModule {
    @Binds
    @Singleton
    public fun environment(environment: AppBillEnvironment): BillEnvironment
}
