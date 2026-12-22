package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectType
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.util.Locale

// The edits a person makes to a project, and what [ProjectSummary] is worked out from (iOS ModelsProject.swift).

public object ProjectEdits {
    /** A new personal project. The caller saves it, and moves it into a group with the engine's `moveListIntoGroup`. */
    public fun create(
        name: String,
        type: ProjectType,
        date: Instant?,
        budget: ProjectBudget?,
        backupScope: String,
        now: Instant,
    ): ClearList =
        ClearList(
            name = SwiftText.trimmed(name),
            emoji = type.emoji,
            listType = ListType.GENERAL,
            accentColorHex = "#5856D6",
            layout = ProjectLayout.PROJECT,
            projectType = type.raw,
            eventDate = date,
            projectBudgetMinor = budget?.minor,
            projectBudgetCurrency = budget?.currency,
            backupAccountScope = backupScope,
            createdAt = now,
            updatedAt = now,
        )

    /** Whether this person can turn [list] back into the project it was: theirs, on its own, with nothing filed in it. */
    public fun canRestore(
        list: ClearList,
        lists: List<ClearList>,
    ): Boolean =
        list.wasProject &&
            list.parentListId == null &&
            !list.isGroup &&
            !list.isArchived &&
            !list.isTemplate &&
            list.canShapeTree &&
            lists.none { it.parentListId == list.id }

    public fun restore(
        list: ClearList,
        now: Instant,
    ): ClearList = list.copy(layout = ProjectLayout.PROJECT, updatedAt = now)

    /** The project's own budget (`budget` is a list's, which has no currency). Both columns or neither. */
    public fun budget(list: ClearList): ProjectBudget? {
        val minor = list.projectBudgetMinor ?: return null
        val currency = list.projectBudgetCurrency ?: return null
        return ProjectBudget(minor, currency)
    }

    /** The budget as typed, in whole minor units of [currency]; null when it isn't a positive amount within the bound. */
    public fun budgetMinor(
        text: String,
        currency: String,
        locale: Locale = Locale.getDefault(),
    ): Long? {
        if (CurrencyFormat.parseInput(text, locale) == null) return null
        val plain = SwiftText.trimmed(text).replace(DecimalFormatSymbols.getInstance(locale).decimalSeparator, '.')
        val amount = plain.toBigDecimalOrNull() ?: return null
        val rounded = amount.movePointRight(MinorUnits.exponent(currency)).setScale(0, RoundingMode.HALF_UP)
        if (rounded < BigDecimal.ONE || rounded > BigDecimal.valueOf(ProjectSummary.MAX_MINOR)) return null
        return rounded.toLong()
    }

    /** The amount as the budget field shows it for editing. */
    public fun budgetText(
        budget: ProjectBudget,
        locale: Locale = Locale.getDefault(),
    ): String =
        BigDecimal
            .valueOf(budget.minor)
            .movePointLeft(MinorUnits.exponent(budget.currency))
            .stripTrailingZeros()
            .toPlainString()
            .replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)
}

public object ProjectFacts {
    /** The project's tasks. A household person marked as "me" counts as [me]: their name alone would read as someone else. */
    public fun tasks(
        items: List<ListItem>,
        people: List<AssignablePerson>,
        me: String?,
    ): List<ProjectTask> {
        val mine = people.filter { it.isMe }.mapTo(HashSet()) { it.id }
        return items.distinctBy { it.id }.map { item ->
            val isMine = item.assigneeKey?.let { it in mine } ?: false
            ProjectTask(
                id = item.id.toString(),
                isDone = item.isChecked,
                isCrossedOut = item.isCrossedOut,
                isWaiting = item.isTickPending,
                assigneeId = if (isMine) me ?: "me" else item.assignedToUserId?.lowercase(),
                assigneeName = item.assignedTo,
                due = item.dueDate?.epochSecond,
                sortOrder = item.sortOrder,
            )
        }
    }

    /**
     * Bills are spent; a task's or a plan's price is planned. [lists]: the project and every linked list and trip stop.
     * An item shown in several of them is planned once, at its item's price ([SameItem]); [all] is every list's rows,
     * where the item itself may be.
     */
    public fun costs(
        lists: List<Pair<ClearList, List<ListItem>>>,
        all: Map<ListKey, List<ListItem>> = emptyMap(),
        bills: (ClearList) -> List<BillSnapshot>,
    ): List<ProjectCost> {
        val every = all + lists.associate { (list, items) -> list.key to items }
        val once = SameItem.across(every, lists.map { it.first }) { !it.isCrossedOut }.shown.toSet()
        val byId = every.values.flatten().associateBy { it.id }
        return lists.flatMap { (list, items) ->
            val spent =
                bills(list).map { ProjectCost(it.id.toString(), ProjectCost.Kind.SPENT, it.result?.total, it.currency) }
            val planned =
                items.mapNotNull { row ->
                    if (row.id.toString() !in once) return@mapNotNull null
                    // A linked row on one's own list holds no price of its own.
                    val item = row.sameItemId?.takeUnless { list.isSharedRemotely }?.let(byId::get) ?: row
                    if (item.costMinor == null && item.estimatedPrice == null) return@mapNotNull null
                    ProjectCost(
                        row.id.toString(),
                        ProjectCost.Kind.PLANNED,
                        item.costMinor,
                        if (item.costMinor == null) null else item.currency,
                    )
                }
            spent + planned
        }
    }
}
