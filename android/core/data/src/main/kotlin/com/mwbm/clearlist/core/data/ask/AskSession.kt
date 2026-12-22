package com.mwbm.clearlist.core.data.ask

import com.mwbm.clearlist.core.featureslogic.AskConsent
import com.mwbm.clearlist.core.featureslogic.AskContext
import com.mwbm.clearlist.core.featureslogic.AskEditField
import com.mwbm.clearlist.core.featureslogic.AskProposalCard
import com.mwbm.clearlist.core.featureslogic.AskProposalState
import com.mwbm.clearlist.core.featureslogic.AskProposalText
import com.mwbm.clearlist.core.featureslogic.AskReply
import com.mwbm.clearlist.core.featureslogic.AskStep
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.text
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.AskProposal
import com.mwbm.clearlist.core.network.AskStatus
import com.mwbm.clearlist.core.network.AskWireRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

// One question to Ask ClearList (ClearList V2 P5-1; API_CONTRACT §17; iOS ServicesAskSession.swift): consent, which records,
// what goes (shown before it goes), the answer's cards, and Approve, Edit, Dismiss and Undo. Held in memory only: closing the
// sheet forgets it, and no question or answer is stored or logged. It works for one account; after a switch it does nothing.

/** One of the records the person is asked to choose between. */
public data class AskOption(
    val id: String,
    val title: String,
    val kind: AskContext.Kind,
    val shared: Boolean,
    /** What tells it apart from another of the same name. */
    val detail: AskText? = null,
)

/** A proposal's card as the screen draws it. */
public data class AskCardState(
    val card: AskProposalCard,
    val words: AskProposalText,
    /** The list to open. */
    val listId: UUID? = null,
    val canUndo: Boolean = false,
    /** A reminder was set: the screen asks for notifications, then says how it went. */
    val asksNotifications: Boolean = false,
)

public sealed interface AskStage {
    public data object Starting : AskStage

    public data class Consent(
        val version: Int,
    ) : AskStage

    public data class Choosing(
        val why: AskContext.Ask,
        val options: List<AskOption>,
    ) : AskStage

    /** What will be sent. Nothing has gone. */
    public data class Preview(
        val plan: AskContext.Plan,
    ) : AskStage

    public data object Sending : AskStage

    public data class Answered(
        val reply: AskReply,
        val cards: List<AskCardState> = emptyList(),
        /** The titles of the records sent, by ref: what the answer's sources are called. */
        val titles: Map<String, String> = emptyMap(),
    ) : AskStage

    public data class Failed(
        val failure: AskFailure,
    ) : AskStage
}

public data class AskSessionState(
    val stage: AskStage = AskStage.Starting,
    val isWorking: Boolean = false,
)

public class AskSession(
    public val question: String,
    private var status: AskStatus,
    private val client: AskClient,
    private val actions: AskActions,
    private val ledger: AskAppliedLedger,
    private val onStatus: (AskStatus?) -> Unit = {},
) {
    private sealed interface Undo {
        data class Server(
            val token: String,
            val listId: UUID?,
        ) : Undo

        class Device(
            val run: suspend () -> AskText,
        ) : Undo
    }

    private val account = actions.accountScope
    private val mutable = MutableStateFlow(AskSessionState())
    public val state: StateFlow<AskSessionState> = mutable.asStateFlow()

    private var stage: AskStage
        get() = mutable.value.stage
        set(value) = mutable.update { it.copy(stage = value) }

    /** The question: kept for a retry, so it is answered and counted once. */
    public var commandId: UUID = UUID.randomUUID()
        private set
    private var pickedIds: List<String> = emptyList()
    private var sent: AskContext.Plan? = null
    private var requestId = ""
    private val undos = mutableMapOf<Int, Undo>()

    private val isMine: Boolean get() = actions.accountScope == account

    // Before anything is sent

    public suspend fun start() {
        if (stage != AskStage.Starting || !isMine) return
        if (status.consent) prepare() else stage = AskStage.Consent(status.consentVersion)
    }

    public suspend fun agree() {
        val consent = stage as? AskStage.Consent ?: return
        if (mutable.value.isWorking || !isMine) return
        mutable.update { it.copy(isWorking = true) }
        try {
            status = client.consent(consent.version)
            if (!isMine) return
            onStatus(status)
            if (status.consent) prepare() else stage = AskStage.Consent(status.consentVersion)
        } catch (e: AskFailure) {
            fail(e)
        } finally {
            mutable.update { it.copy(isWorking = false) }
        }
    }

    /** Chooses the records again, from the app as it is now. */
    private suspend fun prepare() {
        val input = actions.contextInput(actions.read(), question, pickedIds)
        stage =
            when (val outcome = AskContext.pick(input)) {
                is AskContext.Outcome.Send -> AskStage.Preview(outcome.plan)
                is AskContext.Outcome.Which -> {
                    val places =
                        if (outcome.options.isEmpty()) {
                            input.places.filter { it.parentId == null }
                        } else {
                            outcome.options.mapNotNull { id -> input.places.firstOrNull { it.id == id } }
                        }
                    val twice =
                        places
                            .groupBy { it.name.lowercase() }
                            .filterValues { it.size > 1 }
                            .keys
                    AskStage.Choosing(
                        outcome.ask,
                        places.map { place ->
                            AskOption(
                                place.id,
                                place.name,
                                place.kind,
                                place.shared,
                                AskText.of(AskWord.ITEMS, place.items.size).takeIf { place.name.lowercase() in twice },
                            )
                        },
                    )
                }
                is AskContext.Outcome.No -> AskStage.Failed(AskFailure.TooLarge)
            }
    }

    public suspend fun choose(id: String) {
        if (stage !is AskStage.Choosing || !isMine) return
        if (id !in pickedIds) pickedIds = pickedIds + id
        prepare()
    }

    // Sending

    private fun request(plan: AskContext.Plan) =
        AskClient.request(
            requestId = UUID.randomUUID(),
            commandId = commandId,
            command = question.trim(),
            records =
                plan.records.map { AskWireRecord(it.ref, it.type, it.id, it.revision, it.shared, it.title, it.lines) },
            day = TripTime.localDate(actions.clock.instant(), actions.deviceZone()),
            timeZone = actions.deviceZone().id,
            locale =
                actions.deviceLocale().let { locale ->
                    val language = locale.language.ifEmpty { "en" }
                    if (locale.country.isEmpty()) language else "$language-${locale.country}"
                },
        )

    /** The person's tap: sends exactly the plan on screen. Cancelling the coroutine stops it. */
    public suspend fun send() {
        val plan = (stage as? AskStage.Preview)?.plan ?: return
        if (!isMine) return
        stage = AskStage.Sending
        sent = plan
        try {
            val result = client.ask(request(plan), plan.picked)
            if (!isMine) return
            requestId = result.requestId
            undos.clear()
            val reply = AskReply.make(result)
            val records = actions.read()
            stage =
                AskStage.Answered(
                    reply,
                    (reply as? AskReply.Proposals)?.cards.orEmpty().map { cardState(it, records) },
                    plan.records.associate { it.ref to it.title },
                )
        } catch (e: CancellationException) {
            if (stage == AskStage.Sending) stage = AskStage.Preview(plan)
            throw e
        } catch (e: AskFailure) {
            if (!isMine) return
            if (e is AskFailure.ConsentRequired) askForConsentAgain() else fail(e)
        }
    }

    private suspend fun askForConsentAgain() {
        try {
            status = client.status()
            if (!isMine) return
            onStatus(status)
            if (AskConsent.offersAsk(status)) stage = AskStage.Consent(status.consentVersion) else fail(AskFailure.Unavailable)
        } catch (e: AskFailure) {
            fail(e)
        }
    }

    private fun fail(failure: AskFailure) {
        if (failure.hidesAsk) onStatus(null)
        stage = AskStage.Failed(failure)
    }

    /** Try Again keeps the question's id; one already answered takes a new one. Either way what goes is shown first. */
    public suspend fun retry() {
        val failure = (stage as? AskStage.Failed)?.failure ?: return
        if (failure.retry == AskFailure.Retry.NONE || !isMine) return
        if (failure.retry == AskFailure.Retry.NEW_QUESTION) commandId = UUID.randomUUID()
        if (status.consent) prepare() else stage = AskStage.Consent(status.consentVersion)
    }

    // Proposals

    private fun listId(
        proposal: AskProposal,
        records: AskRecords,
    ): UUID? {
        val target = proposal.target ?: return null
        return if (target.type == "item") records.item(target.id)?.second?.id else records.list(target.id)?.id
    }

    private fun cardState(
        card: AskProposalCard,
        records: AskRecords,
    ) = AskCardState(
        card,
        AskProposalText.make(card.proposal) { actions.subject(it, records) },
        listId(card.proposal, records),
    )

    private fun card(index: Int): AskCardState? = (stage as? AskStage.Answered)?.cards?.firstOrNull { it.card.index == index }

    private fun update(
        index: Int,
        change: (AskCardState) -> AskCardState,
    ) {
        mutable.update { current ->
            val answered = current.stage as? AskStage.Answered ?: return@update current
            current.copy(
                stage = answered.copy(cards = answered.cards.map { if (it.card.index == index) change(it) else it }),
            )
        }
    }

    private fun setState(
        index: Int,
        state: AskProposalState,
        note: AskText? = null,
    ) = update(index) { it.copy(card = it.card.copy(state = state, note = note), canUndo = index in undos) }

    private fun close(
        index: Int,
        message: AskText,
    ) = setState(index, AskProposalState.Closed(message))

    private fun closed(state: String): AskText = (AskStep.from(state) as AskStep.Closed).message

    public fun dismiss(index: Int) {
        if (card(index)?.card?.state != AskProposalState.Ready) return
        setState(index, AskProposalState.Dismissed)
    }

    /** Shows a proposal again as it stands now, with a new approval. */
    private suspend fun showAgain(
        index: Int,
        proposal: AskProposal,
        note: AskText,
    ) {
        try {
            val (revised, token) = client.revise(requestId, index, proposal, actions.deviceZone().id)
            if (!isMine) return
            val records = actions.read()
            update(index) {
                val card = it.card.copy(proposal = revised, token = token, state = AskProposalState.Ready, note = note)
                cardState(card, records)
            }
        } catch (e: AskFailure) {
            if (e.hidesAsk) onStatus(null)
            if (e == AskFailure.NotFound) close(index, closed("not_found")) else setState(index, AskProposalState.Ready, e.text)
        }
    }

    /** The person's edit, checked by the server before it can be approved. */
    public suspend fun revise(
        index: Int,
        fields: List<AskEditField>,
    ) {
        val card = card(index)?.card ?: return
        if (card.state != AskProposalState.Ready || !isMine) return
        setState(index, AskProposalState.Working)
        showAgain(index, AskProposalText.edited(card.proposal, fields), AskText(AskWord.EDITED))
    }

    /** §17.4 step 1: a record that lives on this device is compared with what was shown. */
    private suspend fun stale(proposal: AskProposal): Pair<Boolean, String?> {
        val target = proposal.target?.takeIf { !it.shared } ?: return false to null
        val now = actions.revision(target, actions.read())
        return (now != target.revision) to now
    }

    /** True when the record moved since it was shown, having dealt with it. */
    private suspend fun showedStale(
        index: Int,
        proposal: AskProposal,
    ): Boolean {
        val (moved, now) = stale(proposal)
        if (!moved) return false
        if (now == null) {
            close(index, closed("not_found"))
        } else {
            showAgain(index, proposal.withTargetRevision(now), AskText(AskWord.CHANGED_SHOWN))
        }
        return true
    }

    public suspend fun approve(index: Int) {
        val card = card(index)?.card ?: return
        val token = card.token ?: return
        if (card.state != AskProposalState.Ready || !isMine) return
        // Before anything waits, so a second tap finds the card busy.
        setState(index, AskProposalState.Working)
        val proposal = card.proposal
        if (showedStale(index, proposal)) return
        val listId = card(index)?.listId
        try {
            val approval = client.approve(requestId, index, proposal, token, actions.deviceZone().id)
            if (!isMine) return
            val step = AskStep.from(approval.state)
            when (step) {
                AskStep.Done -> {
                    approval.undo?.let { undos[index] = Undo.Server(it, listId) }
                    setState(index, AskProposalState.Done(AskText(AskWord.DONE)))
                }
                AskStep.Pending -> close(index, AskText(AskWord.PENDING_ADMIN))
                AskStep.Perform -> perform(index, proposal, approval.key)
                AskStep.Stale -> showAgain(index, proposal, AskText(AskWord.CHANGED_SHOWN))
                is AskStep.Closed -> close(index, step.message)
            }
            if (step.refetches && listId != null) refetch(listId)
        } catch (e: AskFailure) {
            if (e.hidesAsk) onStatus(null)
            // Nothing is known to have changed, and sending the same approval again carries it out once.
            if (e == AskFailure.ApprovalExpired) {
                showAgain(index, proposal, AskText(AskWord.APPROVAL_RAN_OUT))
            } else {
                setState(index, AskProposalState.Ready, e.text)
            }
        } catch (e: CancellationException) {
            setState(index, AskProposalState.Ready)
            throw e
        }
    }

    private suspend fun refetch(listId: UUID) {
        try {
            actions.engine.refetch(listId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The list catches up at its next pull.
        }
    }

    /** The server left it to the app (§17.4 `device`). */
    private suspend fun perform(
        index: Int,
        proposal: AskProposal,
        key: String,
    ) {
        if (ledger.contains(key)) return close(index, AskText(AskWord.ALREADY_DONE))
        // It may have changed while the server was asked.
        if (showedStale(index, proposal) || !isMine) return
        if (ledger.contains(key)) return close(index, AskText(AskWord.ALREADY_DONE))
        // On disk before the change: an app that dies in between loses the change, and never makes it twice.
        ledger.record(key)
        ledger.flush()
        when (val applied = actions.apply(proposal)) {
            is AskApplied.Closed -> {
                ledger.remove(key)
                close(index, applied.message)
            }
            is AskApplied.Done -> {
                applied.change.undo?.let { undos[index] = Undo.Device(it) }
                setState(index, AskProposalState.Done(applied.change.message))
                if (applied.change.needsNotifications) update(index) { it.copy(asksNotifications = true) }
            }
        }
    }

    /** What came of asking for notifications after a reminder was set. */
    public fun notificationsAnswered(
        index: Int,
        allowed: Boolean,
    ) {
        val done = card(index)?.card?.state as? AskProposalState.Done
        update(index) { it.copy(asksNotifications = false) }
        if (!allowed && done != null) {
            setState(index, AskProposalState.Done(AskText.of(AskWord.NOTIFICATIONS_OFF_AFTER, done.message)))
        }
    }

    public suspend fun undo(index: Int) {
        val card = card(index)?.card ?: return
        val done = card.state as? AskProposalState.Done ?: return
        val undo = undos[index] ?: return
        if (!isMine) return
        setState(index, AskProposalState.Working)
        when (undo) {
            is Undo.Device -> {
                undos.remove(index)
                close(index, undo.run())
            }
            is Undo.Server ->
                try {
                    val answer = client.undo(undo.token)
                    if (!isMine) return
                    undos.remove(index)
                    close(index, AskStep.undone(answer.state, answer.kept))
                    undo.listId?.let { refetch(it) }
                } catch (e: AskFailure) {
                    if (e == AskFailure.UndoExpired) {
                        undos.remove(index)
                        close(index, e.text)
                    } else {
                        setState(index, done, e.text)
                    }
                } catch (e: CancellationException) {
                    setState(index, done)
                    throw e
                }
        }
    }
}
