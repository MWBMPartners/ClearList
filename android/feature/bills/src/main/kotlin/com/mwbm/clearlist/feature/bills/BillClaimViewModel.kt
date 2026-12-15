package com.mwbm.clearlist.feature.bills

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.ListShareMember
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Who a tap claims for: the device's user, or the person a manager chose. Someone who isn't (or is no longer) a manager always
 * claims for themselves (iOS `BillClaimTarget.resolve`, ViewsBillClaimView.swift:42-47).
 */
public object BillClaimTarget {
    public fun resolve(
        claimingFor: UUID?,
        manages: Boolean,
        bill: BillSnapshot,
        myId: UUID?,
    ): UUID? = if (!manages || claimingFor == null || bill.participant(claimingFor) == null) myId else claimingFor
}

/** What the claim screen shows. */
@Immutable
public data class BillClaimState(
    val loaded: Boolean = false,
    /** Null once the bill has gone (or before it is read). */
    val bill: BillSnapshot? = null,
    /** The list's members' names by user id, with [myUserId], for [com.mwbm.clearlist.core.featureslogic.BillNames]. */
    val members: Map<String, String> = emptyMap(),
    val myUserId: String? = null,
    /** Whether the device's user manages this bill now (it can change while the screen is open). */
    val manages: Boolean = false,
    val myParticipantId: UUID? = null,
    /** Who taps claim for (a manager's choice); null is the device's user. */
    val claimingFor: UUID? = null,
    /**
     * Whether the claiming-for person may say "I didn't have any" now (M9.10; iOS `canMark`, ViewsBillClaimView.swift:517-521): the
     * store's rule (who may mark, the open bill, the shared extras probe); for the device's user not on the bill yet, an open
     * bill and, on a shared one, the probe.
     */
    val canMark: Boolean = false,
    /** The bottom toast (a refusal, or a note). */
    val toast: String? = null,
    /** A refusal explained over Share Among or Everyone's Totals, which hide the toast (iOS `billRefusalAlert`). */
    val alert: String? = null,
    /** Counts the changes that went through, for the selection haptic (iOS `revision`, ViewsBillClaimView.swift:75, :117, :541). */
    val revision: Int = 0,
) {
    /** The person a tap claims for; null when the device's user isn't on the bill yet. */
    val target: UUID? get() = bill?.let { BillClaimTarget.resolve(claimingFor, manages, it, myParticipantId) }
}

/** What a claim action works out from: the target's parts on the line now, and what they could have. */
public data class ClaimState(
    val current: Long,
    val available: Long,
)

/**
 * The claim screen's view model (iOS `BillClaimView`, ViewsBillClaimView.swift:49-505): the bill, live from its store, and every
 * change. Each goes through the bill's store, which refuses what the rules refuse; the reason shows as a toast.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = BillClaimViewModel.Factory::class)
public class BillClaimViewModel
    @AssistedInject
    constructor(
        @Assisted public val ref: BillRef,
        private val env: BillEnvironment,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(ref: BillRef): BillClaimViewModel
        }

        private data class Local(
            val claimingFor: UUID? = null,
            val toast: String? = null,
            val alert: String? = null,
            val revision: Int = 0,
        )

        private val store = env.store(ref.isShared)
        private val local = MutableStateFlow(Local())

        /** Whether the screen is up; a closed one never takes (or clears) a refusal (iOS keeps `lastError` until one shows). */
        private val showing = MutableStateFlow(true)

        /** A sheet that explains its own refusals (the editor, Edit Line) is open: they wait for it. */
        private val sheetsOpen = MutableStateFlow(false)

        /** Share Among or Everyone's Totals is open: a refusal is explained there as an alert, not as the toast under it. */
        private val alertSheetOpen = MutableStateFlow(false)
        private val refusalsShown = combine(showing, sheetsOpen) { up, held -> up && !held }
        private var toastTimer: Job? = null

        /** Changes the screen starts outlive it (a delete asked for, then the sheet closing), as iOS's `Task`s do. */
        private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        private data class Inputs(
            val bill: BillSnapshot?,
            val members: List<ListShareMember>,
            val local: Local,
            val extras: Boolean?,
        )

        public val state: StateFlow<BillClaimState> =
            combine(store.observeBill(ref.id), env.members(ref.listId), local, env.extrasAvailable, ::Inputs)
                .mapLatest { (bill, members, local, extras) ->
                    val manages = bill?.let { store.canManage(it) } ?: false
                    val mine = bill?.let { store.myParticipantId(it) }
                    val target = bill?.let { BillClaimTarget.resolve(local.claimingFor.takeIf { manages }, manages, it, mine) }
                    val canMark =
                        when {
                            bill == null -> false
                            target != null -> store.canMarkHadNone(target, bill)
                            else -> bill.isOpen && (!ref.isShared || extras == true)
                        }
                    BillClaimState(
                        loaded = true,
                        bill = bill,
                        members = members.mapNotNull { m -> m.displayName?.takeIf { it.isNotEmpty() }?.let { m.userId to it } }.toMap(),
                        myUserId = env.myUserId,
                        manages = manages,
                        myParticipantId = mine,
                        canMark = canMark,
                        // A manager who no longer manages claims for themselves again.
                        claimingFor = local.claimingFor.takeIf { manages },
                        toast = local.toast,
                        alert = local.alert,
                        revision = local.revision,
                    )
                }.stateIn(viewModelScope, SharingStarted.Eagerly, BillClaimState(myUserId = env.myUserId))

        init {
            viewModelScope.launch { env.collectRefusals(ref.listId, ref.id, refusalsShown, ::refused) }
        }

        private var pulled = false

        /** The screen appeared: a shared list's bills are pulled, once per showing (not again after a rotation; iOS `.task`, :104-106). */
        public fun shown() {
            if (pulled) return
            pulled = true
            if (ref.isShared) ref.listId?.let(env::open)
        }

        /** The screen is up (true) or its composition has ended (false): a gone screen leaves refusals for the next one. */
        public fun setShowing(up: Boolean) {
            showing.value = up
        }

        /** A sheet over this screen explains its own refusals; the toast would be hidden under it (iOS :113-114). */
        public fun setSheetsOpen(open: Boolean) {
            sheetsOpen.value = open
        }

        /** Share Among or Everyone's Totals is open (iOS `billRefusalAlert`, ViewsBillShareAmongSheet.swift:86). */
        public fun setAlertSheetOpen(open: Boolean) {
            alertSheetOpen.value = open
        }

        public fun dismissAlert() {
            local.update { it.copy(alert = null) }
        }

        private fun refused(message: String) {
            if (alertSheetOpen.value) local.update { it.copy(alert = message) } else show(message)
        }

        public fun setClaimingFor(id: UUID?) {
            local.update { it.copy(claimingFor = id) }
        }

        // Claiming (§2.5)

        /** A tap: one more, up to the next whole unit, then back to none. */
        public fun tap(line: UUID): Unit = claim(line) { BillMath.nextTapParts(it.current, it.available) }

        public fun claimAll(line: UUID): Unit = claim(line) { BillMath.claimAllParts(it.available) }

        public fun claimPart(
            line: UUID,
            divisor: Long,
        ): Unit = claim(line) { BillMath.claimPartParts(divisor, it.available) }

        public fun unclaim(line: UUID): Unit = claim(line) { 0L }

        /**
         * "I didn't have any" for the claiming-for person: marks the line, or with [isOn] clears the mark, joining the bill first
         * when the device's user isn't on it yet (iOS `toggleNone`, :523-536).
         */
        public fun toggleNone(
            line: UUID,
            isOn: Boolean,
        ) {
            act {
                var bill = store.bill(ref.id) ?: throw BillStoreError.NotFound()
                var who = BillClaimTarget.resolve(local.value.claimingFor, store.canManage(bill), bill, store.myParticipantId(bill))
                if (who == null) {
                    if (!bill.isOpen) throw BillStoreError.Closed()
                    who = store.addParticipant(BillPerson.Me, bill.id)
                    bill = store.bill(ref.id) ?: bill
                }
                store.setHadNone(!isOn, line, who, bill.id)
            }
        }

        /** TalkBack's adjust up: to the next whole unit, never cycling. */
        public fun increment(line: UUID): Unit = claim(line) { BillMath.nextWholeUnitParts(it.current, it.available) }

        /** TalkBack's adjust down: to the previous whole unit, or none. */
        public fun decrement(line: UUID): Unit = claim(line) { BillMath.previousWholeUnitParts(it.current) }

        /**
         * Sets the claiming-for person's parts on a line to what [parts] works out, joining the bill first when the device's
         * user isn't on it yet (iOS `claim`, :466-481).
         */
        private fun claim(
            line: UUID,
            parts: (ClaimState) -> Long,
        ) {
            act {
                var bill = store.bill(ref.id) ?: throw BillStoreError.NotFound()
                var who = BillClaimTarget.resolve(local.value.claimingFor, store.canManage(bill), bill, store.myParticipantId(bill))
                if (who == null) {
                    if (!bill.isOpen) throw BillStoreError.Closed()
                    who = store.addParticipant(BillPerson.Me, bill.id)
                    bill = store.bill(ref.id) ?: bill
                }
                if (!store.canClaim(who, bill)) throw if (bill.isOpen) BillStoreError.Forbidden() else BillStoreError.Closed()
                val claimState = ClaimState(bill.parts(who, line), bill.available(who, line))
                store.setClaim(parts(claimState), line, who, bill.id)
            }
        }

        /** Share Among (managers): the line split evenly between [group]. */
        public fun shareAmong(
            line: UUID,
            group: List<UUID>,
        ) {
            act {
                val current = store.bill(ref.id) ?: throw BillStoreError.NotFound()
                store.setClaims(BillMath.shareAmong(group, line, current.input), current.id)
            }
        }

        public fun splitTheRestEvenly() {
            act {
                val current = store.bill(ref.id) ?: return@act
                store.setClaims(BillMath.splitTheRestEvenly(current.input), current.id)
            }
        }

        public fun close(): Unit = act { store.close(ref.id) }

        public fun reopen(): Unit = act { store.reopen(ref.id) }

        public fun deleteBill(): Unit = act { store.delete(ref.id) }

        public fun removeLine(line: UUID): Unit = act { store.removeLine(line, ref.id) }

        /** Edit Line: only what was changed in the sheet, onto the line as it is now (iOS :170-173). */
        public fun saveLine(
            original: BillSnapshot.Line,
            edited: BillSnapshot.Line,
        ) {
            act { BillLineChange.save(original, edited, ref.id, store) }
        }

        private fun act(work: suspend () -> Unit) {
            this.work.launch {
                try {
                    work()
                    local.update { it.copy(revision = it.revision + 1) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    show(ErrorText.message(error))
                }
            }
        }

        /** A toast for 3.5 seconds (iOS `show`, :483-491). */
        public fun show(message: String) {
            local.update { it.copy(toast = message) }
            toastTimer?.cancel()
            toastTimer =
                viewModelScope.launch {
                    delay(TOAST_MILLIS)
                    local.update { it.copy(toast = null) }
                }
        }

        private companion object {
            const val TOAST_MILLIS = 3_500L
        }
    }
