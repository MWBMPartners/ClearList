package com.mwbm.clearlist.feature.bills

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.feature.listdetail.BillListName
import com.mwbm.clearlist.feature.receipts.BillReview
import com.mwbm.clearlist.feature.receipts.ReceiptScanner
import com.mwbm.clearlist.feature.receipts.ScanPurpose
import java.util.UUID

// A list's bills, or every personal bill (holiday plan M7, docs/plans/designs/M7-bills.md §5.6): each with its date, total and
// where the device's user stands, newest first. Scan Bill and Add Bill start new ones. iOS: ViewsBillsListView.swift.

/**
 * Scan Bill (iOS `ReceiptScannerView(targetList:, purpose: .bill, onBillSaved:)`): the camera, whose review is the bill editor.
 * [onBillSaved] gets the saved bill; the scanner then closes ([onDismiss]).
 */
@Composable
public fun BillScanner(
    scope: BillScope,
    onDismiss: () -> Unit,
    onBillSaved: (BillRef) -> Unit = {},
) {
    ReceiptScanner(
        onDismiss = onDismiss,
        targetListId = scope.listId,
        review = null,
        purpose = ScanPurpose.BILL,
        billReview =
            BillReview { draft, aiFallbackMessage, done ->
                BillEditorHost(
                    BillEditorRequest.New(draft, scope, aiFallbackMessage),
                    onCancel = done,
                    onSaved = onBillSaved,
                    onSavedClose = done,
                )
            },
    )
}

/**
 * A list's bills as a sheet (iOS `BillsListView(scope: .list(list))`): a bill pushes its claim screen inside the sheet; Scan Bill
 * and Add Bill open a new bill's scanner or editor, and the saved bill's claim screen opens once they close.
 */
@Composable
public fun BillsSheet(
    scope: BillScope,
    onDismiss: () -> Unit,
    /** A trip screen's scope (seams review S1; iOS `BillsListView.Scope.trip`): its bills are listed by list, new ones go on [scope]'s. */
    tripLists: List<BillListName> = emptyList(),
    /** The trip's root, whose whole tree Balances adds up (iOS `.trip(rootID: node.treeRootID)`); null on a plain list. */
    tripRoot: UUID? = null,
) {
    val owner = rememberBillShowing()
    val viewModel =
        hiltViewModel<BillsListViewModel, BillsListViewModel.Factory>(owner, key = "bills") {
            it.create(if (tripLists.isEmpty()) BillsScope.OfList(scope) else BillsScope.OfTrip(scope, tripLists))
        }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var pushed by rememberSaveable { mutableStateOf<String?>(null) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var showManual by rememberSaveable { mutableStateOf(false) }
    var showExpense by rememberSaveable { mutableStateOf(false) }
    var showBalances by rememberSaveable { mutableStateOf(false) }
    var showRecurring by rememberSaveable { mutableStateOf(false) }
    val gate = hiltViewModel<BalancesGateViewModel>(owner, key = "balances-gate")
    val balancesAvailable by gate.available.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.shown() }
    LaunchedEffect(pushed, opened, showScanner, showManual, showExpense, showBalances, showRecurring) {
        viewModel.setScreenOver(
            pushed != null || opened != null || showScanner || showManual || showExpense || showBalances || showRecurring,
        )
    }
    // A screen that is gone leaves refusals for the next one (iOS keeps `lastError` until a bill screen appears).
    DisposableEffect(viewModel) {
        viewModel.setShowing(true)
        onDispose { viewModel.setShowing(false) }
    }
    val openPending = {
        pending?.let { opened = it }
        pending = null
    }
    val pushedRef = pushed?.let(BillRef::decode)
    BackHandler(enabled = pushedRef != null || showRecurring) {
        if (showRecurring) showRecurring = false else pushed = null
    }
    val shared = scope.shared
    val listId = scope.listId
    // More (iOS `moreMenu`, ViewsBillsListView.swift:219-243): Add Expense where bills can be started (a shared list once the server has
    // balances), Balances, and Recurring Bills on a shared list that isn't in a trip.
    val more =
        BillsMore(
            addExpense = state.canCreate && (!shared || balancesAvailable == true),
            recurring = shared && tripLists.isEmpty() && listId != null && balancesAvailable == true,
            onAddExpense = { showExpense = true },
            onBalances = { showBalances = true },
            onRecurring = { showRecurring = true },
        )
    BillSheet(onDismiss) { close ->
        if (showRecurring && listId != null) {
            RecurringBillsPage(listId) { showRecurring = false }
        } else if (pushedRef != null) {
            BillClaimEmbedded(pushedRef) { pushed = null }
        } else {
            BillsPage(
                state,
                title = stringResource(R.string.bills_title),
                leading = {},
                onOpen = { pushed = it.encode() },
                onScan = { showScanner = true },
                onAdd = { showManual = true },
                onDelete = viewModel::delete,
                onDismissError = viewModel::dismissError,
                more = more,
                done = {
                    SheetButton(
                        stringResource(R.string.bill_done),
                        barButtonText(),
                        Modifier.testTag(BillTags.BILLS_DONE),
                        onClick = close,
                    )
                },
            )
        }
    }
    if (showScanner) {
        BillScanner(scope, onDismiss = {
            showScanner = false
            openPending()
        }, onBillSaved = { pending = it.encode() })
    }
    if (showManual) {
        BillEditorSheet(
            BillEditorRequest.New(BillDraft(currency = ""), scope),
            onDismiss = {
                showManual = false
                openPending()
            },
            onSaved = { pending = it.encode() },
        )
    }
    if (showExpense) QuickExpenseSheet(QuickExpenseRequest(listId, shared), onDismiss = { showExpense = false })
    if (showBalances) {
        when {
            tripRoot != null -> TripBalancesSheet(tripRoot, shared, onDismiss = { showBalances = false })
            listId != null -> BalancesSheet(BalanceScope.list(listId, shared), onDismiss = { showBalances = false })
            else -> BalancesSheet(BalanceScope.Unlisted, onDismiss = { showBalances = false })
        }
    }
    opened?.let(BillRef::decode)?.let { ref -> BillClaimSheet(ref) { opened = null } }
}

/** Every personal bill, pushed from Receipts (iOS `BillsListView(scope: .personal)`). */
@Composable
public fun PersonalBillsScreen(onBack: () -> Unit) {
    val owner = rememberBillShowing()
    val viewModel = hiltViewModel<BillsListViewModel, BillsListViewModel.Factory>(owner, key = "bills") { it.create(BillsScope.Personal) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) {
        viewModel.setShowing(true)
        onDispose { viewModel.setShowing(false) }
    }
    var pushed by rememberSaveable { mutableStateOf<String?>(null) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var showManual by rememberSaveable { mutableStateOf(false) }
    var showExpense by rememberSaveable { mutableStateOf(false) }
    var showBalances by rememberSaveable { mutableStateOf(false) }
    val scope = BillScope(null, false)
    val pushedRef = pushed?.let(BillRef::decode)
    BackHandler { if (pushedRef != null) pushed = null else onBack() }
    // The personal scope's More menu holds Add Expense (an unlisted personal expense) and Balances (iOS `.unlisted`).
    val more = BillsMore(true, false, { showExpense = true }, { showBalances = true }, {})
    Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
        if (pushedRef != null) {
            BillClaimEmbedded(pushedRef) { pushed = null }
        } else {
            BillsPage(
                state,
                title = stringResource(R.string.bills_title),
                leading = { BarIconButton("chevron.left", stringResource(R.string.bills_back_receipts), onBack) },
                onOpen = { pushed = it.encode() },
                onScan = { showScanner = true },
                onAdd = { showManual = true },
                onDelete = viewModel::delete,
                onDismissError = viewModel::dismissError,
                more = more,
            )
        }
    }
    val openPending = {
        pending?.let { opened = it }
        pending = null
    }
    if (showScanner) {
        BillScanner(scope, onDismiss = {
            showScanner = false
            openPending()
        }, onBillSaved = { pending = it.encode() })
    }
    if (showManual) {
        BillEditorSheet(
            BillEditorRequest.New(BillDraft(currency = ""), scope),
            onDismiss = {
                showManual = false
                openPending()
            },
            onSaved = { pending = it.encode() },
        )
    }
    if (showExpense) QuickExpenseSheet(QuickExpenseRequest(null, false), onDismiss = { showExpense = false })
    if (showBalances) BalancesSheet(BalanceScope.Unlisted, onDismiss = { showBalances = false })
    opened?.let(BillRef::decode)?.let { ref -> BillClaimSheet(ref) { opened = null } }
}

/**
 * The bills page for [state]: its bar, the rows or the empty state, and the delete alert and the refusal alert over them.
 * [leading] is Back when pushed; a sheet's [done] goes last on the trailing side, as iOS's `.confirmationAction`.
 */
@Composable
internal fun BillsPage(
    state: BillsListState,
    title: String,
    leading: @Composable () -> Unit,
    onOpen: (BillRef) -> Unit,
    onScan: () -> Unit,
    onAdd: () -> Unit,
    onDelete: (UUID) -> Unit,
    onDismissError: () -> Unit,
    initialDeleting: String? = null,
    more: BillsMore? = null,
    initialMoreOpen: Boolean = false,
    done: (@Composable () -> Unit)? = null,
) {
    val colors = ClearlistTheme.colors
    val sentences = rememberBillSentences()
    val names = sentences.names(state.members, state.myUserId)
    var deleting by rememberSaveable { mutableStateOf(initialDeleting) }
    Column(Modifier.fillMaxSize()) {
        SheetBar(
            title,
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = leading,
            trailing = {
                if (state.canCreate || more != null || done != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (state.canCreate) {
                            BarIconButton("camera.fill", stringResource(R.string.bills_scan), onScan, Modifier.testTag(BillTags.BILLS_SCAN))
                            BarIconButton("plus", stringResource(R.string.bills_add), onAdd, Modifier.testTag(BillTags.BILLS_ADD))
                        }
                        if (more != null) BillsMoreMenu(more, initialMoreOpen)
                        done?.invoke()
                    }
                }
            },
        )
        if (state.loaded && state.rows.isEmpty()) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(32.dp)
                    .testTag(BillTags.BILLS_EMPTY),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BillSymbol("person.2", 40f, colors.textSecondary)
                BasicText(
                    stringResource(R.string.bills_empty_title),
                    Modifier.padding(top = 12.dp),
                    style = billText(AppTextStyle.TITLE3, colors.text, FontWeight.SemiBold),
                )
                BasicText(
                    stringResource(R.string.bills_empty_message),
                    Modifier.padding(top = 4.dp),
                    style =
                        billText(
                            AppTextStyle.SUBHEADLINE,
                            colors.textSecondary,
                        ).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                )
            }
        } else {
            LazyColumn(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding =
                    androidx.compose.foundation.layout
                        .PaddingValues(16.dp),
            ) {
                if (state.sections.isEmpty()) {
                    items(state.rows, key = { it.bill.id }) { row ->
                        BillRowItem(row, names, sentences, onOpen, askDelete = { deleting = it.toString() })
                    }
                } else {
                    // A trip screen's: a section per list, headed by its name (iOS `Section { … } header: { Text(section.list.name) }`).
                    for (section in state.sections) {
                        item(key = "section-${section.listId}") {
                            BasicText(
                                section.title,
                                Modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() },
                                style = billText(AppTextStyle.BODY, colors.text),
                            )
                        }
                        items(section.rows, key = { it.bill.id }) { row ->
                            BillRowItem(row, names, sentences, onOpen, askDelete = { deleting = it.toString() })
                        }
                    }
                }
            }
        }
        NavigationBarClearance()
    }
    deleting?.let { id ->
        val shared =
            state.rows
                .firstOrNull { it.bill.id.toString() == id }
                ?.ref
                ?.isShared == true
        Prompt(
            stringResource(R.string.bill_delete_title),
            onDismiss = { deleting = null },
            buttons = {
                PromptButton(stringResource(R.string.bill_cancel), { deleting = null })
                PromptButton(stringResource(R.string.bill_delete), {
                    deleting = null
                    onDelete(UUID.fromString(id))
                }, color = ClearlistTheme.tokens.system.red)
            },
        ) { PromptMessage(stringResource(if (shared) R.string.bill_delete_shared else R.string.bill_delete_personal)) }
    }
    state.errorMessage?.let { message ->
        Prompt(
            stringResource(R.string.bill_change_failed),
            onDismiss = onDismissError,
            buttons = { PromptButton(stringResource(R.string.bill_ok), onDismissError, bold = true) },
        ) { PromptMessage(message) }
    }
}

@Composable
private fun BillRowItem(
    row: BillRow,
    names: com.mwbm.clearlist.core.featureslogic.BillNames,
    sentences: BillSentences,
    onOpen: (BillRef) -> Unit,
    askDelete: (UUID) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val bill = row.bill
    val result = bill.result
    val title = bill.merchant ?: stringResource(R.string.bill_untitled)
    val closed = stringResource(R.string.bills_row_closed)
    val parts =
        listOfNotNull(
            sentences.dateText(bill.billDate),
            result?.let { sentences.money(it.total, bill.currency) },
            sentences.position(bill, result, row.me, names),
        )
    val subtitle = (parts + if (bill.isOpen) emptyList() else listOf(closed)).joinToString(" · ")
    val shape = RoundedCornerShape(ClearlistTheme.metrics.cardRadius)
    SwipeActionsRow(
        // The tag is on the row's merged, clickable node (iOS tags the Button), so a test finds it and taps it.
        modifier = Modifier.testTag(BillTags.row(title)),
        trailing =
            if (row.manages) {
                listOf(SwipeAction(stringResource(R.string.bill_delete), "trash", ClearlistTheme.tokens.system.red) { askDelete(bill.id) })
            } else {
                emptyList()
            },
        onClick = { onOpen(row.ref) },
        contentDescription = "$title, $subtitle",
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                // The row's label above has the words: TalkBack reads them once (iOS `.accessibilityElement(children: .ignore)`).
                .clearAndSetSemantics {}
                .background(colors.surface, shape)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(title, style = billText(AppTextStyle.BODY, colors.text, FontWeight.SemiBold))
                BasicText(subtitle, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary))
            }
            BillSymbol("chevron.forward", 13f, colors.textTertiary)
        }
    }
}

/** What the bills screen's More menu offers (iOS `moreMenu`, ViewsBillsListView.swift:219-243). */
internal class BillsMore(
    val addExpense: Boolean,
    val recurring: Boolean,
    val onAddExpense: () -> Unit,
    val onBalances: () -> Unit,
    val onRecurring: () -> Unit,
)

/** More: Add Expense, Balances and Recurring Bills (`bills-more`, `bills-add-expense`, `bills-balances`, `bills-recurring`). */
@Composable
private fun BillsMoreMenu(
    more: BillsMore,
    initialOpen: Boolean,
) {
    var open by remember { mutableStateOf(initialOpen) }
    Box {
        BarIconButton("ellipsis.circle", stringResource(R.string.bills_more), { open = true }, Modifier.testTag(BalanceTags.BILLS_MORE))
        ContextMenu(
            expanded = open,
            onDismiss = { open = false },
            entries =
                buildList {
                    if (more.addExpense) {
                        add(
                            MenuEntry(
                                stringResource(R.string.expense_new_menu),
                                "plus.circle",
                                tag = BalanceTags.BILLS_ADD_EXPENSE,
                            ) { more.onAddExpense() },
                        )
                    }
                    add(
                        MenuEntry(stringResource(R.string.balances_title), "arrow.left.arrow.right", tag = BalanceTags.BILLS_BALANCES) {
                            more.onBalances()
                        },
                    )
                    if (more.recurring) {
                        add(
                            MenuEntry(
                                stringResource(R.string.recurring_title),
                                "repeat",
                                tag = BalanceTags.BILLS_RECURRING,
                            ) { more.onRecurring() },
                        )
                    }
                },
        )
    }
}
