package com.mwbm.clearlist.core.data.ask

import com.mwbm.clearlist.core.featureslogic.AskConsent
import com.mwbm.clearlist.core.featureslogic.AskContext
import com.mwbm.clearlist.core.featureslogic.AskEditField
import com.mwbm.clearlist.core.featureslogic.AskFollowUp
import com.mwbm.clearlist.core.featureslogic.AskProposalCard
import com.mwbm.clearlist.core.featureslogic.AskProposalState
import com.mwbm.clearlist.core.featureslogic.AskProposalText
import com.mwbm.clearlist.core.featureslogic.AskReply
import com.mwbm.clearlist.core.featureslogic.AskStep
import com.mwbm.clearlist.core.featureslogic.AskSuggestions
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskTopic
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.DinnerDraft
import com.mwbm.clearlist.core.featureslogic.DinnerPlan
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.ProjectEdits
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.text
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.AskProposal
import com.mwbm.clearlist.core.network.AskStatus
import com.mwbm.clearlist.core.network.AskWireRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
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

    /** The field, before anything is prepared. */
    public data object Composing : AskStage

    /** Carried out on this device (a booking into a trip): no model. */
    public data class Local(
        val card: AskCommandCard,
    ) : AskStage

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

/** What an answer's card opens for review. Nothing is saved until the person saves it there. */
public data class AskReview(
    val index: Int,
    /** The approval's key, recorded when it is saved. */
    val key: String,
    val kind: Kind,
) {
    public sealed interface Kind {
        public data class Recipe(
            val document: RecipeDocument,
        ) : Kind

        public data class Meal(
            val title: String,
            val day: String,
            val slot: MealShopping.Slot,
            val recipeId: UUID?,
        ) : Kind

        public data class Dinner(
            val draft: DinnerDraft,
            /** The dinner party it goes into; null makes one. */
            val projectId: UUID?,
        ) : Kind
    }
}

public data class AskSessionState(
    val stage: AskStage = AskStage.Starting,
    val isWorking: Boolean = false,
    val question: String = "",
    /** What is in the field. */
    val draft: String = "",
    /** The record this was opened on, to show and to drop. */
    val scopeName: String? = null,
    val suggestions: List<String> = emptyList(),
    /** The question a follow-up follows. */
    val earlier: String? = null,
    val followedUp: Boolean = false,
    /** The question doesn't look like anything ClearList can help with. It can still be sent. */
    val isOffTopic: Boolean = false,
    val review: AskReview? = null,
) {
    /** One follow-up on an answer. A proposal's card keeps its Undo, so it has none. */
    val canFollowUp: Boolean
        get() = !followedUp && stage is AskStage.Answered && stage.reply !is AskReply.Proposals
}

public class AskSession(
    question: String,
    private var status: AskStatus,
    private val client: AskClient,
    private val actions: AskActions,
    private val ledger: AskAppliedLedger,
    /** Records already chosen: the list or project this was opened on. */
    pickedIds: List<String> = emptyList(),
    /** Opens the field with the words in it; nothing is prepared until the person says. */
    private var composes: Boolean = false,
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
    private val mutable =
        MutableStateFlow(AskSessionState(question = if (composes) "" else question, draft = if (composes) question else ""))
    public val state: StateFlow<AskSessionState> = mutable.asStateFlow()

    public var question: String = question
        private set

    /** What is sent: the question, with the one before it for a follow-up. */
    private var command = ""

    private var stage: AskStage
        get() = mutable.value.stage
        set(value) = mutable.update { it.copy(stage = value) }

    /** The question: kept for a retry, so it is answered and counted once. */
    public var commandId: UUID = UUID.randomUUID()
        private set
    private var pickedIds: List<String> = pickedIds
    private var sent: AskContext.Plan? = null
    private var requestId = ""
    private val undos = mutableMapOf<Int, Undo>()

    private val isMine: Boolean get() = actions.accountScope == account

    // Before anything is sent

    public suspend fun start() {
        if (stage != AskStage.Starting || !isMine) return
        if (status.consent) begin() else stage = AskStage.Consent(status.consentVersion)
    }

    private suspend fun begin() {
        if (!composes) return prepare()
        showScope(actions.read())
        stage = AskStage.Composing
    }

    // The field

    private fun showScope(records: AskRecords) {
        val list = records.list(pickedIds.firstOrNull())
        val screen =
            when {
                list == null -> AskSuggestions.Screen.HOME
                !list.isProject ->
                    if (list.listType == ListType.GROCERY) AskSuggestions.Screen.GROCERY_LIST else AskSuggestions.Screen.LIST
                list.projectKind == ProjectType.DINNER_PARTY -> AskSuggestions.Screen.DINNER_PARTY
                list.projectKind == ProjectType.MEAL_PLAN -> AskSuggestions.Screen.MEAL_PLAN
                else -> AskSuggestions.Screen.PROJECT
            }
        mutable.update { it.copy(scopeName = list?.name, suggestions = AskSuggestions.forScreen(screen)) }
    }

    public suspend fun dropScope() {
        if (stage != AskStage.Composing) return
        pickedIds = emptyList()
        showScope(actions.read())
    }

    public fun setDraft(text: String) {
        mutable.update { it.copy(draft = text) }
    }

    /** The field's words. Nothing is sent: what would go is shown next. */
    public suspend fun submit() {
        val text = mutable.value.draft.trim()
        if (stage != AskStage.Composing || text.isEmpty() || !isMine) return
        // Before anything waits, so a second tap finds nothing to do.
        stage = AskStage.Starting
        question = text
        composes = false
        mutable.update { it.copy(question = text, draft = "") }
        val card = actions.bookingMove(actions.read(), text)
        if (card != null) stage = AskStage.Local(card) else prepare()
    }

    /** A tap on a booking's card. */
    public suspend fun press(press: AskCommandCard.Press) {
        val card = (stage as? AskStage.Local)?.card ?: return
        if (!isMine) return
        when (press) {
            is AskCommandCard.Press.MoveBooking -> {
                // Taken off first, so a second tap finds no button.
                stage = AskStage.Local(card.copy(buttons = emptyList()))
                val result = AskCommands(actions).applied(actions.moveBooking(press.itemId, press.tripId))
                if (result is AskCommands.Result.Card) stage = AskStage.Local(result.card)
            }
            AskCommandCard.Press.Undo -> {
                val undo = card.undo ?: return
                stage = AskStage.Local(card.copy(undo = null, buttons = emptyList()))
                stage = AskStage.Local(AskCommandCard(undo()))
            }
            else -> Unit
        }
    }

    // Follow-up

    /** The same records stay chosen, and what goes is shown again before it goes. */
    public suspend fun followUp() {
        val text = mutable.value.draft.trim()
        val plan = sent ?: return
        if (!mutable.value.canFollowUp || text.isEmpty() || !isMine) return
        val earlier = question
        question = text
        commandId = UUID.randomUUID()
        pickedIds = plan.records.filter { it.type in PLACE_TYPES }.map { it.id }
        stage = AskStage.Starting
        mutable.update { it.copy(question = text, draft = "", earlier = earlier, followedUp = true) }
        if (status.consent) prepare() else stage = AskStage.Consent(status.consentVersion)
    }

    /** What the person saved in the screen a card opened. */
    public fun reviewSaved(
        review: AskReview,
        message: AskText,
        listId: UUID?,
    ) {
        ledger.record(review.key)
        update(review.index) {
            it.copy(card = it.card.copy(state = AskProposalState.Done(message), note = null), listId = listId, canUndo = false)
        }
        closeReview()
    }

    public fun closeReview() {
        mutable.update { it.copy(review = null) }
    }

    public suspend fun agree() {
        val consent = stage as? AskStage.Consent ?: return
        if (mutable.value.isWorking || !isMine) return
        mutable.update { it.copy(isWorking = true) }
        try {
            status = client.consent(consent.version)
            if (!isMine) return
            onStatus(status)
            if (status.consent) begin() else stage = AskStage.Consent(status.consentVersion)
        } catch (e: AskFailure) {
            fail(e)
        } finally {
            mutable.update { it.copy(isWorking = false) }
        }
    }

    /** Chooses the records again, from the app as it is now. */
    private suspend fun prepare() {
        var earlier = mutable.value.earlier
        val both = earlier?.let { AskFollowUp.command(it, question) }
        command = both?.text ?: question.trim()
        if (both?.includesEarlier == false) earlier = null
        val input = actions.contextInput(actions.read(), command, pickedIds, actions.privateIds(), actions.locksKnown())
        val offTopic =
            earlier == null &&
                AskTopic.isClearlyOff(question, input.places.flatMap { place -> listOf(place.name) + place.items.map { it.name } })
        mutable.update { it.copy(earlier = earlier, isOffTopic = offTopic) }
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
            command = command,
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
        reviewKind(proposal)?.let { kind ->
            // Nothing is saved yet: the card stays until the person saves it in the screen that opens.
            setState(index, AskProposalState.Ready)
            mutable.update { it.copy(review = AskReview(index, key, kind)) }
            return
        }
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

    private suspend fun reviewKind(proposal: AskProposal): AskReview.Kind? =
        when (proposal.action) {
            "recipe.propose" ->
                RecipeDocument
                    .from(
                        RecipeDocument.Plain(
                            title = proposal.text("title").orEmpty(),
                            ingredients = proposal.lines("ingredients"),
                            instructions = proposal.lines("steps"),
                        ),
                    )?.let(AskReview.Kind::Recipe)
            "meal_plan.propose" ->
                AskReview.Kind.Meal(
                    proposal.text("title").orEmpty(),
                    proposal.text("day").orEmpty(),
                    MealShopping.Slot.entries.firstOrNull { it.id == proposal.text("meal") } ?: MealShopping.Slot.DINNER,
                    proposal.ref("recipe")?.let { runCatching { UUID.fromString(it.id) }.getOrNull() },
                )
            "dinner.propose" -> dinner(proposal)
            else -> null
        }

    private suspend fun dinner(proposal: AskProposal): AskReview.Kind {
        val records = actions.read()
        // Opened on a dinner party, the suggestion goes into that one.
        val project =
            pickedIds.mapNotNull { records.list(it) }.firstOrNull { it.isProject && it.projectKind == ProjectType.DINNER_PARTY }
        val currency = project?.projectBudgetCurrency ?: actions.currencyCode
        val draft =
            DinnerPlan.read(
                title = proposal.text("title").orEmpty(),
                day = proposal.text("day"),
                time = proposal.text("time"),
                guests = proposal.text("guests"),
                // The server sends the person's own digits, so they are read with a point.
                budgetMinor = proposal.text("budget")?.let { ProjectEdits.budgetMinor(it, currency, Locale.US) },
                currency = currency,
                menu = proposal.lines("menu"),
                shopping = proposal.lines("shopping"),
                preparation = proposal.lines("preparation"),
            )
        return AskReview.Kind.Dinner(draft, project?.id)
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

    private companion object {
        val PLACE_TYPES = setOf("list", "group", "project", "trip", "recipe")
    }
}
