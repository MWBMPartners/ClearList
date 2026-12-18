package com.mwbm.clearlist.feature.bills

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.BalanceActions
import com.mwbm.clearlist.core.data.PaymentPromptChoice
import com.mwbm.clearlist.core.data.PaymentToast
import com.mwbm.clearlist.core.featureslogic.BalanceContext
import com.mwbm.clearlist.core.featureslogic.BalanceHistory
import com.mwbm.clearlist.core.featureslogic.BalanceMath
import com.mwbm.clearlist.core.featureslogic.BalanceNames
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BalanceRowState
import com.mwbm.clearlist.core.featureslogic.BalanceText
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.FxMath
import com.mwbm.clearlist.core.featureslogic.FxTable
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.PaymentRow
import com.mwbm.clearlist.core.featureslogic.PaymentRows
import com.mwbm.clearlist.core.featureslogic.SettleUp
import com.mwbm.clearlist.core.featureslogic.rowPending
import com.mwbm.clearlist.core.network.ErrorText
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

// The Balances screen's state (holiday plan M8, docs/plans/designs/M8-balances.md §9.3, §9.10): the device user's position, the
// Settle Up rows, the payments waiting for the other person to agree, former members, notes and the history of confirmed
// payments. iOS: ViewsBalancesView.swift:50-460 (the view's computed `context`, `screen` and sections).

/** One Settle Up row: its words, what it says to TalkBack and whether the device's user may record it (iOS `settleRow`). */
@Immutable
public data class SettleRowUi(
    val row: BalanceRow,
    val text: String,
    /** "≈ £8.36" under a foreign amount. */
    val converted: String?,
    /** "Left the list". */
    val left: Boolean,
    /** "£10.00 waiting to be confirmed". */
    val waiting: String?,
    val label: String,
    val canSettle: Boolean,
    val transferTag: String,
    val settleTag: String,
)

/** One "Waiting to Be Confirmed" row (iOS `pendingSection`): the payment, and its words as TalkBack reads them. */
@Immutable
public data class PendingRowUi(
    val payment: PaymentRow,
    val index: Int,
    val dateText: String?,
    val label: String,
)

/** One confirmed payment of the history (iOS `historyRow`). */
@Immutable
public data class HistoryRowUi(
    val settlement: BillSettlementSnapshot,
    val index: Int,
    val text: String,
    val second: String,
    val label: String,
    /** Every row of the payment, for the remove alert and the toast's Undo. */
    val payment: List<BillSettlementSnapshot>,
    val canRemove: Boolean,
)

@Immutable
public data class BalancesFooter(
    val rates: String? = null,
    val noRate: String? = null,
    /** "Showing what this phone last saw." */
    val offline: Boolean = false,
)

@Immutable
public data class BalancesState(
    val loaded: Boolean = false,
    /** A shared scope on a server without bills ("Bills Aren't Available"). */
    val unavailable: Boolean = false,
    val empty: Boolean = false,
    val context: BalanceContext? = null,
    val summary: List<String> = emptyList(),
    val total: String? = null,
    val settleRows: List<SettleRowUi> = emptyList(),
    val pending: List<PendingRowUi> = emptyList(),
    val former: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    val history: List<HistoryRowUi> = emptyList(),
    val footer: BalancesFooter = BalancesFooter(),
    val canAddExpense: Boolean = false,
    val shared: Boolean = false,
    /** Shared scope on a server that's known to lack M8: no Settle Up buttons say so in their sheet. */
    val toast: PaymentToast? = null,
    val error: String? = null,
    /** The recipient's prompt (§9.10), the decline alert, the cancel alert and the remove alert. */
    val prompt: PaymentRow? = null,
    val declining: PaymentRow? = null,
    val cancelling: PaymentRow? = null,
    val removing: List<BillSettlementSnapshot>? = null,
    /** The row (a pending payment's id or a history settlement's) to scroll to: a tapped alert's payment. */
    val focusRow: UUID? = null,
)

/** What the presenter needs that the stores answer (precomputed, as the answers suspend). */
internal class BalancesInput(
    val scope: BalanceScope,
    val bills: List<BillSnapshot>,
    val live: List<BillSettlementSnapshot>,
    val declined: List<BillSettlementSnapshot>,
    val members: Map<String, String>,
    val onList: Set<String>?,
    val me: String?,
    val home: String,
    val table: FxTable?,
    val pulled: Set<UUID>,
    val billsAvailable: Boolean?,
    val canRecord: (BalanceRow) -> Boolean,
    /** Whether the device's user may take the payment back (every row of it). */
    val canRemove: (List<BillSettlementSnapshot>) -> Boolean,
    val payment: (BillSettlementSnapshot) -> List<BillSettlementSnapshot>,
    val canAddExpense: Boolean,
    val zone: ZoneId = ZoneId.systemDefault(),
    val locale: Locale = Locale.getDefault(),
)

/** What the screen shows for [BalancesInput] (iOS `BalancesView.screen`'s sections); pure. */
internal object BalancesPresenter {
    fun context(input: BalancesInput): BalanceContext {
        val myKey = input.me?.let(PartyKey::member) ?: PartyKey.ME
        val names = BalanceNames(myKey, input.members, input.onList)
        val ledger = BalanceMath.ledger(input.bills, input.live)
        return BalanceContext(
            recordListId = input.scope.recordListId,
            listIds = input.scope.listIds,
            isShared = input.scope.shared,
            me = input.me,
            names = names,
            ledger = ledger,
            rows = ledger.rows(myKey),
            home = input.home,
            table = input.table,
            compliance = BalanceText.complianceText(input.bills.map { it.source }),
        )
    }

    private fun dayText(
        instant: Instant?,
        input: BalancesInput,
    ): String? =
        instant
            ?.let { BillDates.string(it.atZone(input.zone).toLocalDate()) }
            ?.let { BillDates.text(it, input.locale) }

    fun present(input: BalancesInput): BalancesState {
        val context = context(input)
        val ledger = context.ledger
        val names = context.names
        val locale = input.locale
        val home = context.home
        val unavailable = input.scope.shared && input.billsAvailable == false
        val pendingRows = PaymentRows.rows(input.live, input.declined, context.me, names, ledger, locale)
        val settleRows =
            context.rows.map { row ->
                val text = BalanceText.row(row, names, ledger, locale)
                val convertedMinor: Long? =
                    if (row.currency == home) null else context.table?.let { FxMath.convert(row.amount, row.currency, home, it) }
                val remaining = BalanceRowState.remaining(row, ledger)
                val waiting = ledger.pendingAmount(row.from, row.to, row.currency)
                val canSettle = input.canRecord(row) && remaining > 0
                val waitingText = if (waiting > 0) BalanceText.rowPending(waiting, row.currency, locale) else null
                SettleRowUi(
                    row = row,
                    text = text,
                    converted = convertedMinor?.let { BalanceText.converted(it, home, locale) },
                    left = names.hasLeft(row.from) || names.hasLeft(row.to),
                    waiting = waitingText,
                    label =
                        BalanceText.rowLabel(row, names, ledger, convertedMinor, home, locale) +
                            (waitingText?.let { ", $it" } ?: ""),
                    canSettle = canSettle,
                    transferTag = BalanceText.identifier("balances-transfer", row, names, ledger),
                    settleTag = BalanceText.identifier("balances-settle", row, names, ledger),
                )
            }
        val pending =
            pendingRows.mapIndexed { index, payment ->
                val day = dayText(payment.date, input)
                PendingRowUi(payment, index, day, if (day != null) "${payment.text}, $day" else payment.text)
            }
        val history =
            BalanceHistory.rows(input.live).mapIndexed { index, settlement ->
                val text = BalanceText.payment(settlement, names, ledger, locale)
                val together = BalanceText.settledTogether(settlement, locale)
                val day = dayText(settlement.settledAt ?: settlement.createdAt, input)
                val payment = if (input.scope.shared) input.payment(settlement) else BalanceHistory.payment(settlement, input.live)
                HistoryRowUi(
                    settlement = settlement,
                    index = index,
                    text = text,
                    second = listOfNotNull(day, together).joinToString(" · "),
                    label = listOfNotNull(text, day).joinToString(", "),
                    payment = payment,
                    canRemove = input.canRemove(payment),
                )
            }
        val currencies = HashSet(context.rows.map { it.currency })
        currencies.addAll(ledger.position(names.myKey).keys)
        val foreign = currencies.filter { it != home }
        val table = context.table
        val converted = table != null && foreign.any { table.has(it) && table.has(home) }
        val missing = table?.let { t -> foreign.filter { !t.has(it) || !t.has(home) }.sorted() }.orEmpty()
        val offline = input.scope.shared && input.scope.listIds.any { it !in input.pulled }
        return BalancesState(
            loaded = true,
            unavailable = unavailable,
            empty = ledger.isEmpty && input.live.isEmpty() && input.declined.isEmpty(),
            context = context,
            summary = BalanceText.summary(ledger, names, locale),
            total = BalanceText.total(ledger, names, home, table, locale),
            settleRows = settleRows,
            pending = pending,
            former =
                ledger.formerRows.map {
                    BalanceText.former(it.key, it.amount, it.currency, names, ledger, locale)
                },
            notes = BalanceText.notes(ledger, locale),
            history = history,
            footer =
                BalancesFooter(
                    rates = if (converted) BalanceText.rates(table, locale) else null,
                    noRate = BalanceText.noRate(missing),
                    offline = offline,
                ),
            canAddExpense = input.canAddExpense,
            shared = input.scope.shared,
        )
    }
}

/** What's on top of the screen: the toast, the alerts and the prompt, and whether a sheet is up (iOS `@State`s). */
@Immutable
private data class Dialogs(
    val toast: PaymentToast? = null,
    val error: String? = null,
    val prompt: PaymentRow? = null,
    val declining: PaymentRow? = null,
    val cancelling: PaymentRow? = null,
    val removing: List<BillSettlementSnapshot>? = null,
    /** A sheet over the screen (Settle Up, Add Expense, Bills) is up. */
    val sheetUp: Boolean = false,
    val focusRow: UUID? = null,
)

/** The Balances screen's view model (iOS `BalancesView`, ViewsBalancesView.swift:50-460, :575-640). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = BalancesViewModel.Factory::class)
public class BalancesViewModel
    @AssistedInject
    constructor(
        @Assisted private val scope: BalanceScope,
        /** A payment's alert named this settlement: its row is scrolled to, and the confirm prompt opens when it's mine. */
        @Assisted private val focus: UUID?,
        private val env: BalancesEnvironment,
        private val bills: BillEnvironment,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(
                scope: BalanceScope,
                focus: UUID?,
            ): BalancesViewModel
        }

        private val dialogs = MutableStateFlow(Dialogs())
        private val tick = MutableStateFlow(0)
        private val store = env.store(scope.shared)
        private val actions = BalanceActions(store, env.answerer(scope.shared))
        private var toastJob: Job? = null

        /** The alert's payment was scrolled to; its prompt was considered (apart from the scroll, which can come first). */
        private var focused = false
        private var focusPrompted = false

        private val live: Flow<List<BillSettlementSnapshot>> =
            if (scope.shared) {
                env.sharedSettlements(scope.listIds)
            } else {
                combine(env.bills(scope), tick, env.settlementChanges.onStart { emit(Unit) }) { _, _, _ -> Unit }
                    .mapLatest { env.personalSettlements(scope) }
            }

        private val members = bills.members(scope.recordListId.takeIf { scope.shared })

        private data class Raw(
            val bills: List<BillSnapshot>,
            val live: List<BillSettlementSnapshot>,
            val declined: List<BillSettlementSnapshot>,
            val members: List<com.mwbm.clearlist.core.network.ListShareMember>,
        )

        private data class Context(
            val table: FxTable?,
            val pulled: Set<UUID>,
            val available: Boolean?,
        )

        private val raw: Flow<Raw> =
            combine(
                env.bills(scope),
                live,
                if (scope.shared) env.declined(scope.listIds) else flowOf(emptyList()),
                members,
            ) { b, l, d, m -> Raw(b, l, d, m) }

        private val presented: Flow<BalancesState> =
            combine(raw, combine(env.fxTable, env.pulledLists, env.billsAvailable) { t, p, a -> Context(t, p, a) }, tick) { r, c, _ ->
                r to c
            }.mapLatest { (r, c) ->
                val me = if (scope.shared) env.myUserId else null
                val names = LinkedHashMap<String, String>()
                for (member in r.members) {
                    val name = member.displayName
                    if (!name.isNullOrEmpty()) names.putIfAbsent(member.userId.lowercase(), name)
                }
                val onList =
                    r.members
                        .map { it.userId.lowercase() }
                        .toSet()
                        .takeIf { scope.shared && r.members.isNotEmpty() }
                // Who may do what is the store's to say, and it suspends: asked once per row, then the view is plain data.
                val ledger = BalanceMath.ledger(r.bills, r.live)
                val myKey = me?.let(PartyKey::member) ?: PartyKey.ME
                val recordable = HashSet<BalanceRow>()
                for (row in ledger.rows(myKey)) {
                    val from = SettleUp.party(row.from, ledger.parties)
                    val to = SettleUp.party(row.to, ledger.parties)
                    val allowed =
                        when {
                            from == null || to == null -> false
                            !scope.shared -> true
                            else -> scope.recordListId?.let { env.canRecord(from, to, it) } ?: false
                        }
                    if (allowed) recordable += row
                }
                val removable = HashMap<List<UUID>, Boolean>()
                for (settlement in BalanceHistory.rows(r.live)) {
                    val payment = payment(settlement, r.live)
                    removable.getOrPut(payment.map { it.id }) { store.canRemove(payment) }
                }
                val canAdd = canAddExpense()
                BalancesPresenter.present(
                    BalancesInput(
                        scope = scope,
                        bills = r.bills,
                        live = r.live,
                        declined = r.declined,
                        members = names,
                        onList = onList,
                        me = me,
                        home = env.homeCurrency,
                        table = c.table,
                        pulled = c.pulled,
                        billsAvailable = c.available,
                        canRecord = { it in recordable },
                        canRemove = { removable[it.map { s -> s.id }] ?: false },
                        payment = { payment(it, r.live) },
                        canAddExpense = canAdd,
                    ),
                )
            }.shareIn(viewModelScope, SharingStarted.Eagerly, 1)

        public val state: StateFlow<BalancesState> =
            combine(presented, dialogs) { shown, over ->
                shown.copy(
                    toast = over.toast,
                    error = over.error,
                    prompt = over.prompt,
                    declining = over.declining,
                    cancelling = over.cancelling,
                    removing = over.removing,
                    focusRow = over.focusRow,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, BalancesState(shared = scope.shared))

        init {
            // Refusals of changes made from here (a payment, an expense) arrive as an alert (iOS `billRefusals`, :189).
            viewModelScope.launch {
                bills.collectRefusals(
                    scope.recordListId,
                    null,
                    dialogs.map { !it.sheetUp },
                ) { message -> dialogs.update { it.copy(error = message) } }
            }
            // The rates are fetched once a foreign amount shows (iOS `refreshRates`, :183-187).
            viewModelScope.launch {
                presented
                    .map { shown ->
                        val context = shown.context ?: return@map false
                        val home = context.home
                        context.rows.any { it.currency != home } ||
                            context.ledger
                                .position(context.names.myKey)
                                .keys
                                .any { it != home }
                    }.distinctUntilChanged()
                    .collect { foreign -> if (foreign) env.refreshRates() }
            }
            // The recipient's prompt: on opening, when the waiting list changes, for a refused record, and when a sheet or alert
            // that was up closes (iOS `.onChange(of: pending…)`, `confirmRequest`, `isBusy`; T8 review finding 4).
            viewModelScope.launch {
                combine(presented, env.confirmRequest, dialogs.map { busy(it) }.distinctUntilChanged()) { shown, _, _ -> shown }
                    .collect { considerPrompt(it) }
            }
            // A tapped alert's payment is scrolled to once its row exists (iOS `.task(id: pending.map(\.id))`, :276-287).
            if (focus != null) {
                viewModelScope.launch {
                    presented.collect { shown ->
                        if (focused) return@collect
                        val row =
                            shown.pending
                                .firstOrNull { p -> p.payment.rows.any { it.id == focus || it.groupId == focus } }
                                ?.payment
                                ?.id
                                ?: shown.history
                                    .firstOrNull { it.settlement.id == focus || it.settlement.groupId == focus }
                                    ?.settlement
                                    ?.id
                        if (row != null) {
                            focused = true
                            dialogs.update { it.copy(focusRow = row) }
                        }
                    }
                }
            }
        }

        private fun payment(
            settlement: BillSettlementSnapshot,
            all: List<BillSettlementSnapshot>,
        ): List<BillSettlementSnapshot> = if (scope.shared) env.payment(settlement) else BalanceHistory.payment(settlement, all)

        private suspend fun canAddExpense(): Boolean {
            val root = scope.recordListId ?: return true
            return if (scope.shared) env.canCreateExpense(root) else true
        }

        /** The screen appeared: a shared scope's bills and payments are pulled (iOS `.task(id: tree)`). */
        public fun shown() {
            if (scope.shared) env.open(scope.listIds)
        }

        /** A sheet over the screen (Settle Up, Add Expense, Bills) went up or came down. */
        public fun setSheetUp(up: Boolean) {
            dialogs.update { it.copy(sheetUp = up) }
        }

        /** The scroll to the alert's payment happened. */
        public fun focusShown() {
            dialogs.update { it.copy(focusRow = null) }
        }

        private fun busy(over: Dialogs): Boolean = over.sheetUp || over.removing != null || over.cancelling != null || over.error != null

        /**
         * The recipient's prompt (§9.10): the payment a refused record pointed at, the one a tapped alert named, or the first
         * payment waiting for this user that the session hasn't asked about. Not while a sheet or another alert is up.
         */
        private suspend fun considerPrompt(shown: BalancesState) {
            val over = dialogs.value
            if (!scope.shared || over.prompt != null || over.declining != null || busy(over)) return
            val context = shown.context ?: return
            val liveRows = currentLive()
            val rows = PaymentRows.rows(liveRows, emptyList(), context.me, context.names, context.ledger)
            val answerable = liveRows.filter { env.canAnswer(it) }.toSet()
            val memory = env.promptMemory
            val request = env.confirmRequest.value
            val choice =
                PaymentPromptChoice.choose(
                    request = request,
                    listIds = scope.listIds,
                    focus = focus,
                    focusConsidered = focusPrompted,
                    live = liveRows,
                    canAnswer = { it in answerable },
                    toConfirm = env.toConfirm(scope.listIds),
                    asked = memory.asked,
                )
            if (focus != null && !focusPrompted && liveRows.any { it.id == focus || it.groupId == focus }) focusPrompted = true

            fun open(settlement: BillSettlementSnapshot) {
                val row =
                    rows.firstOrNull { r ->
                        r.canConfirm &&
                            r.rows.any { it.id == settlement.id || (it.groupId == settlement.groupId && settlement.groupId != null) }
                    } ?: return
                memory.markAsked(settlement)
                dialogs.update { it.copy(prompt = row) }
            }
            when (choice) {
                is PaymentPromptChoice.Request -> {
                    env.clearConfirmRequest(choice.request)
                    open(choice.settlement)
                }
                is PaymentPromptChoice.Focus -> open(choice.settlement)
                is PaymentPromptChoice.Next -> open(choice.settlement)
                PaymentPromptChoice.WaitingForRequest, PaymentPromptChoice.None -> Unit
            }
        }

        private suspend fun currentLive(): List<BillSettlementSnapshot> = live.first()

        // The buttons

        /** "Confirm" on a row or in the prompt. */
        public fun confirm(row: PaymentRow) {
            dialogs.update { it.copy(prompt = null) }
            run { toast(actions.confirm(row)) }
        }

        /** "I haven't received it" / "Not Yet": asks first, as declining is final. */
        public fun askDecline(row: PaymentRow) {
            dialogs.update { it.copy(prompt = null, declining = row) }
        }

        public fun decline(row: PaymentRow) {
            dialogs.update { it.copy(declining = null) }
            run { actions.decline(row) }
        }

        public fun askCancel(row: PaymentRow) {
            dialogs.update { it.copy(cancelling = row) }
        }

        public fun cancel(row: PaymentRow) {
            dialogs.update { it.copy(cancelling = null) }
            run { toast(actions.cancel(row)) }
        }

        public fun askRemove(payment: List<BillSettlementSnapshot>) {
            dialogs.update { it.copy(removing = payment) }
        }

        public fun remove(payment: List<BillSettlementSnapshot>) {
            dialogs.update { it.copy(removing = null) }
            run { toast(actions.remove(payment)) }
        }

        /** The toast's Undo. */
        public fun undo(toast: PaymentToast) {
            val rows = toast.undo ?: return
            toastJob?.cancel()
            dialogs.update { it.copy(toast = null) }
            run { actions.restore(rows) }
        }

        /** "Later": the prompt goes; the payment stays under Waiting to Be Confirmed. */
        public fun promptLater() {
            dialogs.update { it.copy(prompt = null) }
        }

        public fun dismissDecline() {
            dialogs.update { it.copy(declining = null) }
        }

        public fun dismissCancel() {
            dialogs.update { it.copy(cancelling = null) }
        }

        public fun dismissRemove() {
            dialogs.update { it.copy(removing = null) }
        }

        /** "Dismiss" on a declined payment: forgotten on this device. */
        public fun dismissDeclined(row: PaymentRow) {
            env.dismissDeclined(row.rows.map { it.id })
        }

        public fun dismissError() {
            dialogs.update { it.copy(error = null) }
        }

        private fun toast(value: PaymentToast) {
            toastJob?.cancel()
            dialogs.update { it.copy(toast = value) }
            toastJob =
                viewModelScope.launch {
                    delay(TOAST_MILLIS)
                    dialogs.update { it.copy(toast = null) }
                }
        }

        private fun run(work: suspend () -> Unit) {
            viewModelScope.launch {
                try {
                    work()
                    tick.update { it + 1 }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    dialogs.update { it.copy(error = ErrorText.message(failure)) }
                }
            }
        }

        public companion object {
            /** How long the toast shows before it goes (iOS `toast`, ViewsBalancesView.swift:650: 5 s). */
            public const val TOAST_MILLIS: Long = 5_000
        }
    }
