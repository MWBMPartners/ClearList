package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.data.FxRates
import com.mwbm.clearlist.core.data.PaymentAnswering
import com.mwbm.clearlist.core.data.PaymentHandles
import com.mwbm.clearlist.core.data.PaymentLinksRepository
import com.mwbm.clearlist.core.data.PaymentPromptMemory
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.data.SettlementPromptRequest
import com.mwbm.clearlist.core.data.SharedBills
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.FxTable
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

// What the Balances, Settle Up, Add Expense and Recurring Bills screens read beyond a bill store (holiday plan M8,
// docs/plans/designs/M8-balances.md §9.1): the shared bills' payments, declined payments, templates and probe, the exchange rates,
// the payees' links and the recipient's prompt. An interface so the view models are scripted in tests; [AppBalancesEnvironment]
// is the app's, over [SharedBills], [PersonalBillStore], [FxRates] and [PaymentLinksRepository].

/**
 * Which bills and payments a Balances screen adds up (iOS `BalanceScope`, ViewsBalancesView.swift:14-22): a list, a whole trip
 * from its root, or the personal bills that belong to no list.
 */
public data class BalanceScope(
    /** Where a payment or an expense is recorded and whose members' links are read: the list, a trip's root, none (unlisted). */
    val recordListId: UUID?,
    /** Every list whose bills and payments are added up: the list, or the trip's tree (the root first); none when unlisted. */
    val listIds: List<UUID>,
    val shared: Boolean,
    /** A trip's lists by name, for "Show Bills" over a trip (empty for a plain list or the unlisted scope). */
    val tripLists: List<com.mwbm.clearlist.feature.listdetail.BillListName> = emptyList(),
) {
    public companion object {
        public fun list(
            listId: UUID,
            shared: Boolean,
        ): BalanceScope = BalanceScope(listId, listOf(listId), shared)

        public val Unlisted: BalanceScope = BalanceScope(null, emptyList(), false)
    }
}

public interface BalancesEnvironment {
    /** The signed-in user's id, lowercase, or null. */
    public val myUserId: String?

    /** The device's currency (Settings ▸ Currency): the home currency of converted figures. */
    public val homeCurrency: String

    /** Whether the user is signed in (rates are fetched only then). */
    public val isSignedIn: Boolean

    public fun store(shared: Boolean): com.mwbm.clearlist.core.data.BillStore

    /** The recipient's side of a payment: [SharedBills]; null where nothing waits for anyone. */
    public fun answerer(shared: Boolean): PaymentAnswering?

    /** A shared scope's pull: its bills and payments (iOS `SharedBills.open(listIDs:)`). */
    public fun open(listIds: List<UUID>)

    /** The scope's bills now and after every change. */
    public fun bills(scope: BalanceScope): Flow<List<BillSnapshot>>

    /** A personal payment was recorded, taken back or brought back through [store]: a personal scope reads its payments again. */
    public val settlementChanges: Flow<Unit>

    /** A shared scope's live settlements, now and after every change. */
    public fun sharedSettlements(listIds: List<UUID>): Flow<List<BillSettlementSnapshot>>

    /** A personal scope's live settlements (read once; the screen reads again after each change). */
    public suspend fun personalSettlements(scope: BalanceScope): List<BillSettlementSnapshot>

    /** The declined payments of the scope's lists the device's user paid or recorded, not dismissed, now and after each change. */
    public fun declined(listIds: List<UUID>): Flow<List<BillSettlementSnapshot>>

    /** Whether the server has bills (null until the probe answers). */
    public val billsAvailable: Flow<Boolean?>

    /** Whether the server has M8's balances (null until the probe answers). */
    public val balancesAvailable: Flow<Boolean?>

    /** The lists whose bills a pull has refreshed this session. */
    public val pulledLists: Flow<Set<UUID>>

    public val fxTable: Flow<FxTable?>

    /** Fetches today's rates when a foreign amount shows and they're not fresh. */
    public suspend fun refreshRates()

    public suspend fun canRecord(
        from: BillSettlementSnapshot.Party,
        to: BillSettlementSnapshot.Party,
        listId: UUID,
    ): Boolean

    public suspend fun canAnswer(settlement: BillSettlementSnapshot): Boolean

    public suspend fun canCreateExpense(listId: UUID): Boolean

    /** Every row held of the payment [settlement] is part of. */
    public fun payment(settlement: BillSettlementSnapshot): List<BillSettlementSnapshot>

    public suspend fun toConfirm(listIds: List<UUID>): List<BillSettlementSnapshot>

    public val confirmRequest: StateFlow<SettlementPromptRequest?>

    public fun clearConfirmRequest(request: SettlementPromptRequest)

    public val promptMemory: PaymentPromptMemory

    public fun dismissDeclined(ids: List<UUID>)

    /** The payees' links of the list (memory-cached): null when none could be read. */
    public suspend fun links(rootListId: UUID): Map<String, PaymentHandles>?

    /** False once the server said it has no payment links. */
    public val linksAvailable: Flow<Boolean?>

    // Recurring bills

    public fun recurrences(listId: UUID): Flow<List<RecurrenceSnapshot>>

    public suspend fun canCreateRecurrence(listId: UUID): Boolean

    public suspend fun canManage(template: RecurrenceSnapshot): Boolean

    public suspend fun createRecurrence(
        draft: com.mwbm.clearlist.core.featureslogic.RecurrenceDraft,
        listId: UUID,
    ): UUID

    public suspend fun updateRecurrence(
        draft: com.mwbm.clearlist.core.featureslogic.RecurrenceDraft,
        id: UUID,
    ): UUID

    public suspend fun deleteRecurrence(id: UUID)

    public fun now(): Instant

    /** A trip's scope from its root: the root, then its stops (iOS `TripTree.tree(rootID:)`). */
    public suspend fun tripScope(rootId: UUID): BalanceScope

    /** `clearlist.openSettlementID`: a tapped alert's payment, lowercase, or "" (iOS `@AppStorage`). */
    public val openSettlementId: Flow<String>

    public suspend fun clearOpenSettlement()

    /** The scope's live and declined settlements now: what a tapped alert's payment is looked up among. */
    public fun knownSettlements(listIds: List<UUID>): List<BillSettlementSnapshot>
}

/** [BalancesEnvironment] over the app's stores. */
public class AppBalancesEnvironment
    @Inject
    constructor(
        private val shared: SharedBills,
        private val personal: PersonalBillStore,
        private val fx: FxRates,
        private val links: PaymentLinksRepository,
        private val auth: com.mwbm.clearlist.core.network.AuthClient,
        private val settings: com.mwbm.clearlist.core.data.AppSettings,
        private val lists: com.mwbm.clearlist.core.data.ListStore,
    ) : BalancesEnvironment {
        override val myUserId: String? get() = auth.currentUserId?.lowercase()

        override val homeCurrency: String get() = settings[com.mwbm.clearlist.core.data.AppSetting.CURRENCY_CODE]

        override val isSignedIn: Boolean get() = auth.isAuthenticated

        private val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        private val observed = ChangeSignalingStore(personal) { changes.tryEmit(Unit) }

        override val settlementChanges: Flow<Unit> get() = changes

        override fun store(shared: Boolean): com.mwbm.clearlist.core.data.BillStore = if (shared) this.shared else observed

        override fun answerer(shared: Boolean): PaymentAnswering? = if (shared) this.shared else null

        override fun open(listIds: List<UUID>): Unit = shared.open(listIds)

        override fun bills(scope: BalanceScope): Flow<List<BillSnapshot>> =
            when {
                scope.shared -> shared.billsByList.map { all -> scope.listIds.flatMap { all[it].orEmpty() } }
                scope.listIds.isEmpty() -> personal.observeAllBills().map { all -> all.filter { it.listId == null } }
                else ->
                    combine(scope.listIds.map { personal.observeBills(it) }) { held -> held.toList().flatten() }
            }

        override fun sharedSettlements(listIds: List<UUID>): Flow<List<BillSettlementSnapshot>> =
            shared.settlementsByList.map { all -> listIds.flatMap { all[it].orEmpty() } }

        override suspend fun personalSettlements(scope: BalanceScope): List<BillSettlementSnapshot> =
            if (scope.listIds.isEmpty()) personal.settlements(null) else scope.listIds.flatMap { personal.settlements(it) }

        override fun declined(listIds: List<UUID>): Flow<List<BillSettlementSnapshot>> =
            combine(shared.declinedByList, shared.dismissedDeclined) { _, _ -> listIds.flatMap { shared.declined(it) } }

        override val billsAvailable: Flow<Boolean?> get() = shared.isAvailable

        override val balancesAvailable: Flow<Boolean?> get() = shared.balancesAvailable

        override val pulledLists: Flow<Set<UUID>> get() = shared.lastPulled.map { it.keys }

        override val fxTable: Flow<FxTable?> get() = fx.table

        override suspend fun refreshRates() {
            if (auth.isAuthenticated) fx.refreshIfNeeded()
        }

        override suspend fun canRecord(
            from: BillSettlementSnapshot.Party,
            to: BillSettlementSnapshot.Party,
            listId: UUID,
        ): Boolean = shared.canRecord(from, to, listId)

        override suspend fun canAnswer(settlement: BillSettlementSnapshot): Boolean = shared.canAnswer(settlement)

        override suspend fun canCreateExpense(listId: UUID): Boolean = shared.canCreateExpense(listId)

        override fun payment(settlement: BillSettlementSnapshot): List<BillSettlementSnapshot> = shared.payment(settlement)

        override suspend fun toConfirm(listIds: List<UUID>): List<BillSettlementSnapshot> = shared.toConfirm(listIds)

        override val confirmRequest: StateFlow<SettlementPromptRequest?> get() = shared.confirmRequest

        override fun clearConfirmRequest(request: SettlementPromptRequest): Unit = shared.clearConfirmRequest(request)

        override val promptMemory: PaymentPromptMemory get() = shared.promptMemory

        override fun dismissDeclined(ids: List<UUID>): Unit = shared.dismissDeclined(ids)

        override suspend fun links(rootListId: UUID): Map<String, PaymentHandles>? = links.links(rootListId)

        override val linksAvailable: Flow<Boolean?> get() = links.isAvailable

        override fun recurrences(listId: UUID): Flow<List<RecurrenceSnapshot>> = shared.recurrencesByList.map { it[listId].orEmpty() }

        override suspend fun canCreateRecurrence(listId: UUID): Boolean = shared.canCreateRecurrence(listId)

        override suspend fun canManage(template: RecurrenceSnapshot): Boolean = shared.canManage(template)

        override suspend fun createRecurrence(
            draft: com.mwbm.clearlist.core.featureslogic.RecurrenceDraft,
            listId: UUID,
        ): UUID = shared.createRecurrence(draft, listId)

        override suspend fun updateRecurrence(
            draft: com.mwbm.clearlist.core.featureslogic.RecurrenceDraft,
            id: UUID,
        ): UUID = shared.updateRecurrence(draft, id)

        override suspend fun deleteRecurrence(id: UUID): Unit = shared.deleteRecurrence(id)

        override fun now(): Instant = Instant.now()

        override suspend fun tripScope(rootId: UUID): BalanceScope {
            val tree = lists.observeTree(rootId, auth.accountScope).first()
            val ordered =
                com.mwbm.clearlist.core.featureslogic.TripTree
                    .tree(rootId, tree)
            val root = ordered.firstOrNull()
            return BalanceScope(
                recordListId = rootId,
                listIds = ordered.map { it.id }.ifEmpty { listOf(rootId) },
                shared = root?.isSharedRemotely == true,
                tripLists =
                    ordered.map {
                        com.mwbm.clearlist.feature.listdetail
                            .BillListName(it.id, it.name)
                    },
            )
        }

        override val openSettlementId: Flow<String> get() = settings.flow(com.mwbm.clearlist.core.data.AppSetting.OPEN_SETTLEMENT_ID)

        override suspend fun clearOpenSettlement() {
            settings.set(com.mwbm.clearlist.core.data.AppSetting.OPEN_SETTLEMENT_ID, "")
        }

        override fun knownSettlements(listIds: List<UUID>): List<BillSettlementSnapshot> =
            listIds.flatMap { shared.settlements(it) + shared.declined(it) }
    }

@Module
@InstallIn(SingletonComponent::class)
public interface BalancesUiModule {
    @Binds
    public fun environment(environment: AppBalancesEnvironment): BalancesEnvironment
}

/**
 * A personal store that says when a payment changed: Room's payments have no flow of their own (iOS reads them through
 * `@Query`), so a Balances screen reads them again on each signal.
 */
internal class ChangeSignalingStore(
    private val inner: PersonalBillStore,
    private val changed: () -> Unit,
) : PersonalBillStore by inner {
    override suspend fun record(
        plan: com.mwbm.clearlist.core.featureslogic.SettlementPlan,
        listId: UUID?,
    ): List<UUID> = inner.record(plan, listId).also { changed() }

    override suspend fun remove(settlements: List<BillSettlementSnapshot>) {
        inner.remove(settlements)
        changed()
    }

    override suspend fun restore(settlements: List<BillSettlementSnapshot>) {
        inner.restore(settlements)
        changed()
    }
}
