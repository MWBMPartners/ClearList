package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.feature.bills.BillEditorForm.Assignment

// The grocery split's Who Had What (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7.2): one row per named
// line, whose menu chooses who had it, and a footer saying how well the lines matched the list. iOS: ViewsBillEditorView.swift:288-349.

/** The test tags of the grocery split's controls: iOS's accessibility identifiers (ViewsBillEditorView.swift, ViewsGrocerySplitSheet.swift). */
internal object GrocerySplitTags {
    const val MATCHING = "bill-split-matching"
    const val MATCHED = "bill-split-matched"
    const val OFFLINE = "bill-split-offline"
    const val OPEN_SPLIT = "receipt-open-split"

    fun assign(index: Int) = "bill-assign-$index"
}

/** What a Who Had What row says, in words (iOS `assignmentText`). */
@Composable
internal fun assignmentText(assignment: Assignment): String =
    when (assignment) {
        Assignment.Unclaimed -> stringResource(R.string.bill_unclaimed)
        is Assignment.One -> assignment.name
        is Assignment.Two -> stringResource(R.string.bill_assign_two, assignment.first, assignment.second)
        is Assignment.Shared -> stringResource(R.string.bill_assign_shared, assignment.count)
    }

/** Who Had What: [form]'s named lines after Lines, each with its menu; the footer is the matched count, the rule and the offline note. */
@Composable
internal fun whoHadWhatSection(
    form: BillEditorForm,
    actions: BillEditorActions,
): FormSection {
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    form.namedLines.forEachIndexed { index, line -> rows += { position -> AssignRow(index, line, form, actions, position) } }
    val note = form.grocery
    val matched = note?.let { stringResource(R.string.bill_split_matched, it.matchedLines, it.totalLines) }
    val footer = stringResource(R.string.bill_split_footer)
    val offlineText = stringResource(R.string.bill_split_offline)
    val offline = note?.offline == true
    val colors = ClearlistTheme.colors
    return FormSection(
        stringResource(R.string.bill_section_who_had_what),
        rows,
        footer = listOfNotNull(matched, footer, offlineText.takeIf { offline }).joinToString("\n"),
        rowKeys = form.namedLines.map { it.id },
        footerContent = {
            // Each line is its own element, so the matched count and the offline note have identifiers (iOS: a VStack of Texts).
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (matched != null) BasicText(matched, Modifier.testTag(GrocerySplitTags.MATCHED), style = formBody(colors.text))
                BasicText(footer, style = formBody(colors.text))
                if (offline) BasicText(offlineText, Modifier.testTag(GrocerySplitTags.OFFLINE), style = formBody(colors.text))
            }
        },
    )
}

/**
 * One line's row: its name and, trailing, who had it, as one element (label: the name, value: who, a hint to choose). Tapping opens the
 * menu: Unclaimed, each person on the bill (ticked when they alone have it) and Everyone. At accessibility text sizes the value goes
 * under the name.
 */
@Composable
private fun AssignRow(
    index: Int,
    line: BillEditorForm.Line,
    form: BillEditorForm,
    actions: BillEditorActions,
    position: FormRowPosition,
) {
    val colors = ClearlistTheme.colors
    val assignment = form.assignment(line)
    val text = assignmentText(assignment)
    val unclaimed = assignment == Assignment.Unclaimed
    val stacked = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE
    val hint = stringResource(R.string.bill_assign_hint)
    val everyone = stringResource(R.string.bill_assign_everyone)
    val unclaimedText = stringResource(R.string.bill_unclaimed)
    var menu by remember { mutableStateOf(false) }
    val name = line.name
    FormRow(
        position,
        Modifier
            .testTag(GrocerySplitTags.assign(index))
            .semantics(mergeDescendants = true) {
                contentDescription = name
                stateDescription = text
                onClick(label = hint) {
                    menu = true
                    true
                }
            }.clickable(role = Role.DropdownList) { menu = true },
    ) {
        val nameText: @Composable (Modifier) -> Unit = { modifier ->
            // The words are in the row's label and value: TalkBack reads them once, not again.
            BasicText(
                name,
                modifier.clearAndSetSemantics {},
                style = formBody(colors.text),
                maxLines = if (stacked) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val value: @Composable (Modifier) -> Unit = { modifier ->
            BasicText(
                text,
                modifier.clearAndSetSemantics {},
                style =
                    formBody(if (unclaimed) WarningText.color() else formSecondaryText())
                        .copy(textAlign = if (stacked) TextAlign.Start else TextAlign.End),
            )
        }
        if (stacked) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                nameText(Modifier)
                value(Modifier)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                nameText(Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                value(Modifier)
            }
        }
        Box {
            ContextMenu(
                expanded = menu,
                onDismiss = { menu = false },
                entries =
                    buildList {
                        add(MenuEntry(unclaimedText, null, checked = unclaimed) { actions.edit { it.assigning(line.id, emptyList()) } })
                        for (person in form.included) {
                            add(
                                MenuEntry(person.name, null, checked = form.isOnlyAssignee(person, line)) {
                                    actions.edit { it.assigning(line.id, listOf(person.key)) }
                                },
                            )
                        }
                        add(
                            MenuEntry(
                                everyone,
                                null,
                                checked = form.isEveryoneAssigned(line),
                            ) { actions.edit { it.assigningEveryone(line.id) } },
                        )
                    },
            )
        }
    }
}
