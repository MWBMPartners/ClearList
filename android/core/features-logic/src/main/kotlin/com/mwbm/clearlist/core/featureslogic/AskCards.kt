package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.network.AskBound
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.AskProposal
import com.mwbm.clearlist.core.network.AskResult
import com.mwbm.clearlist.core.network.AskStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

// Ask ClearList's rules with no screen (ClearList V2 P5-1; iOS UtilitiesAskCards.swift): whether typed words are added,
// carried out or asked; which cards an answer makes; what a proposal would change, and which of its fields can be edited; and
// what each server state means. Pure.

// Where typed words go

public object AskRouting {
    public sealed interface Route {
        /** An item for the list in the box, as quick add does. */
        public data object Add : Route

        /** Ask ClearList. */
        public data object Ask : Route

        /** [NativeCommand] understood. */
        public data class Command(
            val outcome: NativeCommand.Outcome,
        ) : Route
    }

    /** Words that start a question or a request. "Make sauce" and "plan B" stay items: three words or more. */
    private val openers =
        setOf(
            "what",
            "whats",
            "what's",
            "when",
            "where",
            "who",
            "how",
            "why",
            "which",
            "is",
            "are",
            "am",
            "do",
            "does",
            "did",
            "can",
            "could",
            "should",
            "would",
            "will",
            "suggest",
            "plan",
            "draft",
            "make",
            "create",
            "write",
            "help",
            "give",
            "tell",
            "remind",
            "move",
            "schedule",
        )

    public fun wantsAsk(text: String): Boolean {
        val words = text.lowercase().split(' ').filter { it.isNotEmpty() }
        val first = words.firstOrNull() ?: return false
        if (text.trim().endsWith("?")) return words.size > 1
        return words.size > 2 && first in openers
    }

    /** Nothing else understood it, so it may be about the person's receipts ([ReceiptSearch]). */
    public fun mayBeReceipts(outcome: NativeCommand.Outcome): Boolean =
        outcome is NativeCommand.Outcome.NotUnderstood &&
            outcome.reason !in
            listOf(NativeCommand.Reason.ALREADY_SO, NativeCommand.Reason.EMPTY, NativeCommand.Reason.TOO_LONG)

    /** With no Ask, whatever isn't understood is added, so quick add works as it always did. */
    public fun route(
        text: String,
        outcome: NativeCommand.Outcome,
        askAvailable: Boolean,
    ): Route =
        when {
            outcome !is NativeCommand.Outcome.NotUnderstood -> Route.Command(outcome)
            outcome.reason == NativeCommand.Reason.ALREADY_SO -> Route.Command(outcome)
            outcome.reason != NativeCommand.Reason.EMPTY && askAvailable && wantsAsk(text) -> Route.Ask
            else -> Route.Add
        }
}

// Consent

public object AskConsent {
    /** The `consent_version` whose wording this build has (`ask_consent_message`). */
    public const val VERSION: Int = 1

    /** Off until the server says available, and for a wording this build doesn't have. */
    public fun offersAsk(status: AskStatus?): Boolean = status?.available == true && status.consentVersion == VERSION
}

// The cards an answer makes

/** What one proposal's card is doing. */
public sealed interface AskProposalState {
    public data object Ready : AskProposalState

    public data object Working : AskProposalState

    /** Carried out; Undo is offered while there is one. */
    public data class Done(
        val message: AskText,
    ) : AskProposalState

    /** Over: nothing more to do with it here. */
    public data class Closed(
        val message: AskText,
    ) : AskProposalState

    public data object Dismissed : AskProposalState
}

public data class AskProposalCard(
    val index: Int,
    val proposal: AskProposal,
    val token: String?,
    val state: AskProposalState = AskProposalState.Ready,
    /** Why it is shown again. */
    val note: AskText? = null,
)

public sealed interface AskReply {
    public val result: AskResult

    public data class Answer(
        override val result: AskResult,
    ) : AskReply

    public data class Clarification(
        override val result: AskResult,
    ) : AskReply

    public data class Proposals(
        override val result: AskResult,
        val cards: List<AskProposalCard>,
    ) : AskReply

    public data class NotEnough(
        override val result: AskResult,
    ) : AskReply

    public companion object {
        public fun make(result: AskResult): AskReply =
            when (result.kind) {
                "answer", "draft" -> Answer(result)
                "clarification" -> Clarification(result)
                "action_proposals" ->
                    if (result.proposals.isEmpty()) {
                        NotEnough(result)
                    } else {
                        Proposals(
                            result,
                            result.proposals.mapIndexed { index, proposal ->
                                AskProposalCard(index, proposal, result.approvals.getOrNull(index))
                            },
                        )
                    }
                // The server sends "abstain"; the contract calls it "insufficient_evidence". An unknown kind is read as this too.
                else -> NotEnough(result)
            }
    }
}

// What the server said (§17.4, §17.5)

public sealed interface AskStep {
    /** The server carried it out. */
    public data object Done : AskStep

    /** The app has to do it. */
    public data object Perform : AskStep

    /** Sent, and waiting for an admin. */
    public data object Pending : AskStep

    /** Changed since it was shown: show it again. */
    public data object Stale : AskStep

    public data class Closed(
        val message: AskText,
    ) : AskStep

    /** Whether a shared list has to be fetched again: the server wrote it, and Realtime drops the person's own echo. */
    public val refetches: Boolean get() = this == Done || this == Pending

    public companion object {
        public fun from(state: String): AskStep =
            when (state) {
                "done" -> Done
                "device" -> Perform
                "pending" -> Pending
                "changed" -> Stale
                "already" -> closed(AskWord.ALREADY_SO_APPROVAL)
                "not_found" -> closed(AskWord.NOT_FOUND)
                "read_only" -> closed(AskWord.READ_ONLY)
                "refused" -> closed(AskWord.REFUSED)
                "dates" -> closed(AskWord.DATES)
                "needs_app" -> closed(AskWord.NEEDS_APP)
                else -> closed(AskWord.NOT_APPLIED)
            }

        private fun closed(word: AskWord) = Closed(AskText(word))

        public fun undone(
            state: String,
            kept: Int,
        ): AskText =
            when (state) {
                "undone" -> AskText(AskWord.UNDONE)
                "partly" -> AskText.of(AskWord.PARTLY_UNDONE_SERVER, kept)
                "changed" -> AskText(AskWord.CHANGED_SINCE)
                "refused" -> AskText(AskWord.UNDO_REFUSED)
                else -> AskText(AskWord.GONE)
            }
    }
}

public val AskFailure.text: AskText
    get() =
        when (this) {
            AskFailure.Unreachable -> AskText(AskWord.FAIL_UNREACHABLE)
            AskFailure.SignedOut -> AskText(AskWord.FAIL_SIGNED_OUT)
            AskFailure.Unavailable -> AskText(AskWord.FAIL_UNAVAILABLE)
            is AskFailure.ConsentRequired -> AskText(AskWord.FAIL_CONSENT)
            AskFailure.AccountUnavailable -> AskText(AskWord.FAIL_ACCOUNT)
            AskFailure.NotFound -> AskText(AskWord.FAIL_NOT_FOUND)
            AskFailure.ApprovalExpired -> AskText(AskWord.FAIL_APPROVAL_EXPIRED)
            AskFailure.UndoExpired -> AskText(AskWord.FAIL_UNDO_EXPIRED)
            AskFailure.InProgress -> AskText(AskWord.FAIL_IN_PROGRESS)
            AskFailure.AlreadyAnswered -> AskText(AskWord.FAIL_ALREADY_ANSWERED)
            AskFailure.TooLarge -> AskText(AskWord.FAIL_TOO_LARGE)
            AskFailure.ListNotPicked -> AskText(AskWord.FAIL_LIST_NOT_PICKED)
            AskFailure.CannotSend -> AskText(AskWord.FAIL_CANNOT_SEND)
            AskFailure.NoAnswer -> AskText(AskWord.FAIL_NO_ANSWER)
            AskFailure.LimitReached -> AskText(AskWord.FAIL_LIMIT)
            is AskFailure.RateLimited ->
                seconds?.let { AskText.of(AskWord.FAIL_RATE_SECONDS, it) } ?: AskText(AskWord.FAIL_RATE_MOMENT)
            AskFailure.Paused -> AskText(AskWord.FAIL_PAUSED)
            AskFailure.TryAgain -> AskText(AskWord.FAIL_TRY_AGAIN)
            AskFailure.Rejected -> AskText(AskWord.FAIL_REJECTED)
        }

// What a proposal would change

public data class AskEditField(
    val id: String,
    val label: AskWord,
    val kind: Kind,
    val value: String,
) {
    public enum class Kind { TEXT, LINES, DAY, TIME, DONE_CHOICE }
}

/** A proposal in words. */
public data class AskProposalText(
    val title: AskText,
    val lines: List<AskText> = emptyList(),
    /** The button that approves it. */
    val approve: AskText = AskText(AskWord.APPROVE),
    /** Set when this app has nowhere to put it: it can't be approved here. */
    val unsupported: AskText? = null,
    /** Set when other people will see the change. */
    val sharedNotice: AskText? = null,
) {
    /** What the app knows about a record a proposal names. */
    public data class Subject(
        val name: String,
        /** What it holds now, by the field a proposal would change. */
        val current: Map<String, AskText> = emptyMap(),
        /** An item's list, named on the card: two lists can hold the same words. */
        val list: String? = null,
    )

    public companion object {
        public fun make(
            proposal: AskProposal,
            subject: (AskBound) -> Subject?,
        ): AskProposalText {
            val words = describe(proposal, subject)
            val shared = proposal.risk == "shared" || proposal.target?.shared == true
            return if (proposal.needsApproval && words.unsupported == null && shared) {
                words.copy(sharedNotice = AskText(AskWord.SHARED_NOTICE))
            } else {
                words
            }
        }

        private fun text(
            word: AskWord,
            vararg args: Any,
        ) = AskText(word, args.toList())

        private fun describe(
            proposal: AskProposal,
            subject: (AskBound) -> Subject?,
        ): AskProposalText {
            val target = proposal.target?.let(subject)
            val name: Any = target?.name ?: text(AskWord.MISSING_THING)

            fun bullets(lines: List<String>) = lines.map { text(AskWord.BULLET, it) }

            fun now(key: String) = listOfNotNull(target?.current?.get(key)?.let { text(AskWord.NOW, it) })
            val onList = listOfNotNull(target?.list?.let { text(AskWord.ON_LIST, it) })
            val title = proposal.text("title").orEmpty()
            val day = proposal.text("day").orEmpty()
            return when (proposal.action) {
                "summary.read" -> AskProposalText(text(AskWord.LOOK_AT, name), approve = text(AskWord.OPEN))
                "list.create" ->
                    AskProposalText(text(AskWord.NEW_LIST, title), bullets(proposal.lines("items")), text(AskWord.CREATE_LIST))
                "project.create" ->
                    AskProposalText(
                        text(AskWord.NEW_PROJECT, title),
                        proposal.text("note")?.let { listOf(AskText.plain(it), text(AskWord.NO_NOTE)) }.orEmpty(),
                        text(AskWord.CREATE_PROJECT),
                    )
                "item.add" -> {
                    val items = proposal.lines("items")
                    AskProposalText(text(AskWord.ADD_COUNT_TO, items.size, name), bullets(items), text(AskWord.ADD))
                }
                "item.mark" -> {
                    val done = proposal.text("state") == "done"
                    AskProposalText(
                        text(if (done) AskWord.TICK_OFF_QUOTED else AskWord.UNTICK_QUOTED, name),
                        onList + now("state"),
                        text(if (done) AskWord.TICK_OFF else AskWord.UNTICK),
                    )
                }
                "reminder.propose" -> {
                    val on =
                        proposal.text("time")?.let { text(AskWord.ON_DAY_AT, AskDay(day), AskTime(it)) }
                            ?: text(AskWord.ON_DAY, AskDay(day))
                    AskProposalText(
                        text(AskWord.REMINDER_FOR, name),
                        onList + listOfNotNull(title.ifEmpty { null }?.let(AskText::plain), on) + now("reminder"),
                        text(AskWord.SET_REMINDER),
                    )
                }
                "trip.change" -> {
                    val field = proposal.text("field").orEmpty()
                    val value = proposal.text("value").orEmpty()
                    val isDay = field == "start_day" || field == "end_day"
                    val heading =
                        when (field) {
                            "title" -> text(AskWord.CHANGE_NAME, name)
                            "destination" -> text(AskWord.CHANGE_PLACE, name)
                            "start_day" -> text(AskWord.CHANGE_FIRST_DAY, name)
                            "end_day" -> text(AskWord.CHANGE_LAST_DAY, name)
                            "note" -> text(AskWord.CHANGE_NOTE, name)
                            else -> text(AskWord.CHANGE_OTHER, field, name)
                        }
                    AskProposalText(
                        heading,
                        now(field) + text(AskWord.NEW_VALUE, if (isDay) AskDay(value) else value),
                        text(AskWord.CHANGE),
                        unsupported = text(AskWord.TRIP_NO_NOTE).takeIf { field == "note" },
                    )
                }
                "recipe.propose" ->
                    AskProposalText(
                        text(AskWord.RECIPE, title),
                        bullets(proposal.lines("ingredients")) +
                            proposal.lines("steps").mapIndexed { index, step -> text(AskWord.NUMBERED, index + 1, step) },
                        text(AskWord.REVIEW_RECIPE),
                    )
                "meal_plan.propose" -> {
                    val recipe = proposal.ref("recipe")?.let(subject)?.let { text(AskWord.RECIPE_NAMED, it.name) }
                    val meal = proposal.text("meal").orEmpty().replaceFirstChar { it.uppercaseChar() }
                    AskProposalText(
                        text(AskWord.MEAL, title),
                        listOfNotNull(text(AskWord.MEAL_ON, meal, AskDay(day)), recipe),
                        text(AskWord.REVIEW_MEAL),
                    )
                }
                "dinner.propose" -> {
                    val lines = mutableListOf<AskText>()
                    proposal.text("day")?.let { on ->
                        lines +=
                            proposal.text("time")?.let { text(AskWord.DINNER_ON_AT, AskDay(on), AskTime(it)) }
                                ?: text(AskWord.DINNER_ON, AskDay(on))
                    }
                    proposal.text("guests")?.let { lines += text(AskWord.DINNER_FOR, it) }
                    proposal.text("budget")?.let { lines += text(AskWord.DINNER_BUDGET, it) }
                    val sections =
                        listOf(
                            AskWord.DINNER_MENU to "menu",
                            AskWord.DINNER_SHOPPING to "shopping",
                            AskWord.DINNER_PREPARATION to "preparation",
                        )
                    for ((label, key) in sections) {
                        if (proposal.lines(key).isEmpty()) continue
                        lines += text(label)
                        lines += bullets(proposal.lines(key))
                    }
                    AskProposalText(text(AskWord.DINNER, title), lines, text(AskWord.REVIEW_PROJECT))
                }
                "assignment.propose" -> {
                    val person: Any = proposal.ref("assignee")?.let(subject)?.name ?: text(AskWord.SOMEONE)
                    AskProposalText(text(AskWord.GIVE_TO, name, person), onList + now("assignee"), text(AskWord.ASSIGN))
                }
                "filing.propose" -> AskProposalText(text(AskWord.FILE, name), unsupported = text(AskWord.FILING_UNSUPPORTED))
                else -> AskProposalText(text(AskWord.UNKNOWN_CHANGE), unsupported = text(AskWord.UPDATE_APP))
            }
        }

        /** The fields a person can change before approving. A record a proposal names can't be swapped here. */
        public fun fields(proposal: AskProposal): List<AskEditField> {
            fun field(
                key: String,
                label: AskWord,
                kind: AskEditField.Kind = AskEditField.Kind.TEXT,
            ) = AskEditField(
                key,
                label,
                kind,
                if (kind == AskEditField.Kind.LINES) proposal.lines(key).joinToString("\n") else proposal.text(key).orEmpty(),
            )
            return when (proposal.action) {
                "list.create" ->
                    listOf(field("title", AskWord.FIELD_NAME), field("items", AskWord.FIELD_ITEMS, AskEditField.Kind.LINES))
                "project.create" -> listOf(field("title", AskWord.FIELD_NAME))
                "item.add" -> listOf(field("items", AskWord.FIELD_ITEMS, AskEditField.Kind.LINES))
                "item.mark" -> listOf(field("state", AskWord.FIELD_SET_TO, AskEditField.Kind.DONE_CHOICE))
                "reminder.propose" ->
                    listOf(
                        field("title", AskWord.FIELD_TITLE),
                        field("day", AskWord.FIELD_DAY, AskEditField.Kind.DAY),
                        field("time", AskWord.FIELD_TIME, AskEditField.Kind.TIME),
                    )
                "trip.change" ->
                    if (proposal.text("field") == "start_day" || proposal.text("field") == "end_day") {
                        listOf(field("value", AskWord.FIELD_DAY, AskEditField.Kind.DAY))
                    } else {
                        listOf(field("value", AskWord.FIELD_NEW_VALUE))
                    }
                else -> emptyList()
            }
        }

        /** [proposal] with the edited fields. The server checks them again (`revise`). */
        public fun edited(
            proposal: AskProposal,
            fields: List<AskEditField>,
        ): AskProposal =
            proposal.withParams(
                fields.associate { field ->
                    val value = field.value.trim()
                    val json: JsonElement =
                        if (field.kind == AskEditField.Kind.LINES) {
                            JsonArray(
                                value
                                    .split('\n')
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .map(::JsonPrimitive),
                            )
                        } else if (value.isEmpty()) {
                            JsonNull
                        } else {
                            JsonPrimitive(value)
                        }
                    field.id to json
                },
            )
    }
}

// Revisions of what lives on this device

public object AskRevision {
    /** A digest of what a proposal could be overwriting. */
    public fun make(parts: List<String>): String {
        val text = parts.joinToString("\u001F") { it.replace('\u001F', ' ') }
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return "d" + digest.take(12).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
