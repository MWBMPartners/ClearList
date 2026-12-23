package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.data.PaymentToast
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BalanceText
import com.mwbm.clearlist.core.featureslogic.PaymentRow
import java.util.UUID
import com.mwbm.clearlist.core.designsystem.R as DesignR

// Who owes whom (holiday plan M8, docs/plans/designs/M8-balances.md §9.3): the device user's position, the Settle Up rows, the
// payments waiting for the other person to agree (§3.5), former members, notes and the history of confirmed payments. A sheet over
// a list, a trip or the personal bills. iOS: ViewsBalancesView.swift.

/** What the Balances page's controls do (iOS's `@State` changes and `BalanceActions`). */
internal class BalancesActions(
    val onSettle: (BalanceRow) -> Unit = {},
    val onAddExpense: () -> Unit = {},
    val onShowBills: () -> Unit = {},
    val confirm: (PaymentRow) -> Unit = {},
    val askDecline: (PaymentRow) -> Unit = {},
    val decline: (PaymentRow) -> Unit = {},
    val askCancel: (PaymentRow) -> Unit = {},
    val cancel: (PaymentRow) -> Unit = {},
    val dismissDeclined: (PaymentRow) -> Unit = {},
    val askRemove: (List<com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot>) -> Unit = {},
    val remove: (List<com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot>) -> Unit = {},
    val undo: (PaymentToast) -> Unit = {},
    val promptLater: () -> Unit = {},
    val dismissDecline: () -> Unit = {},
    val dismissCancel: () -> Unit = {},
    val dismissRemove: () -> Unit = {},
    val dismissError: () -> Unit = {},
    val focusShown: () -> Unit = {},
)

/**
 * Balances as a sheet over [scope]'s screen (iOS `BalancesView` in `BalanceSheets`): Settle Up, Add Expense and the scope's bills
 * open over it. [focus] is a tapped alert's payment (§9.10): its row is scrolled to and the confirm prompt opens when it's mine.
 */
@Composable
public fun BalancesSheet(
    scope: BalanceScope,
    onDismiss: () -> Unit,
    focus: UUID? = null,
) {
    val owner = rememberBillShowing()
    val viewModel =
        hiltViewModel<BalancesViewModel, BalancesViewModel.Factory>(owner, key = "balances") { it.create(scope, focus) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var settling by rememberSaveable { mutableStateOf<String?>(null) }
    var showExpense by rememberSaveable { mutableStateOf(false) }
    var showBills by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { viewModel.shown() }
    LaunchedEffect(settling, showExpense, showBills) { viewModel.setSheetUp(settling != null || showExpense || showBills) }
    val actions =
        BalancesActions(
            onSettle = { settling = it.encode() },
            onAddExpense = { showExpense = true },
            onShowBills = { showBills = true },
            confirm = viewModel::confirm,
            askDecline = viewModel::askDecline,
            decline = viewModel::decline,
            askCancel = viewModel::askCancel,
            cancel = viewModel::cancel,
            dismissDeclined = viewModel::dismissDeclined,
            askRemove = viewModel::askRemove,
            remove = viewModel::remove,
            undo = viewModel::undo,
            promptLater = viewModel::promptLater,
            dismissDecline = viewModel::dismissDecline,
            dismissCancel = viewModel::dismissCancel,
            dismissRemove = viewModel::dismissRemove,
            dismissError = viewModel::dismissError,
            focusShown = viewModel::focusShown,
        )
    BillSheet(onDismiss) { close -> BalancesPage(state, actions, close) }
    val context = state.context
    settling?.let(::decodeRow)?.let { row ->
        if (context != null) {
            SettleUpSheet(context, row, scope.recordListId, onDismiss = { settling = null })
        }
    }
    if (showExpense) {
        QuickExpenseSheet(
            QuickExpenseRequest(scope.recordListId, scope.shared, null),
            onDismiss = { showExpense = false },
        )
    }
    if (showBills) {
        BillsSheet(BillScope(scope.recordListId, scope.shared), { showBills = false }, scope.tripLists.takeIf { it.size > 1 }.orEmpty())
    }
}

/** A Settle Up row as saved state: "GBP|from|to|amount". */
private fun BalanceRow.encode(): String = "$currency|$from|$to|$amount"

private fun decodeRow(text: String): BalanceRow? {
    val parts = text.split('|')
    if (parts.size != 4) return null
    return BalanceRow(parts[0], parts[1], parts[2], parts[3].toLongOrNull() ?: return null)
}

/** The Balances page for [state]: its bar, the sections or the empty state, the toast and the alerts over them (iOS `body`). */
@Composable
internal fun BalancesPage(
    state: BalancesState,
    actions: BalancesActions,
    onDone: () -> Unit = {},
) {
    val colors = ClearlistTheme.colors
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.balances_title),
                BAR_HEIGHT,
                BAR_CENTRE,
                // Done top right, after Add Expense (iOS's `.confirmationAction`).
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (state.canAddExpense) {
                            BarIconButton(
                                "plus",
                                stringResource(R.string.expense_new),
                                actions.onAddExpense,
                                Modifier.testTag(BalanceTags.ADD_EXPENSE),
                            )
                        }
                        SheetButton(
                            stringResource(R.string.bill_done),
                            barButtonText(),
                            Modifier.testTag(BalanceTags.DONE),
                            onClick = onDone,
                        )
                    }
                },
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    !state.loaded -> Unit
                    state.unavailable ->
                        BalancesMessage(
                            stringResource(R.string.balances_unavailable_title),
                            BillStoreError.Unavailable().message.orEmpty(),
                            null,
                            Modifier,
                        )
                    state.empty ->
                        BalancesMessage(
                            stringResource(R.string.balances_empty_title),
                            stringResource(R.string.balances_empty_message),
                            if (state.canAddExpense) actions.onAddExpense else null,
                            Modifier.testTag(BalanceTags.EMPTY),
                        )
                    else -> BalancesList(state, actions)
                }
                state.toast?.let { toast ->
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) { BalancesToast(toast, actions.undo) }
                }
            }
            NavigationBarClearance()
        }
        BalancesAlerts(state, actions)
    }
}

/** The empty state and the unavailable state: a symbol, a title, a message and, when allowed, Add Expense. */
@Composable
private fun BalancesMessage(
    title: String,
    message: String,
    onAdd: (() -> Unit)?,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BillSymbol("arrow.left.arrow.right", 40f, colors.textSecondary)
        BasicText(
            title,
            Modifier.padding(top = 12.dp),
            style = billText(AppTextStyle.TITLE3, colors.text, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
        )
        BasicText(
            message,
            Modifier.padding(top = 4.dp),
            style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        if (onAdd != null) {
            PillButton(
                stringResource(R.string.expense_new_menu),
                Modifier.padding(top = 16.dp).testTag(BalanceTags.EMPTY_ADD),
                prominent = true,
                onClick = onAdd,
            )
        }
    }
}

@Composable
private fun BalancesList(
    state: BalancesState,
    actions: BalancesActions,
) {
    val scroll = rememberScrollState()
    val focusRequesters = remember { HashMap<UUID, BringIntoViewRequester>() }

    fun requester(id: UUID) = focusRequesters.getOrPut(id) { BringIntoViewRequester() }
    LaunchedEffect(state.focusRow) {
        val target = state.focusRow ?: return@LaunchedEffect
        focusRequesters[target]?.bringIntoView()
        actions.focusShown()
    }
    // Once nobody owes anybody, Settle Up's "Everyone's settled up." says it: the summary would repeat it (iOS `isAllSettled`).
    val allSettled = state.settleRows.isEmpty() && state.summary == listOf(BalanceText.ALL_SETTLED)
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        if (!allSettled) FormSections(listOf(summarySection(state)))
        FormSections(listOf(settleSection(state, actions)))
        if (state.pending.isNotEmpty()) {
            Column(Modifier.testTag(BalanceTags.PENDING)) { FormSections(listOf(pendingSection(state, actions, ::requester))) }
        }
        if (state.former.isNotEmpty()) {
            Column(Modifier.testTag(BalanceTags.FORMER)) { FormSections(listOf(formerSection(state))) }
        }
        if (state.notes.isNotEmpty()) FormSections(listOf(notesSection(state, actions)))
        if (state.history.isNotEmpty()) {
            Column(Modifier.testTag(BalanceTags.HISTORY)) { FormSections(listOf(historySection(state, actions, ::requester))) }
        }
        BalancesFooterText(state)
        Spacer(Modifier.height(32.dp))
    }
}

// Summary (§9.3 item 1)

@Composable
private fun summarySection(state: BalancesState): FormSection {
    val colors = ClearlistTheme.colors
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    rows +=
        { position ->
            FormRow(
                position,
                Modifier
                    .testTag(BalanceTags.SUMMARY)
                    .semantics(mergeDescendants = true) {
                        heading()
                        contentDescription = state.summary.joinToString(", ")
                    },
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (line in state.summary) {
                        BasicText(line, style = billText(AppTextStyle.TITLE3, colors.text, FontWeight.SemiBold))
                    }
                }
            }
        }
    state.total?.let { total ->
        rows +=
            { position ->
                FormRow(position, Modifier.testTag(BalanceTags.TOTAL).semantics(mergeDescendants = true) { heading() }) {
                    BasicText(total, Modifier.weight(1f), style = billText(AppTextStyle.SUBHEADLINE, formSecondaryText()))
                }
            }
    }
    return FormSection(null, rows)
}

// Settle Up (§9.3 item 2)

@Composable
private fun settleSection(
    state: BalancesState,
    actions: BalancesActions,
): FormSection {
    val colors = ClearlistTheme.colors
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    if (state.settleRows.isEmpty()) {
        rows +=
            { position ->
                FormRow(position, Modifier.testTag(BalanceTags.SETTLED)) {
                    BasicText(BalanceText.EVERYONE_SETTLED, style = formBody(formSecondaryText()))
                }
            }
    } else {
        for (entry in state.settleRows) rows += { position -> SettleRow(entry, position, actions) }
    }
    return FormSection(stringResource(R.string.balances_settle_up), rows)
}

@Composable
private fun SettleRow(
    entry: SettleRowUi,
    position: FormRowPosition,
    actions: BalancesActions,
) {
    val colors = ClearlistTheme.colors
    val settleUp = stringResource(R.string.balances_settle_up_action)
    val settleUpLabel = stringResource(R.string.balances_settle_up_label, entry.text)
    FormRow(position) {
        Column(
            Modifier
                .weight(1f)
                .testTag(entry.transferTag)
                // A tap anywhere on the row still settles, for sighted people; it adds no action or role to what TalkBack hears.
                .then(
                    if (entry.canSettle) {
                        Modifier.pointerInput(entry.row) { detectTapGestures { actions.onSettle(entry.row) } }
                    } else {
                        Modifier
                    },
                )
                // Plain text for TalkBack: the pill beside it is the one control for settling, so one debt is one focus stop plus
                // one button, and voice access hears each button by its debt (iOS :388-414).
                .clearAndSetSemantics { contentDescription = entry.label },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BasicText(entry.text, style = billText(AppTextStyle.BODY, colors.text, FontWeight.SemiBold))
            entry.converted?.let { BasicText(it, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary)) }
            if (entry.left) BasicText(BalanceText.LEFT_THE_LIST, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary))
            entry.waiting?.let { BasicText(it, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary)) }
        }
        if (entry.canSettle) {
            Spacer(Modifier.width(12.dp))
            PillButton(settleUp, Modifier.testTag(entry.settleTag), prominent = false, description = settleUpLabel) {
                actions.onSettle(entry.row)
            }
        }
    }
}

// Waiting to Be Confirmed (§3.5, §9.3)

@Composable
private fun pendingSection(
    state: BalancesState,
    actions: BalancesActions,
    requester: (UUID) -> BringIntoViewRequester,
): FormSection {
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    for (entry in state.pending) rows += { position -> PendingRow(entry, position, actions, requester(entry.payment.id)) }
    return FormSection(stringResource(R.string.balances_pending_title), rows)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingRow(
    entry: PendingRowUi,
    position: FormRowPosition,
    actions: BalancesActions,
    requester: BringIntoViewRequester,
) {
    val colors = ClearlistTheme.colors
    val payment = entry.payment
    val confirm = stringResource(R.string.balances_confirm)
    val cancelPayment = stringResource(R.string.balances_cancel_payment)
    val dismiss = stringResource(R.string.balances_declined_dismiss)
    FormRow(position, Modifier.bringIntoViewRequester(requester)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(
                Modifier
                    .testTag(BalanceTags.pending(entry.index))
                    .clearAndSetSemantics {
                        contentDescription = entry.label
                        // The row's actions by name, as it shows them (§9.9); the buttons stay elements of their own too.
                        val named = mutableListOf<CustomAccessibilityAction>()
                        if (payment.canConfirm) {
                            named +=
                                CustomAccessibilityAction(confirm) {
                                    actions.confirm(payment)
                                    true
                                }
                            named +=
                                CustomAccessibilityAction(payment.declineLabel) {
                                    actions.askDecline(payment)
                                    true
                                }
                        }
                        if (payment.canCancel) {
                            named +=
                                CustomAccessibilityAction(cancelPayment) {
                                    actions.askCancel(payment)
                                    true
                                }
                        }
                        if (payment.canDismiss) {
                            named +=
                                CustomAccessibilityAction(dismiss) {
                                    actions.dismissDeclined(payment)
                                    true
                                }
                        }
                        if (named.isNotEmpty()) customActions = named
                    },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                BasicText(payment.text, style = billText(AppTextStyle.BODY, colors.text, FontWeight.SemiBold))
                entry.dateText?.let { BasicText(it, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary)) }
            }
            // Wraps when the text is too large for the buttons to sit side by side.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (payment.canConfirm) {
                    PillButton(confirm, Modifier.testTag(BalanceTags.pendingConfirm(entry.index)), prominent = true) {
                        actions.confirm(payment)
                    }
                    PillButton(payment.declineLabel, Modifier.testTag(BalanceTags.pendingDecline(entry.index)), prominent = false) {
                        actions.askDecline(payment)
                    }
                }
                if (payment.canCancel) {
                    PillButton(cancelPayment, Modifier.testTag(BalanceTags.pendingCancel(entry.index)), prominent = false) {
                        actions.askCancel(payment)
                    }
                }
                if (payment.canDismiss) {
                    PillButton(dismiss, Modifier.testTag(BalanceTags.declinedDismiss(entry.index)), prominent = false) {
                        actions.dismissDeclined(payment)
                    }
                }
            }
        }
    }
}

// Former members, notes, history (§9.3 items 3-5)

@Composable
private fun formerSection(state: BalancesState): FormSection {
    val rows =
        state.former.map { text ->
            @Composable { position: FormRowPosition ->
                FormRow(position) { BasicText(text, style = formBody(ClearlistTheme.colors.text)) }
            }
        }
    return FormSection(stringResource(R.string.balances_former_title), rows, footer = BalanceText.FORMER_FOOTER)
}

@Composable
private fun notesSection(
    state: BalancesState,
    actions: BalancesActions,
): FormSection {
    val colors = ClearlistTheme.colors
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    rows +=
        { position ->
            FormRow(position, Modifier.testTag(BalanceTags.NOTES).semantics(mergeDescendants = true) {}) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (note in state.notes) BasicText(note, style = billText(AppTextStyle.SUBHEADLINE, colors.text))
                }
            }
        }
    rows +=
        { position ->
            FormRow(position, Modifier.testTag(BalanceTags.SHOW_BILLS).clickable(role = Role.Button, onClick = actions.onShowBills)) {
                BasicText(stringResource(R.string.balances_show_bills), style = formBody(colors.accent))
            }
        }
    return FormSection(null, rows)
}

@Composable
private fun historySection(
    state: BalancesState,
    actions: BalancesActions,
    requester: (UUID) -> BringIntoViewRequester,
): FormSection {
    val rows =
        state.history.map { entry ->
            @Composable { position: FormRowPosition -> HistoryRow(entry, position, actions, requester(entry.settlement.id)) }
        }
    return FormSection(stringResource(R.string.balances_history_title), rows)
}

@Composable
private fun HistoryRow(
    entry: HistoryRowUi,
    position: FormRowPosition,
    actions: BalancesActions,
    requester: BringIntoViewRequester,
) {
    val colors = ClearlistTheme.colors
    val remove = stringResource(R.string.balances_remove_payment)
    SwipeActionsRow(
        Modifier.testTag(BalanceTags.payment(entry.index)).bringIntoViewRequester(requester),
        // Remove Payment only when allowed: no action at all otherwise (§9.9).
        trailing =
            if (entry.canRemove) {
                listOf(SwipeAction(remove, "trash", ClearlistTheme.tokens.system.red) { actions.askRemove(entry.payment) })
            } else {
                emptyList()
            },
        contentDescription = entry.label,
    ) {
        FormRow(position) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(entry.text, style = billText(AppTextStyle.BODY, colors.text))
                if (entry.second.isNotEmpty()) {
                    BasicText(entry.second, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary))
                }
            }
        }
    }
}

// Footer (§9.3 item 6)

@Composable
private fun BalancesFooterText(state: BalancesState) {
    val color = formSecondaryText()
    val style = billText(AppTextStyle.FOOTNOTE, color)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp).padding(top = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.testTag(BalanceTags.COMPLIANCE).semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BillSymbol("info.circle", 13f, color)
            BasicText(state.context?.compliance ?: BalanceText.COMPLIANCE, style = style)
        }
        state.footer.rates?.let { BasicText(it, Modifier.testTag(BalanceTags.RATES), style = style) }
        state.footer.noRate?.let { BasicText(it, style = style) }
        if (state.footer.offline) BasicText(stringResource(R.string.balances_offline), Modifier.testTag(BalanceTags.OFFLINE), style = style)
    }
}

/**
 * The payment toast (iOS `ToastBar` in ViewsBalancesView.swift `toastView`; `balances-toast`, `balances-undo`), drawn as the app's one
 * toast ([com.mwbm.clearlist.core.designsystem.component.UndoBar]'s look): a tick, the message, and Undo in the brand colour while
 * the payment can be undone, on a floating surface card. TalkBack hears "… Undo available.", as VoiceOver does.
 */
@Composable
private fun BalancesToast(
    toast: PaymentToast,
    onUndo: (PaymentToast) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(16.dp)
    val canUndo = toast.undo != null
    val announcement = stringResource(DesignR.string.undo_available, toast.message)
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .dropShadow(shape, Shadow(radius = 12.dp, color = Color.Black.copy(alpha = 0.15f), offset = DpOffset(0.dp, 4.dp)))
            .background(colors.surface, shape)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
            .heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("checkmark.circle.fill", AppFont.size(tokens.style, AppTextStyle.BODY), colors.textSecondary)
        BasicText(
            toast.message,
            Modifier.weight(1f).testTag(BalanceTags.TOAST).semantics {
                if (canUndo) contentDescription = announcement
                liveRegion = LiveRegionMode.Polite
            },
            style = billText(AppTextStyle.SUBHEADLINE, colors.text, FontWeight.Medium),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (canUndo) {
            // SwiftUI's Spacer(minLength: 8) before the button, inside HStack(spacing: 12).
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .defaultMinSize(minWidth = MinTouch, minHeight = MinTouch)
                    .clip(RoundedCornerShape(10.dp))
                    .testTag(BalanceTags.UNDO)
                    .clickable(role = Role.Button) { onUndo(toast) },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(stringResource(R.string.balances_undo), style = billText(AppTextStyle.SUBHEADLINE, tokens.brand, FontWeight.Bold))
            }
        }
    }
}

// The alerts: the recipient's prompt (§9.10), "Tell Sam you haven't received it?", Cancel Payment, Remove Payment, and a refusal

@Composable
private fun BalancesAlerts(
    state: BalancesState,
    actions: BalancesActions,
) {
    val red = ClearlistTheme.tokens.system.red
    state.prompt?.let { row ->
        Prompt(
            row.text,
            onDismiss = actions.promptLater,
            buttons = {
                PromptButton(stringResource(R.string.prompt_later), actions.promptLater, Modifier.testTag(BalanceTags.PROMPT_LATER))
                PromptButton(row.declineLabel, { actions.askDecline(row) }, Modifier.testTag(BalanceTags.PROMPT_DECLINE))
                PromptButton(
                    stringResource(R.string.balances_confirm),
                    { actions.confirm(row) },
                    Modifier.testTag(BalanceTags.PROMPT_CONFIRM),
                    bold = true,
                )
            },
        ) { PromptMessage(row.promptMessage) }
    }
    state.declining?.let { row ->
        Prompt(
            row.declineTitle,
            onDismiss = actions.dismissDecline,
            buttons = {
                PromptButton(stringResource(R.string.bill_cancel), actions.dismissDecline)
                PromptButton(row.declineButton, { actions.decline(row) }, color = red)
            },
        ) { PromptMessage(stringResource(R.string.balances_decline_message)) }
    }
    state.cancelling?.let { row ->
        Prompt(
            stringResource(R.string.balances_cancel_title),
            onDismiss = actions.dismissCancel,
            buttons = {
                PromptButton(stringResource(R.string.balances_keep), actions.dismissCancel, bold = true)
                PromptButton(stringResource(R.string.balances_cancel_payment), { actions.cancel(row) }, color = red)
            },
        ) { PromptMessage(stringResource(R.string.balances_cancel_message, row.confirmerName)) }
    }
    state.removing?.let { payment ->
        Prompt(
            stringResource(if (payment.size > 1) R.string.balances_remove_title_many else R.string.balances_remove_title),
            onDismiss = actions.dismissRemove,
            buttons = {
                PromptButton(stringResource(R.string.bill_cancel), actions.dismissRemove, bold = true)
                PromptButton(stringResource(R.string.balances_remove), { actions.remove(payment) }, color = red)
            },
        ) { PromptMessage(stringResource(R.string.balances_remove_message)) }
    }
    state.error?.let { message ->
        Prompt(
            stringResource(R.string.balances_error_title),
            onDismiss = actions.dismissError,
            buttons = { PromptButton(stringResource(R.string.bill_ok), actions.dismissError, bold = true) },
        ) { PromptMessage(message) }
    }
}

/**
 * SwiftUI's `.bordered` (a field-coloured capsule in the accent) or `.borderedProminent` (an accent capsule): a text button that
 * is at least 48 tall (Android's minimum tap target).
 */
@Composable
internal fun PillButton(
    text: String,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
    enabled: Boolean = true,
    /** What a screen reader says instead of [text], when the visible words need their subject. */
    description: String? = null,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val shape = RoundedCornerShape(50)
    val fill = if (prominent) colors.accentFill else colors.field
    val ink = if (prominent) colors.onAccentFill else colors.accent
    Box(
        modifier
            .defaultMinSize(minHeight = 48.dp)
            .background(fill.let { if (enabled) it else it.copy(alpha = 0.4f) }, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { if (description != null) contentDescription = description }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text,
            style = billText(AppTextStyle.SUBHEADLINE, ink.let { if (enabled) it else it.copy(alpha = 0.6f) }, FontWeight.SemiBold),
        )
    }
}
