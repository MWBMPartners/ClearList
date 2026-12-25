package com.mwbm.clearlist.core.data.ask

import com.mwbm.clearlist.core.featureslogic.AskDay
import com.mwbm.clearlist.core.featureslogic.AskMoment
import com.mwbm.clearlist.core.featureslogic.AskNames
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskTime
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.HomeFacts
import com.mwbm.clearlist.core.featureslogic.NativeCommand
import com.mwbm.clearlist.core.featureslogic.RecipeMath
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

// What Home shows for a sentence `NativeCommand` understood (ClearList V2 P5-1; iOS ServicesAskCommands.swift): a change shows
// what it did, with Undo; a change the engine only proposes waits for one tap; two readings are choices; a refusal says who can
// do it and opens that screen. All on this device: no network, no model.

public data class AskCommandCard(
    val title: AskText,
    val rows: List<Row> = emptyList(),
    val buttons: List<Button> = emptyList(),
    val undo: (suspend () -> AskText)? = null,
    val needsNotifications: Boolean = false,
    /** What was typed, for "Add as Item". */
    val text: String = "",
) {
    public sealed interface Press {
        public data object Undo : Press

        public data class Open(
            val listId: UUID,
        ) : Press

        /** A proposal accepted, or one reading picked. */
        public data class Run(
            val outcome: NativeCommand.Outcome,
        ) : Press

        /** The typed words as an item after all. */
        public data object AddAsItem : Press

        /** The other reading of an "and": take this one back and add that. */
        public data class Instead(
            val items: List<NativeCommand.NewItem>,
            val listId: UUID,
        ) : Press

        public data class Share(
            val listId: UUID,
        ) : Press

        public data class Balances(
            val listId: UUID,
        ) : Press

        public data object Lists : Press

        public data object Groups : Press

        public data object Dismiss : Press

        /** Receipts, searched for these words, or one of them ([AskReceipts]). */
        public data class Receipts(
            val search: String = "",
            val receiptId: UUID? = null,
        ) : Press

        /** A booking into a trip, tapped ([AskActions.moveBooking]). */
        public data class MoveBooking(
            val itemId: String,
            val tripId: String,
        ) : Press
    }

    public data class Button(
        val title: AskText,
        val press: Press,
        val prominent: Boolean = false,
    )

    public data class Row(
        val text: AskText,
        val listId: UUID? = null,
        /** An amount, at the other end of the line. */
        val amount: String? = null,
        val receiptId: UUID? = null,
    )
}

public class AskCommands(
    private val actions: AskActions,
) {
    public sealed interface Result {
        public data class Card(
            val card: AskCommandCard,
        ) : Result

        /** Only what is seen changes, and Back undoes it: it just happens. */
        public data class Open(
            val listId: UUID,
        ) : Result
    }

    /** [boxListId]: the list the box shows. [chosen]: the person tapped this, so it is done rather than proposed. */
    public suspend fun result(
        outcome: NativeCommand.Outcome,
        boxListId: UUID?,
        chosen: Boolean = false,
    ): Result {
        val records = actions.read()
        val gone = note(text(AskWord.GONE))
        return when (outcome) {
            is NativeCommand.Outcome.Add -> {
                val list = records.list(outcome.listId) ?: return gone
                // Into the list the box shows, as quick add; another list was only said, so it is offered first.
                if (!chosen && !outcome.now && list.id != boxListId) {
                    return note(
                        text(AskWord.ADD_QUESTION, AskNames(outcome.items.map { it.name }), list.name),
                        buttons = listOf(button(text(AskWord.ADD), AskCommandCard.Press.Run(outcome), prominent = true)),
                    )
                }
                val result = applied(actions.add(outcome.items, list, typed = true))
                val other = outcome.other
                if (other != null && result is Result.Card && result.card.undo != null) {
                    val instead =
                        button(
                            text(AskWord.ADD_INSTEAD, AskNames(other.map { it.name }, quoted = true)),
                            AskCommandCard.Press.Instead(other, list.id),
                        )
                    Result.Card(result.card.copy(buttons = result.card.buttons + instead))
                } else {
                    result
                }
            }

            is NativeCommand.Outcome.Open -> records.list(outcome.id)?.let { Result.Open(it.id) } ?: recipe(outcome.id, records) ?: gone

            is NativeCommand.Outcome.Show -> {
                val list = records.list(outcome.id) ?: return recipe(outcome.id, records) ?: gone
                val open = records.items(list).filter { !it.isChecked && !it.isCrossedOut }
                var rows = open.take(ROW_LIMIT).map { AskCommandCard.Row(AskText.plain(it.name), list.id) }
                if (open.size > rows.size) rows = rows + AskCommandCard.Row(text(AskWord.AND_MORE, open.size - rows.size), list.id)
                note(
                    text(if (open.isEmpty()) AskWord.NOTHING_LEFT else AskWord.LEFT_ON, list.name),
                    rows,
                    listOf(button(text(AskWord.OPEN), AskCommandCard.Press.Open(list.id))),
                )
            }

            is NativeCommand.Outcome.Due -> due(outcome, records)

            is NativeCommand.Outcome.SetDate -> {
                val (item, list) = records.item(outcome.itemId) ?: return gone
                if (chosen) return applied(actions.remind(outcome.itemId, outcome.day, outcome.time))
                val day = AskDay(outcome.day, long = true)
                val time = outcome.time
                val on: Any = if (time == null) day else text(AskWord.DAY_AT, day, AskTime(time))
                val isDue = outcome.kind == NativeCommand.DateKind.DUE
                val rows = listOfNotNull(item.dueDate?.let { AskCommandCard.Row(text(AskWord.NOW_DUE, AskMoment(it))) })
                note(
                    text(if (isDue) AskWord.MAKE_DUE else AskWord.REMIND_ABOUT, item.name, on),
                    rows + AskCommandCard.Row(text(AskWord.ON_LIST, list.name), list.id),
                    listOf(
                        button(
                            text(if (isDue) AskWord.SET_DUE_DATE else AskWord.SET_REMINDER_BUTTON),
                            AskCommandCard.Press.Run(outcome),
                            prominent = true,
                        ),
                    ),
                )
            }

            is NativeCommand.Outcome.Tick -> {
                val (item, list) = records.item(outcome.itemId) ?: return gone
                if (chosen) return applied(actions.mark(outcome.itemId, outcome.done))
                note(
                    text(if (outcome.done) AskWord.TICK_OFF_ON else AskWord.UNTICK_ON, item.name, list.name),
                    buttons =
                        listOf(
                            button(
                                text(if (outcome.done) AskWord.TICK_OFF else AskWord.UNTICK),
                                AskCommandCard.Press.Run(outcome),
                                prominent = true,
                            ),
                        ),
                )
            }

            is NativeCommand.Outcome.ScaleRecipe -> {
                val recipe = records.recipes.firstOrNull { AskActions.id(it.id) == outcome.id } ?: return gone
                val rows = recipe.ingredients.map { line -> AskCommandCard.Row(AskText.plain(scaled(line, outcome))) }
                note(text(AskWord.RECIPE_FOR, recipe.name, outcome.to, outcome.from), rows)
            }

            is NativeCommand.Outcome.ScaleLine ->
                note(
                    AskText.plain(
                        listOf(outcome.amount, outcome.unit.orEmpty(), outcome.name).filter { it.isNotEmpty() }.joinToString(" "),
                    ),
                    if (outcome.rounded) listOf(AskCommandCard.Row(text(AskWord.ROUNDED_KITCHEN))) else emptyList(),
                )

            is NativeCommand.Outcome.Convert -> {
                val rows =
                    listOfNotNull(
                        AskCommandCard.Row(text(AskWord.ROUNDED_EXACTLY, outcome.exact, outcome.unit)).takeIf { outcome.rounded },
                        AskCommandCard.Row(text(AskWord.MEASURES_DIFFER)).takeIf { outcome.approximate },
                    )
                note(text(AskWord.CONVERTS_TO, outcome.from, outcome.shown, outcome.unit), rows)
            }

            is NativeCommand.Outcome.DaysUntil -> daysUntil(outcome, records)

            is NativeCommand.Outcome.DayInfo -> {
                val day = AskDay(outcome.day, long = true)
                val name = records.list(outcome.targetId)?.name
                note(if (name == null) AskText.plain(day) else text(AskWord.STARTS_ON, name, day))
            }

            is NativeCommand.Outcome.Clashes -> clashes(outcome, records)

            is NativeCommand.Outcome.Choose -> {
                val title =
                    when (outcome.reason) {
                        NativeCommand.ChoiceReason.LIST -> AskWord.WHICH_LIST
                        NativeCommand.ChoiceReason.DATE -> AskWord.WHICH_DAY
                        NativeCommand.ChoiceReason.SPLIT -> AskWord.ONE_OR_MORE
                        NativeCommand.ChoiceReason.ITEM -> AskWord.WHICH_ITEM
                        NativeCommand.ChoiceReason.TARGET -> AskWord.WHICH_ONE
                    }
                note(
                    text(title),
                    buttons =
                        outcome.candidates.map { candidate ->
                            val label = buttonTitle(outcome.reason, candidate, outcome.candidates, records)
                            button(label, AskCommandCard.Press.Run(candidate.outcome))
                        },
                )
            }

            is NativeCommand.Outcome.Refused -> refused(outcome, records)

            is NativeCommand.Outcome.NotUnderstood ->
                note(text(if (outcome.reason == NativeCommand.Reason.ALREADY_SO) AskWord.ALREADY_SO else AskWord.NOT_UNDERSTOOD))
        }
    }

    /** The card for a change made, with Open and Undo. */
    public fun applied(outcome: AskApplied): Result =
        when (outcome) {
            is AskApplied.Closed -> note(outcome.message)
            is AskApplied.Done -> {
                val change = outcome.change
                val buttons =
                    listOfNotNull(
                        change.listId?.let { button(text(AskWord.OPEN), AskCommandCard.Press.Open(it)) },
                        change.undo?.let { button(text(AskWord.UNDO), AskCommandCard.Press.Undo) },
                    )
                Result.Card(
                    AskCommandCard(
                        change.message,
                        buttons = buttons,
                        undo = change.undo,
                        needsNotifications = change.needsNotifications,
                    ),
                )
            }
        }

    private fun scaled(
        line: String,
        outcome: NativeCommand.Outcome.ScaleRecipe,
    ): String {
        val ingredient =
            RecipeMath.scale(RecipeMath.parse(line), outcome.from.toLong(), outcome.to.toLong()) ?: return line
        val amount = ingredient.amount ?: return line
        return listOf(
            RecipeMath.show(amount, ingredient.unit).text,
            ingredient.unit?.id.orEmpty(),
            ingredient.name,
            ingredient.note?.let { "($it)" }.orEmpty(),
        ).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun daysUntil(
        outcome: NativeCommand.Outcome.DaysUntil,
        records: AskRecords,
    ): Result {
        val name: Any = records.list(outcome.targetId)?.name ?: AskDay(outcome.day, long = true)
        val count = abs(outcome.days)
        val whole = count / 7
        val rest = count % 7
        val span =
            when {
                outcome.weeks && whole > 0 && rest > 0 ->
                    text(AskWord.WEEKS_AND_DAYS, text(AskWord.WEEKS, whole), text(AskWord.DAYS, rest))
                outcome.weeks && whole > 0 -> text(AskWord.WEEKS, whole)
                else -> text(AskWord.DAYS, count)
            }
        val title =
            when {
                outcome.days == 0 -> text(AskWord.IS_TODAY, name)
                outcome.days > 0 -> text(AskWord.UNTIL, span, name)
                else -> text(AskWord.AGO, name, span)
            }
        val rows =
            if (outcome.targetId == null) {
                emptyList()
            } else {
                listOf(AskCommandCard.Row(AskText.plain(AskDay(outcome.day, long = true))))
            }
        return note(title, rows)
    }

    private suspend fun clashes(
        outcome: NativeCommand.Outcome.Clashes,
        records: AskRecords,
    ): Result {
        val trips =
            HomeFacts
                .trips(
                    records.lists,
                    records.lists.associate { it.id to records.items(it) },
                    actions.accountScope,
                    actions.clock.instant(),
                    actions.deviceZone(),
                ).filter { outcome.targetId == null || it.id.equals(outcome.targetId, ignoreCase = true) }
        val rows =
            trips.flatMap { trip ->
                trip.clashes.filter { it.day >= outcome.from && it.day <= outcome.to }.map {
                    AskCommandCard.Row(
                        text(AskWord.CLASH_ROW, it.planName, it.otherName, AskDay(it.day, long = true), trip.name),
                        runCatching { UUID.fromString(trip.id) }.getOrNull(),
                    )
                }
            }
        return note(text(if (rows.isEmpty()) AskWord.NO_CLASHES else AskWord.CLASHES), rows.take(ROW_LIMIT))
    }

    private fun refused(
        outcome: NativeCommand.Outcome.Refused,
        records: AskRecords,
    ): Result {
        val list = records.list(outcome.targetId)
        val lists = button(text(AskWord.GO_TO_LISTS), AskCommandCard.Press.Lists)
        val press =
            when (outcome.by) {
                NativeCommand.Place.LIST, NativeCommand.Place.ASK_OWNER ->
                    list?.let { button(text(AskWord.OPEN_NAMED, it.name), AskCommandCard.Press.Open(it.id)) } ?: lists
                NativeCommand.Place.SHARE_SHEET, NativeCommand.Place.MEMBERS ->
                    list?.let { button(text(AskWord.SHARE_NAMED, it.name), AskCommandCard.Press.Share(it.id)) }
                        ?: if (outcome.by == NativeCommand.Place.MEMBERS) {
                            button(text(AskWord.GO_TO_GROUPS), AskCommandCard.Press.Groups)
                        } else {
                            lists
                        }
                NativeCommand.Place.BALANCES ->
                    list?.let { button(text(AskWord.BALANCES_FOR, it.name), AskCommandCard.Press.Balances(it.id)) } ?: lists
                NativeCommand.Place.MESSAGING_APP -> null
            }
        val word =
            when (outcome.kind) {
                NativeCommand.Refusal.DELETE -> AskWord.REFUSE_DELETE
                NativeCommand.Refusal.SHARE -> AskWord.REFUSE_SHARE
                NativeCommand.Refusal.INVITE -> AskWord.REFUSE_INVITE
                NativeCommand.Refusal.PAY -> AskWord.REFUSE_PAY
                NativeCommand.Refusal.MESSAGE -> AskWord.REFUSE_MESSAGE
                NativeCommand.Refusal.READ_ONLY -> AskWord.REFUSE_READ_ONLY
            }
        return note(text(word), buttons = listOfNotNull(press))
    }

    private fun buttonTitle(
        reason: NativeCommand.ChoiceReason,
        candidate: NativeCommand.Candidate,
        candidates: List<NativeCommand.Candidate>,
        records: AskRecords,
    ): AskText {
        if (reason == NativeCommand.ChoiceReason.DATE) return AskText.plain(AskDay(candidate.label, long = true))
        // Two lists of one name are told apart by how many items each holds, as Home shows them.
        if (reason == NativeCommand.ChoiceReason.LIST && candidates.count { it.label == candidate.label } > 1) {
            val list = (candidate.outcome as? NativeCommand.Outcome.Add)?.let { records.list(it.listId) }
            if (list != null) return AskText.plain("${candidate.label} \u00B7 ${records.items(list).size}")
        }
        // Two items of one name are told apart by their lists.
        val itemId =
            when (val outcome = candidate.outcome) {
                is NativeCommand.Outcome.Tick -> outcome.itemId
                is NativeCommand.Outcome.SetDate -> outcome.itemId
                else -> null
            }
        val list = itemId?.let { records.item(it) }?.second ?: return AskText.plain(candidate.label)
        return text(AskWord.CHOICE_ON_LIST, candidate.label, list.name)
    }

    private fun recipe(
        id: String,
        records: AskRecords,
    ): Result? {
        val recipe = records.recipes.firstOrNull { AskActions.id(it.id) == id } ?: return null
        val list = records.recipeLists[recipe.id]?.let { records.list(it) }
        return if (list != null) {
            Result.Open(list.id)
        } else {
            note(AskText.plain(recipe.name), listOf(AskCommandCard.Row(text(AskWord.RECIPE_NOT_ON_LIST))))
        }
    }

    private fun due(
        outcome: NativeCommand.Outcome.Due,
        records: AskRecords,
    ): Result {
        val me = actions.userId
        val now = actions.clock.instant()
        val from = outcome.from
        val to = outcome.to
        val found =
            records.lists
                .flatMap { list -> records.items(list).map { list to it } }
                .filter { (list, item) ->
                    if (item.isChecked || item.isCrossedOut) return@filter false
                    when (outcome.scope) {
                        NativeCommand.DueScope.ASSIGNED ->
                            if (me != null && list.isSharedRemotely) {
                                item.assignedToUserId?.lowercase() == me
                            } else {
                                actions.people(list, records).firstOrNull { it.isMe }?.let { it.id == item.assigneeKey } == true
                            }
                        NativeCommand.DueScope.OVERDUE -> item.dueDate?.let { it < now } == true
                        NativeCommand.DueScope.DUE -> {
                            val due = item.dueDate
                            if (from == null || to == null || due == null) {
                                false
                            } else {
                                TripTime.localDate(due, actions.deviceZone()) in from..to
                            }
                        }
                    }
                }.sortedBy { it.second.dueDate ?: Instant.MAX }
        var rows =
            found.take(ROW_LIMIT).map { (list, item) ->
                val words =
                    item.dueDate?.let { text(AskWord.DUE_ROW_WHEN, item.name, list.name, AskMoment(it, withTime = false)) }
                        ?: text(AskWord.DUE_ROW, item.name, list.name)
                AskCommandCard.Row(words, list.id)
            }
        if (found.size > rows.size) rows = rows + AskCommandCard.Row(text(AskWord.AND_MORE, found.size - rows.size))
        val title =
            when (outcome.scope) {
                NativeCommand.DueScope.ASSIGNED -> text(if (rows.isEmpty()) AskWord.NOTHING_ASSIGNED else AskWord.ASSIGNED_TO_YOU)
                NativeCommand.DueScope.OVERDUE -> text(if (rows.isEmpty()) AskWord.NOTHING_OVERDUE else AskWord.OVERDUE)
                NativeCommand.DueScope.DUE -> {
                    val first = AskDay(from.orEmpty(), long = true)
                    val span: Any = if (from == to) first else text(AskWord.DAY_RANGE, first, AskDay(to.orEmpty(), long = true))
                    text(if (rows.isEmpty()) AskWord.NOTHING_DUE else AskWord.DUE, span)
                }
            }
        return note(title, rows)
    }

    private fun text(
        word: AskWord,
        vararg args: Any,
    ) = AskText(word, args.toList())

    private fun button(
        title: AskText,
        press: AskCommandCard.Press,
        prominent: Boolean = false,
    ) = AskCommandCard.Button(title, press, prominent)

    private fun note(
        title: AskText,
        rows: List<AskCommandCard.Row> = emptyList(),
        buttons: List<AskCommandCard.Button> = emptyList(),
    ): Result = Result.Card(AskCommandCard(title, rows, buttons))

    public companion object {
        public const val ROW_LIMIT: Int = 12
    }
}
