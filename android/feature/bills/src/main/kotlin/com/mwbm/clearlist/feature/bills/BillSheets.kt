package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import java.util.UUID

// The claim screen's small sheets: Share Among, Everyone's Totals and Edit Line (holiday plan M7, docs/plans/designs/M7-bills.md
// §5.5). iOS: ViewsBillShareAmongSheet.swift, ViewsBillTotalsSheet.swift, ViewsBillClaimView.swift:491-558.

/** A person Share Among can choose. */
internal data class ShareAmongPerson(
    val id: UUID,
    val name: String,
    val isGuest: Boolean,
    /** Said they had none of this line (M9.10): a caption under the name; choosing them is still allowed. */
    val hadNone: Boolean = false,
)

/**
 * Share Among (iOS `BillShareAmongSheet`): a manager picks the people a line is split between, evenly. The claiming-for person
 * starts chosen; Share needs at least one. [onShare] gets the chosen people in bill order.
 */
@Composable
internal fun BillShareAmongSheet(
    lineName: String,
    people: List<ShareAmongPerson>,
    preselected: UUID?,
    onShare: (List<UUID>) -> Unit,
    onDismiss: () -> Unit,
    initialDetent: SheetDetent = SheetDetent.Medium,
    /** A refusal explained over the sheet (iOS `billRefusalAlert`, ViewsBillShareAmongSheet.swift:77). */
    alert: String? = null,
    onDismissAlert: () -> Unit = {},
) {
    var chosen by rememberSaveable(preselected) { mutableStateOf(listOfNotNull(preselected).map { it.toString() }) }
    val colors = ClearlistTheme.colors
    BillSheet(onDismiss, listOf(SheetDetent.Medium, SheetDetent.Large), initialDetent) { close ->
        SheetBar(
            stringResource(R.string.bill_share_among_title),
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = { SheetButton(stringResource(R.string.bill_cancel), barButtonText(), onClick = close) },
            trailing = {
                SheetButton(
                    stringResource(R.string.bill_share_confirm),
                    barButtonText(semibold = true).let { if (chosen.isEmpty()) it.copy(color = formSecondaryText()) else it },
                    enabled = chosen.isNotEmpty(),
                    modifier = Modifier.testTag(BillTags.SHARE_CONFIRM),
                ) {
                    onShare(people.map { it.id }.filter { it.toString() in chosen })
                    close()
                }
            },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            FormSections(
                listOf(
                    FormSection(
                        lineName,
                        people.map { person ->
                            val on = person.id.toString() in chosen
                            @Composable { position ->
                                FormRow(
                                    position,
                                    Modifier
                                        .testTag(BillTags.shareAmong(person.name))
                                        .semantics(mergeDescendants = true) { selected = on }
                                        .clickable(role = Role.Button) {
                                            chosen = if (on) chosen - person.id.toString() else chosen + person.id.toString()
                                        },
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        BasicText(person.name, style = formBody(colors.text))
                                        if (person.hadNone) {
                                            BasicText(
                                                stringResource(R.string.bill_share_among_had_none),
                                                style = billText(AppTextStyle.CAPTION, colors.textSecondary),
                                            )
                                        }
                                    }
                                    if (person.isGuest) {
                                        Spacer(Modifier.width(8.dp))
                                        GuestBadge()
                                    }
                                    Spacer(Modifier.weight(1f))
                                    if (on) BillSymbol("checkmark", 17f, colors.accent)
                                }
                            }
                        },
                        footer = stringResource(R.string.bill_share_among_footer),
                    ),
                ),
            )
            Spacer(Modifier.height(32.dp))
        }
        NavigationBarClearance()
        RefusalAlert(alert, onDismissAlert)
    }
}

/** "Couldn't Change This Bill" over a sheet (iOS `billRefusalAlert`, ViewsBillRefusals.swift:36-52). */
@Composable
internal fun RefusalAlert(
    message: String?,
    onDismiss: () -> Unit,
) {
    if (message == null) return
    Prompt(
        stringResource(R.string.bill_change_failed),
        onDismiss = onDismiss,
        buttons = { PromptButton(stringResource(R.string.bill_ok), onDismiss, bold = true) },
    ) { PromptMessage(message) }
}

/**
 * Everyone's Totals (iOS `BillTotalsSheet`): what each person owes, what they put in at the table, and what nobody has claimed
 * yet.
 */
@Composable
internal fun BillTotalsSheet(
    bill: BillSnapshot,
    names: BillNames,
    sentences: BillSentences,
    onDismiss: () -> Unit,
    initialDetent: SheetDetent = SheetDetent.Medium,
    alert: String? = null,
    onDismissAlert: () -> Unit = {},
) {
    val colors = ClearlistTheme.colors
    val result = bill.result
    BillSheet(onDismiss, listOf(SheetDetent.Medium, SheetDetent.Large), initialDetent) { close ->
        SheetBar(
            stringResource(R.string.bill_everyone),
            BAR_HEIGHT,
            BAR_CENTRE,
            trailing = { SheetButton(stringResource(R.string.bill_done), barButtonText(semibold = true), onClick = close) },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (result != null) {
                val over = BillMath.cashOver(result, sentences.cashStep(bill.currency))
                val rows = mutableListOf<@Composable (com.mwbm.clearlist.core.designsystem.component.FormRowPosition) -> Unit>()
                for (person in names.ordered(bill)) {
                    val amount = result.shares[person.id]?.total ?: 0L
                    val cash = if (bill.mode == BillMode.PAY_AT_TABLE) sentences.cashLine(amount, bill.currency) else null
                    val name = names.name(person)
                    rows +=
                        { position ->
                            TotalsRow(
                                position,
                                name,
                                person.isGuest,
                                sentences.money(amount, bill.currency),
                                cash,
                                BillTags.personTotal(name),
                            )
                        }
                }
                if (result.unclaimed.total != 0L) {
                    val name = stringResource(R.string.bill_unclaimed)
                    rows +=
                        { position ->
                            TotalsRow(
                                position,
                                name,
                                false,
                                sentences.money(result.unclaimed.total, bill.currency),
                                null,
                                BillTags.PEOPLE_UNCLAIMED,
                            )
                        }
                }
                val footer =
                    if (bill.mode == BillMode.PAY_AT_TABLE && over > 0) {
                        stringResource(R.string.bill_cash_over, sentences.money(over, bill.currency))
                    } else {
                        null
                    }
                FormSections(listOf(FormSection(null, rows)))
                // The footer has its own tag (iOS `bill-cash-over`).
                footer?.let {
                    BasicText(
                        it,
                        Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 8.dp).testTag(BillTags.CASH_OVER),
                        style = billText(AppTextStyle.FOOTNOTE, formSecondaryText()),
                    )
                }
            }
            Spacer(Modifier.height(32.dp))
        }
        NavigationBarClearance()
        RefusalAlert(alert, onDismissAlert)
    }
}

@Composable
private fun TotalsRow(
    position: com.mwbm.clearlist.core.designsystem.component.FormRowPosition,
    name: String,
    isGuest: Boolean,
    amount: String,
    cash: String?,
    tag: String,
) {
    val colors = ClearlistTheme.colors
    FormRow(position, Modifier.testTag(tag).semantics(mergeDescendants = true) {}) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(name, style = billText(AppTextStyle.BODY, colors.text))
                if (isGuest) {
                    Spacer(Modifier.width(8.dp))
                    GuestBadge()
                }
            }
            cash?.let { BasicText(it, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary)) }
        }
        Spacer(Modifier.width(8.dp))
        BasicText(amount, style = billText(AppTextStyle.BODY, colors.text, FontWeight.SemiBold))
    }
}

/**
 * Edit Line (iOS `BillEditLineSheet`): a manager's edit of one line, its name, quantity and price (the line's total). [onSave]
 * gets the line as edited; the caller keeps only what changed.
 */
@Composable
internal fun BillEditLineSheet(
    line: BillSnapshot.Line,
    currency: String,
    onSave: (BillSnapshot.Line) -> Unit,
    onDismiss: () -> Unit,
    locale: java.util.Locale = java.util.Locale.getDefault(),
) {
    var name by rememberSaveable { mutableStateOf(line.name) }
    var quantity by rememberSaveable { mutableIntStateOf(line.quantity.toInt()) }
    var price by rememberSaveable { mutableStateOf(BillAmountText.plain(line.totalMinor, currency, locale)) }
    val colors = ClearlistTheme.colors
    val minor = MinorUnits.parse(price, currency, locale)
    val canSave = minor != null && SwiftText.trimmed(name).isNotEmpty()
    BillSheet(onDismiss, listOf(SheetDetent.Medium), SheetDetent.Medium) { close ->
        SheetBar(
            stringResource(R.string.bill_edit_line),
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = { SheetButton(stringResource(R.string.bill_cancel), barButtonText(), onClick = close) },
            trailing = {
                SheetButton(
                    stringResource(R.string.bill_save_line),
                    barButtonText(semibold = true).let { if (canSave) it else it.copy(color = formSecondaryText()) },
                    enabled = canSave,
                ) {
                    val total = minor ?: return@SheetButton
                    val unit = line.unitPriceMinor
                    onSave(
                        line.copy(
                            name = name,
                            quantity = quantity.toLong(),
                            totalMinor = total,
                            unitPriceMinor = if (unit != null && unit * quantity != total) null else unit,
                        ),
                    )
                    close()
                }
            },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            FormSections(
                listOf(
                    FormSection(
                        null,
                        listOf(
                            { position ->
                                FormRow(position) {
                                    BillTextField(
                                        name,
                                        { name = it },
                                        stringResource(R.string.bill_line_name),
                                        Modifier.fillMaxWidth().testTag(BillTags.EDIT_LINE_NAME),
                                    )
                                }
                            },
                            { position ->
                                FormRow(position, Modifier.testTag(BillTags.EDIT_LINE_QUANTITY)) {
                                    BasicText(
                                        stringResource(R.string.bill_qty, quantity),
                                        Modifier.weight(1f),
                                        style = formBody(colors.text).copy(fontFeatureSettings = "tnum"),
                                    )
                                    QuantityStepper(quantity, { quantity = it }, "")
                                }
                            },
                            { position ->
                                FormRow(position) {
                                    BillTextField(
                                        price,
                                        { price = it },
                                        stringResource(R.string.bill_line_total),
                                        Modifier.fillMaxWidth().testTag(BillTags.EDIT_LINE_PRICE),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    )
                                }
                            },
                        ),
                    ),
                ),
            )
        }
    }
}
