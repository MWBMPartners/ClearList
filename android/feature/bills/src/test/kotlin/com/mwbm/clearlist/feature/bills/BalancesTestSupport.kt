package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.data.PaymentAnswering
import com.mwbm.clearlist.core.data.PaymentHandles
import com.mwbm.clearlist.core.data.PaymentPromptMemory
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.data.SettlementPromptRequest
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.FxTable
import com.mwbm.clearlist.core.featureslogic.RecurrenceDraft
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

/** The recipient's side, recording what it was asked (iOS BalanceScreensTests' `Answers`). */
internal class Answers : PaymentAnswering {
    val confirmed = mutableListOf<BillSettlementSnapshot>()
    val declined = mutableListOf<BillSettlementSnapshot>()

    override suspend fun confirm(settlement: BillSettlementSnapshot) {
        confirmed += settlement
    }

    override suspend fun decline(settlement: BillSettlementSnapshot) {
        declined += settlement
    }
}

/**
 * What the M8 screens read beyond a bill store, scripted: payments, declined payments, rates, links and templates are fields the
 * test sets; a personal scope's bills and payments are the Room store's.
 */
internal class FakeBalancesEnvironment(
    val store: PersonalBillStore,
    override var myUserId: String? = null,
    override var homeCurrency: String = "GBP",
) : BalancesEnvironment {
    val settlements = MutableStateFlow<List<BillSettlementSnapshot>>(emptyList())
    val declinedRows = MutableStateFlow<List<BillSettlementSnapshot>>(emptyList())
    val sharedBills = MutableStateFlow<List<BillSnapshot>>(emptyList())
    val billsAvailableFlow = MutableStateFlow<Boolean?>(true)
    val balancesAvailableFlow = MutableStateFlow<Boolean?>(true)
    val pulled = MutableStateFlow<Set<UUID>>(emptySet())
    val rates = MutableStateFlow<FxTable?>(null)
    val answers = Answers()
    val answerable = mutableSetOf<UUID>()
    var recordable: (BillSettlementSnapshot.Party, BillSettlementSnapshot.Party) -> Boolean = { _, _ -> true }
    var expenseAllowed = true
    val opened = mutableListOf<List<UUID>>()
    var ratesRefreshed = 0
    val dismissedIds = MutableStateFlow<Set<UUID>>(emptySet())
    override val confirmRequest = MutableStateFlow<SettlementPromptRequest?>(null)
    override val promptMemory = PaymentPromptMemory()
    var links: Map<String, PaymentHandles>? = null
    val linksAvailableFlow = MutableStateFlow<Boolean?>(true)
    val templates = MutableStateFlow<List<RecurrenceSnapshot>>(emptyList())
    val savedDrafts = mutableListOf<Pair<UUID?, RecurrenceDraft>>()
    var canManageTemplates = true
    val deleted = mutableListOf<UUID>()
    val openSettlement = MutableStateFlow("")
    var clock: Instant = Instant.parse("2026-11-12T10:00:00Z")

    override val isSignedIn: Boolean get() = myUserId != null

    private val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    private val observed = ChangeSignalingStore(store) { changes.tryEmit(Unit) }

    override val settlementChanges: Flow<Unit> get() = changes

    override fun store(shared: Boolean): PersonalBillStore = observed

    override fun answerer(shared: Boolean): PaymentAnswering? = if (shared) answers else null

    override fun open(listIds: List<UUID>) {
        opened += listIds
    }

    override fun bills(scope: BalanceScope): Flow<List<BillSnapshot>> =
        when {
            scope.shared -> sharedBills
            scope.listIds.isEmpty() -> store.observeAllBills().map { all -> all.filter { it.listId == null } }
            else -> combine(scope.listIds.map { store.observeBills(it) }) { held -> held.toList().flatten() }
        }

    override fun sharedSettlements(listIds: List<UUID>): Flow<List<BillSettlementSnapshot>> =
        settlements.map { all -> all.filter { it.listId in listIds } }

    override suspend fun personalSettlements(scope: BalanceScope): List<BillSettlementSnapshot> =
        if (scope.listIds.isEmpty()) store.settlements(null) else scope.listIds.flatMap { store.settlements(it) }

    override fun declined(listIds: List<UUID>): Flow<List<BillSettlementSnapshot>> =
        combine(declinedRows, dismissedIds) { all, gone -> all.filter { it.listId in listIds && it.id !in gone } }

    override val billsAvailable: Flow<Boolean?> get() = billsAvailableFlow

    override val balancesAvailable: Flow<Boolean?> get() = balancesAvailableFlow

    override val pulledLists: Flow<Set<UUID>> get() = pulled

    override val fxTable: Flow<FxTable?> get() = rates

    override suspend fun refreshRates() {
        ratesRefreshed++
    }

    override suspend fun canRecord(
        from: BillSettlementSnapshot.Party,
        to: BillSettlementSnapshot.Party,
        listId: UUID,
    ): Boolean = recordable(from, to)

    override suspend fun canAnswer(settlement: BillSettlementSnapshot): Boolean =
        settlement.status == BillSettlementStatus.PENDING && settlement.id in answerable

    override suspend fun canCreateExpense(listId: UUID): Boolean = expenseAllowed

    override fun payment(settlement: BillSettlementSnapshot): List<BillSettlementSnapshot> {
        val group = settlement.groupId ?: return listOf(settlement)
        return settlements.value
            .filter { it.groupId == group }
            .sortedBy { it.id.toString() }
            .ifEmpty { listOf(settlement) }
    }

    override suspend fun toConfirm(listIds: List<UUID>): List<BillSettlementSnapshot> {
        val seen = HashSet<UUID>()
        return settlements.value
            .filter { it.listId in listIds && canAnswer(it) }
            .sortedWith(compareBy({ it.createdAt ?: Instant.MIN }, { it.id.toString() }))
            .filter { seen.add(it.groupId ?: it.id) }
    }

    override fun clearConfirmRequest(request: SettlementPromptRequest) {
        if (confirmRequest.value == request) confirmRequest.value = null
    }

    override fun dismissDeclined(ids: List<UUID>) {
        dismissedIds.value = dismissedIds.value + ids
    }

    override suspend fun links(rootListId: UUID): Map<String, PaymentHandles>? = links

    override val linksAvailable: Flow<Boolean?> get() = linksAvailableFlow

    override fun recurrences(listId: UUID): Flow<List<RecurrenceSnapshot>> = templates.map { all -> all.filter { it.listId == listId } }

    override suspend fun canCreateRecurrence(listId: UUID): Boolean = canManageTemplates

    override suspend fun canManage(template: RecurrenceSnapshot): Boolean = canManageTemplates

    override suspend fun createRecurrence(
        draft: RecurrenceDraft,
        listId: UUID,
    ): UUID {
        savedDrafts += listId to draft
        return UUID.randomUUID()
    }

    override suspend fun updateRecurrence(
        draft: RecurrenceDraft,
        id: UUID,
    ): UUID {
        savedDrafts += id to draft
        return id
    }

    override suspend fun deleteRecurrence(id: UUID) {
        deleted += id
    }

    override fun now(): Instant = clock

    override suspend fun tripScope(rootId: UUID): BalanceScope = BalanceScope(rootId, listOf(rootId), false)

    override val openSettlementId: Flow<String> get() = openSettlement

    override suspend fun clearOpenSettlement() {
        openSettlement.value = ""
    }

    override fun knownSettlements(listIds: List<UUID>): List<BillSettlementSnapshot> =
        (settlements.value + declinedRows.value).filter { it.listId in listIds }
}

/** The ids the balances tests use. */
internal object Ids {
    const val ME = "aaaaaaaa-0000-0000-0000-000000000001"
    const val SAM = "aaaaaaaa-0000-0000-0000-000000000002"
    const val ALEX = "aaaaaaaa-0000-0000-0000-000000000003"
    const val OLIVE = "aaaaaaaa-0000-0000-0000-000000000004"
    const val VERA = "aaaaaaaa-0000-0000-0000-000000000005"
    const val PAULA = "aaaaaaaa-0000-0000-0000-000000000006"
    val DAY: Instant = Instant.ofEpochSecond(1_794_000_000)
}

/** A payment between two members, pending unless said otherwise (iOS BalanceScreensTests.settlement). */
internal fun payment(
    from: String,
    to: String,
    amount: Long,
    list: UUID,
    currency: String = "GBP",
    by: String? = null,
    group: UUID? = null,
    paid: Pair<Long, String>? = null,
    at: Long = 0,
    id: UUID = UUID.randomUUID(),
    status: BillSettlementStatus = BillSettlementStatus.PENDING,
) = BillSettlementSnapshot(
    id = id,
    listId = list,
    billId = null,
    from = BillSettlementSnapshot.Party.Member(from),
    to = BillSettlementSnapshot.Party.Member(to),
    amountMinor = amount,
    currency = currency,
    settledAt = Ids.DAY.plusSeconds(at),
    createdBy = by ?: from,
    createdAt = Ids.DAY.plusSeconds(at),
    groupId = group,
    paidMinor = paid?.first,
    paidCurrency = paid?.second,
    fxDate = paid?.let { "2026-11-12" },
    status = status,
)

/** A shared scope's balances page state from plain data (no view model): who may record, remove and how payments group. */
internal fun balancesState(
    bills: List<BillSnapshot> = emptyList(),
    live: List<BillSettlementSnapshot> = emptyList(),
    declined: List<BillSettlementSnapshot> = emptyList(),
    list: UUID = UUID.randomUUID(),
    me: String? = Ids.ME,
    shared: Boolean = true,
    canRecord: (BalanceRow) -> Boolean = { true },
    canRemove: (List<BillSettlementSnapshot>) -> Boolean = { true },
    table: FxTable? = null,
    pulled: Set<UUID> = setOf(list),
    canAddExpense: Boolean = true,
): BalancesState =
    BalancesPresenter.present(
        BalancesInput(
            scope = BalanceScope(list, listOf(list), shared),
            bills = bills,
            live = live,
            declined = declined,
            members =
                mapOf(
                    Ids.ME to "Me",
                    Ids.SAM to "Sam",
                    Ids.ALEX to "Alex",
                    Ids.OLIVE to "Olive",
                    Ids.VERA to "Vera",
                    Ids.PAULA to "Paula",
                ),
            onList = null,
            me = if (shared) me else null,
            home = "GBP",
            table = table,
            pulled = pulled,
            billsAvailable = true,
            canRecord = canRecord,
            canRemove = canRemove,
            payment = { settlement ->
                live.filter { settlement.groupId != null && it.groupId == settlement.groupId }.ifEmpty { listOf(settlement) }
            },
            canAddExpense = canAddExpense,
            zone = java.time.ZoneOffset.UTC,
            locale = java.util.Locale.UK,
        ),
    )

/** Bills the balances tests share. */
internal object BalanceFixtures {
    /** "Taxi" £30.00 paid by Sam, split three ways with Alex and me: I owe Sam £10.00 and Alex owes Sam £10.00. */
    fun taxiPaidBySam(list: UUID): BillSnapshot {
        val place = listOf(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        val line = UUID.randomUUID()
        val ids = listOf(Ids.ME, Ids.SAM, Ids.ALEX)
        return BillSnapshot(
            id = UUID.randomUUID(),
            listId = list,
            source = com.mwbm.clearlist.core.featureslogic.BillSource.EXPENSE,
            payerParticipantId = place[1],
            currency = "GBP",
            merchant = "Taxi",
            status = com.mwbm.clearlist.core.featureslogic.BillStatus.CLOSED,
            createdAt = Ids.DAY,
            participants = ids.indices.map { BillSnapshot.Participant(place[it], BillSnapshot.Participant.Kind.Member(ids[it]), null, it) },
            lines = listOf(BillSnapshot.Line(line, "Taxi", 1, null, 3000, 0)),
            claims =
                place
                    .zip(
                        com.mwbm.clearlist.core.featureslogic.QuickSplit
                            .parts(listOf(1, 1, 1)),
                    ).map { (p, n) ->
                        com.mwbm.clearlist.core.featureslogic.BillMath
                            .Claim(line, p, n)
                    },
        )
    }
}
