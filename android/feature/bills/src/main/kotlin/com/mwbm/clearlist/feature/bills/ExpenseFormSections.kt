package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSwitch
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.ExpenseForm
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.feature.listdetail.EventDateDialog
import com.mwbm.clearlist.feature.listdetail.PickerCapsule
import java.time.LocalDate
import java.time.ZoneId

// The form rows Add Expense and the recurring-bill editor share (holiday plan M8, docs/plans/designs/M8-balances.md §9.5, §9.7):
// a name, an amount in a currency, a day, who paid, and who it's split between, equally or by shares. iOS:
// ViewsQuickExpenseSheet.swift:64-123, ViewsRecurringBillsView.swift:150-210.

private typealias FormRows = MutableList<@Composable (FormRowPosition) -> Unit>

/** The tags one form's rows carry (Add Expense's `expense-*`, the recurring editor's `recurring-*`). */
internal class ExpenseFormTags(
    val name: String,
    val amount: String,
    val currency: String,
    val date: String,
    val payer: String,
    val addGuest: String,
    val split: String,
    val person: (String) -> String,
    val shares: (String) -> String,
    val nameHint: String,
    val amountHint: String,
)

/** Why Save is off, under the field to change: shown once the field has been visited (iOS `FieldHint`). */
internal class FieldProblems(
    val name: Boolean,
    val amount: Boolean,
)

internal val ExpenseTags =
    ExpenseFormTags(
        BalanceTags.EXPENSE_NAME,
        BalanceTags.EXPENSE_AMOUNT,
        BalanceTags.EXPENSE_CURRENCY,
        BalanceTags.EXPENSE_DATE,
        BalanceTags.EXPENSE_PAYER,
        BalanceTags.EXPENSE_ADD_GUEST,
        BalanceTags.EXPENSE_SPLIT,
        BalanceTags::expensePerson,
        BalanceTags::expenseShares,
        "expense-name-hint",
        "expense-amount-hint",
    )

internal val RecurringTags =
    ExpenseFormTags(
        BalanceTags.RECURRING_NAME,
        BalanceTags.RECURRING_AMOUNT,
        BalanceTags.RECURRING_CURRENCY,
        BalanceTags.RECURRING_FIRST,
        BalanceTags.RECURRING_PAYER,
        BalanceTags.RECURRING_ADD_GUEST,
        BalanceTags.RECURRING_SPLIT,
        BalanceTags::recurringPerson,
        BalanceTags::recurringShares,
        "recurring-name-hint",
        "recurring-amount-hint",
    )

/**
 * Add Expense's keyboard (iOS `focus`, F3 §8): the name focused once as the sheet opens, when [startsInName] (a new
 * expense), and Next on the name moving to the amount.
 */
internal class NameToAmount(
    val startsInName: Boolean,
    val onStarted: () -> Unit,
)

/**
 * The name, amount, currency and date rows, in one section; [beforeDate] adds rows (the recurring editor's Repeats)
 * before the date. With [nameToAmount], the keyboard starts in the name and Next moves to the amount.
 */
@Composable
internal fun detailsSection(
    form: ExpenseForm,
    tags: ExpenseFormTags,
    namePlaceholder: String,
    nameLabel: String?,
    dateLabel: String,
    dateRange: ClosedRange<LocalDate>,
    onChange: ((ExpenseForm) -> ExpenseForm) -> Unit,
    nameToAmount: NameToAmount? = null,
    problems: FieldProblems = FieldProblems(name = false, amount = false),
    beforeDate: FormRows.() -> Unit = {},
): FormSection {
    val colors = ClearlistTheme.colors
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    val nameFocus = remember { FocusRequester() }
    val amountFocus = remember { FocusRequester() }
    val amountLabel = stringResource(R.string.settle_amount)
    val amountPlaceholder = stringResource(R.string.settle_amount_placeholder)
    // A fresh form isn't red: a hint shows once its field has been left (the amount's also once something is typed).
    var nameVisited by rememberSaveable { mutableStateOf(false) }
    var amountVisited by rememberSaveable { mutableStateOf(false) }
    var nameHadFocus by remember { mutableStateOf(false) }
    var amountHadFocus by remember { mutableStateOf(false) }
    val warning = WarningText.color()
    val locale = LocalLocale.current.platformLocale
    rows +=
        { position ->
            FormRow(position) {
                BillTextField(
                    form.name,
                    { value -> onChange { it.copy(name = value) } },
                    namePlaceholder,
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(nameFocus)
                        .onFocusChanged {
                            if (it.isFocused) {
                                nameHadFocus = true
                            } else if (nameHadFocus) {
                                nameVisited = true
                            }
                        }.testTag(tags.name)
                        .semantics { if (nameLabel != null) contentDescription = nameLabel },
                    keyboardOptions = if (nameToAmount != null) KeyboardOptions(imeAction = ImeAction.Next) else KeyboardOptions.Default,
                    keyboardActions = KeyboardActions(onNext = { amountFocus.requestFocus() }),
                )
            }
            if (nameToAmount?.startsInName == true) {
                LaunchedEffect(Unit) {
                    nameFocus.requestFocus()
                    nameToAmount.onStarted()
                }
            }
        }
    if (problems.name && nameVisited) {
        rows += { position -> FormRow(position) { FieldHint(ExpenseForm.NAME_HINT, tags.nameHint, warning) } }
    }
    rows +=
        { position ->
            FormRow(position) {
                BasicText(amountLabel, style = formBody(colors.text))
                Spacer(Modifier.width(8.dp))
                BillTextField(
                    form.amountText,
                    { value -> onChange { it.copy(amountText = value) } },
                    amountPlaceholder,
                    Modifier
                        .weight(1f)
                        .focusRequester(amountFocus)
                        .onFocusChanged {
                            if (it.isFocused) {
                                amountHadFocus = true
                            } else if (amountHadFocus) {
                                amountVisited = true
                            }
                        }.testTag(tags.amount)
                        .semantics { contentDescription = amountLabel },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textAlign = TextAlign.End,
                )
            }
        }
    if (problems.amount && (amountVisited || form.amountText.isNotEmpty())) {
        rows += { position -> FormRow(position) { FieldHint(ExpenseForm.amountHint(form.currency, locale), tags.amountHint, warning) } }
    }
    rows +=
        { position ->
            var choosing by rememberSaveable { mutableStateOf(false) }
            FormActionRow(
                position,
                stringResource(R.string.bill_currency),
                onClick = { choosing = true },
                value = form.currency,
                chevron = true,
                modifier = Modifier.testTag(tags.currency),
            )
            if (choosing) BillCurrencySheet(form.currency, { choosing = false }) { code -> onChange { it.copy(currency = code) } }
        }
    rows.beforeDate()
    rows +=
        { position ->
            var picking by rememberSaveable { mutableStateOf(false) }
            val zone = remember { ZoneId.systemDefault() }
            val locale = LocalLocale.current.platformLocale
            val day = BillDates.date(form.date) ?: LocalDate.now()
            FormRow(position) {
                BasicText(dateLabel, Modifier.weight(1f), style = formBody(colors.text))
                Box(Modifier.testTag(tags.date)) {
                    PickerCapsule(BillDates.text(BillDates.string(day), locale) ?: day.toString(), true, { picking = true })
                }
            }
            if (picking) {
                EventDateDialog(
                    day.atTime(12, 0).atZone(zone).toInstant(),
                    zone,
                    colors.accent,
                    onDismiss = { picking = false },
                    selectable = dateRange,
                ) { picked ->
                    picking = false
                    onChange { form -> BillDates.string(picked)?.let { form.copy(date = it) } ?: form }
                }
            }
        }
    return FormSection(null, rows)
}

/** "Paid By": a menu over the people, "You" first. */
@Composable
internal fun payerSection(
    form: ExpenseForm,
    tag: String,
    onChange: ((ExpenseForm) -> ExpenseForm) -> Unit,
): FormSection {
    val colors = ClearlistTheme.colors
    return FormSection(
        null,
        listOf { position ->
            var menu by remember { mutableStateOf(false) }
            val payer = form.effectivePayer ?: BillPerson.Me
            FormRow(position, Modifier.testTag(tag).clickable(role = Role.DropdownList) { menu = true }) {
                BasicText(stringResource(R.string.bill_paid_by), Modifier.weight(1f), style = formBody(colors.text))
                BasicText(
                    form.people
                        .firstOrNull { it.key == payer }
                        ?.name
                        .orEmpty(),
                    style = formBody(colors.accent),
                )
                Spacer(Modifier.width(6.dp))
                BillSymbol("chevron.up.chevron.down", 14f, colors.accent)
                ContextMenu(
                    expanded = menu,
                    onDismiss = { menu = false },
                    entries =
                        form.people.map { person ->
                            MenuEntry(person.name, null, checked = person.key == payer) { onChange { it.copy(payer = person.key) } }
                        },
                )
            }
        },
    )
}

/**
 * "Split Between": a toggle per person (with their amount when [amounts] has them), a Shares stepper per included person when
 * splitting By Shares, Add Guest, and the Equally / By Shares picker; [footer] under it.
 */
@Composable
internal fun splitSection(
    form: ExpenseForm,
    tags: ExpenseFormTags,
    amounts: Map<BillPerson, Long>?,
    footer: String,
    onChange: ((ExpenseForm) -> ExpenseForm) -> Unit,
    onAddGuest: () -> Unit,
): FormSection {
    val colors = ClearlistTheme.colors
    val locale = LocalLocale.current.platformLocale
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    for (person in form.people) {
        rows +=
            { position ->
                PersonRow(
                    form,
                    person,
                    tags,
                    amounts?.get(person.key)?.let { MinorUnits.text(it, form.currency, locale) },
                    position,
                    onChange,
                )
            }
    }
    rows +=
        { position ->
            FormActionRow(
                position,
                stringResource(R.string.bill_add_guest_action),
                onClick = onAddGuest,
                symbol = "person.badge.plus",
                modifier = Modifier.testTag(tags.addGuest),
            )
        }
    rows +=
        { position ->
            FormRow(position) {
                SegmentedPicker(
                    listOf(false to stringResource(R.string.bill_split_equal), true to stringResource(R.string.expense_split_shares)),
                    form.byShares,
                    { value -> onChange { it.copy(byShares = value) } },
                    Modifier.fillMaxWidth().testTag(tags.split),
                )
            }
        }
    return FormSection(stringResource(R.string.expense_split_between), rows, footer = footer)
}

@Composable
private fun PersonRow(
    form: ExpenseForm,
    person: ExpenseForm.Person,
    tags: ExpenseFormTags,
    amount: String?,
    position: FormRowPosition,
    onChange: ((ExpenseForm) -> ExpenseForm) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val removable = person.key in form.addedGuests
    val remove = stringResource(R.string.bill_remove)
    val toggle: (Boolean) -> Unit = { on ->
        onChange { it.copy(people = it.people.map { p -> if (p.key == person.key) p.copy(included = on) else p }) }
    }
    SwipeActionsRow(
        trailing =
            if (removable) {
                listOf(
                    SwipeAction(remove, "trash", ClearlistTheme.tokens.system.red) {
                        onChange {
                            it.copy(
                                people =
                                    it.people.filter { p ->
                                        p.key != person.key
                                    },
                                addedGuests = it.addedGuests - person.key,
                            )
                        }
                    },
                )
            } else {
                emptyList()
            },
    ) {
        FormRow(position) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .testTag(tags.person(person.name))
                        .toggleable(person.included, role = Role.Switch, onValueChange = toggle),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(person.name, style = formBody(colors.text))
                    if (person.isGuest) {
                        Spacer(Modifier.width(6.dp))
                        GuestBadge()
                    }
                    Spacer(Modifier.weight(1f))
                    if (person.included && amount != null) {
                        BasicText(amount, style = formBody(formSecondaryText()).copy(fontFeatureSettings = "tnum"))
                        Spacer(Modifier.width(12.dp))
                    }
                    FormSwitch(person.included)
                }
                if (form.byShares && person.included) {
                    val text = ExpenseForm.sharesText(person.shares)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BasicText(stringResource(R.string.expense_shares), Modifier.weight(1f), style = formBody(colors.text))
                        BasicText(text, style = formBody(formSecondaryText()))
                        Spacer(Modifier.width(8.dp))
                        SharesStepper(
                            person.shares.toInt(),
                            { value ->
                                onChange {
                                    it.copy(
                                        people =
                                            it.people.map { p ->
                                                if (p.key ==
                                                    person.key
                                                ) {
                                                    p.copy(shares = value.toLong())
                                                } else {
                                                    p
                                                }
                                            },
                                    )
                                }
                            },
                            text,
                            Modifier.testTag(tags.shares(person.name)),
                        )
                    }
                }
            }
        }
    }
}

/** A stepper over 1...99 shares (iOS `Stepper(value:in: 1...QuickExpense.maxShares)`): minus and plus on the field colour. */
@Composable
internal fun SharesStepper(
    value: Int,
    onChange: (Int) -> Unit,
    valueText: String,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val label = stringResource(R.string.expense_shares)
    val max = QuickExpense.MAX_SHARES.toInt()
    Row(
        modifier
            .semantics(
                mergeDescendants = false,
            ) { stateDescription = valueText }
            .background(colors.field, CircleShape)
            .clip(CircleShape),
    ) {
        listOf("−" to -1, "+" to 1).forEach { (glyph, step) ->
            Box(
                Modifier
                    .heightIn(min = 36.dp)
                    .widthIn(min = 44.dp)
                    .semantics { contentDescription = "$label $glyph" }
                    .clickable(enabled = value + step in 1..max, role = Role.Button) { onChange((value + step).coerceIn(1, max)) },
                contentAlignment = Alignment.Center,
            ) { BasicText(glyph, style = billText(20f, if (value + step in 1..max) colors.text else formSecondaryText())) }
        }
    }
}

/** A segmented control (SwiftUI's `.pickerStyle(.segmented)`): [options] by value and label. */
@Composable
internal fun <T> SegmentedPicker(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    Row(modifier.background(colors.field, RoundedCornerShape(10.dp)).padding(2.dp)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .background(if (on) colors.surface else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(8.dp))
                    .clickable(role = Role.RadioButton) { onSelect(value) }
                    .semantics { this.selected = on }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style =
                        billText(AppTextStyle.SUBHEADLINE, colors.text, if (on) FontWeight.SemiBold else FontWeight.Normal)
                            .copy(textAlign = TextAlign.Center),
                )
            }
        }
    }
}

/** A reason Save is off, under the field that needs changing: footnote text in the warning colour. */
@Composable
private fun FieldHint(
    text: String,
    tag: String,
    color: Color,
) {
    BasicText(text, Modifier.fillMaxWidth().testTag(tag), style = billText(AppTextStyle.FOOTNOTE, color))
}
