package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.StyleProgressBar
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillRowContext
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillText
import com.mwbm.clearlist.core.featureslogic.offersSplitTheRest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

// The claim screen (holiday plan M7, docs/plans/designs/M7-bills.md §5.5): a bill's lines to tap what you had, how much is still
// unclaimed, and your total with its breakdown. Managers claim for anyone, edit, close and delete. Every change goes through the
// bill's store, which refuses what the rules refuse; the reason shows as a toast. iOS: ViewsBillClaimView.swift.

/** What the claim screen's controls do. */
@Immutable
internal class BillClaimActions(
    val tap: (UUID) -> Unit = {},
    val claimAll: (UUID) -> Unit = {},
    val claimPart: (UUID, Long) -> Unit = { _, _ -> },
    val unclaim: (UUID) -> Unit = {},
    /** "I didn't have any" for the claiming-for person: the line, and whether it is on now (M9.10). */
    val toggleNone: (line: UUID, isOn: Boolean) -> Unit = { _, _ -> },
    val increment: (UUID) -> Unit = {},
    val decrement: (UUID) -> Unit = {},
    val shareAmong: (line: UUID, group: List<UUID>) -> Unit = { _, _ -> },
    val removeLine: (UUID) -> Unit = {},
    val saveLine: (original: BillSnapshot.Line, edited: BillSnapshot.Line) -> Unit = { _, _ -> },
    val splitRest: () -> Unit = {},
    val close: () -> Unit = {},
    val reopen: () -> Unit = {},
    val delete: () -> Unit = {},
    val setClaimingFor: (UUID?) -> Unit = {},
    val setSheetsOpen: (Boolean) -> Unit = {},
    val setAlertSheetOpen: (Boolean) -> Unit = {},
    val setShowing: (Boolean) -> Unit = {},
    val dismissAlert: () -> Unit = {},
    val shown: () -> Unit = {},
)

/**
 * The claim screen as a sheet (iOS `BillClaimView(ref:)` presented with its own NavigationStack and Done): its view model
 * lives as long as this showing does. [editor] shows the editor over it for Edit Bill.
 */
@Composable
public fun BillClaimSheet(
    ref: BillRef,
    onDismiss: () -> Unit,
) {
    val owner = rememberBillShowing()
    val viewModel = hiltViewModel<BillClaimViewModel, BillClaimViewModel.Factory>(owner, key = "bill-claim") { it.create(ref) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel) { viewModel.actions() }
    BillSheet(onDismiss) { close ->
        BillClaimPage(state, actions, ref, leading = {}, leave = close, done = {
            SheetButton(stringResource(R.string.bill_done), barButtonText(), Modifier.testTag(BillTags.DONE), onClick = close)
        })
    }
}

/** The claim screen pushed inside a navigation stack (iOS `embedded: true`): a back button for Done. */
@Composable
internal fun BillClaimEmbedded(
    ref: BillRef,
    onBack: () -> Unit,
) {
    val owner = rememberBillShowing()
    val viewModel = hiltViewModel<BillClaimViewModel, BillClaimViewModel.Factory>(owner, key = "bill-claim") { it.create(ref) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel) { viewModel.actions() }
    Column(Modifier.fillMaxSize()) {
        BillClaimPage(
            state,
            actions,
            ref,
            leading = { BarIconButton("chevron.left", stringResource(R.string.bills_title), onBack) },
            onBack,
        )
    }
}

internal fun BillClaimViewModel.actions(): BillClaimActions =
    BillClaimActions(
        tap = ::tap,
        claimAll = ::claimAll,
        claimPart = ::claimPart,
        unclaim = ::unclaim,
        toggleNone = ::toggleNone,
        increment = ::increment,
        decrement = ::decrement,
        shareAmong = ::shareAmong,
        removeLine = ::removeLine,
        saveLine = ::saveLine,
        splitRest = ::splitTheRestEvenly,
        close = ::close,
        reopen = ::reopen,
        delete = ::deleteBill,
        setClaimingFor = ::setClaimingFor,
        setSheetsOpen = ::setSheetsOpen,
        setAlertSheetOpen = ::setAlertSheetOpen,
        setShowing = ::setShowing,
        dismissAlert = ::dismissAlert,
        shown = ::shown,
    )

private enum class Alert { SPLIT_REST, CLOSE, DELETE }

/**
 * The claim screen's page for [state]: its bar ([leading] is Back when pushed; a sheet's [done] goes last on the trailing side,
 * as iOS's `.confirmationAction`), the bill and, pinned below, your total card; the
 * toast, the alerts and the sheets over it. [leave] closes the screen (after Delete Bill). [editor] shows the bill editor over it
 * (Edit Bill); the default is the app's.
 */
@Composable
internal fun BillClaimPage(
    state: BillClaimState,
    actions: BillClaimActions,
    ref: BillRef,
    leading: @Composable () -> Unit,
    leave: () -> Unit,
    editor: @Composable (
        BillRef,
        onDismiss: () -> Unit,
    ) -> Unit = { editRef, onDismiss -> BillEditorSheet(BillEditorRequest.Edit(editRef), onDismiss) },
    initialAlert: String? = null,
    initialMenuOpen: Boolean = false,
    done: (@Composable () -> Unit)? = null,
) {
    LaunchedEffect(Unit) { actions.shown() }
    val sentences = rememberBillSentences()
    val colors = ClearlistTheme.colors
    val bill = state.bill
    val title = bill?.merchant ?: stringResource(R.string.bill_untitled)
    var alert by rememberSaveable { mutableStateOf(initialAlert?.let(Alert::valueOf)) }
    var lineToDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var shareAmongLine by rememberSaveable { mutableStateOf<String?>(null) }
    var editingLine by rememberSaveable { mutableStateOf<String?>(null) }
    var showTotals by rememberSaveable { mutableStateOf(false) }
    var showEditor by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(initialMenuOpen) }
    var sharing by remember { mutableStateOf(false) }
    // The editor and Edit Line explain refusals themselves (they wait); Share Among and Everyone's Totals show them as an alert.
    val sheetsOpen = showEditor || editingLine != null
    val alertSheetOpen = showTotals || shareAmongLine != null
    val setSheetsOpen by rememberUpdatedState(actions.setSheetsOpen)
    val setAlertSheetOpen by rememberUpdatedState(actions.setAlertSheetOpen)
    val setShowing by rememberUpdatedState(actions.setShowing)
    LaunchedEffect(sheetsOpen) { setSheetsOpen(sheetsOpen) }
    LaunchedEffect(alertSheetOpen) { setAlertSheetOpen(alertSheetOpen) }
    // A screen that is gone leaves refusals for the next one (iOS keeps `lastError` until a bill screen appears).
    DisposableEffect(Unit) {
        setShowing(true)
        onDispose { setShowing(false) }
    }
    val haptics = rememberClearlistHaptics()
    LaunchedEffect(state.revision) { if (state.revision > 0) haptics(ClearlistHaptic.LIGHT) }

    val names = sentences.names(state.members, state.myUserId)
    val result = bill?.result
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        SheetBar(
            title,
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = leading,
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (bill != null) {
                        Box {
                            BarIconButton(
                                "ellipsis.circle",
                                stringResource(R.string.bill_options),
                                { menuOpen = true },
                                Modifier.testTag(BillTags.MENU),
                            )
                            ContextMenu(
                                expanded = menuOpen,
                                onDismiss = {
                                    menuOpen = false
                                    sharing = false
                                },
                                entries =
                                    optionsEntries(
                                        bill,
                                        result,
                                        state.manages,
                                        ref,
                                        sharing,
                                        openSharing = { sharing = true },
                                        edit = { showEditor = true },
                                        splitRest = { alert = Alert.SPLIT_REST },
                                        totals = { showTotals = true },
                                        shareText = { result?.let { context.shareBillText(sentences.summary(bill, it, names)) } },
                                        shareImage = {
                                            result?.let {
                                                // The picture is drawn and compressed off the main thread; the sheet opens back on it.
                                                val card =
                                                    BillCardColors(
                                                        colors.surface.toArgb(),
                                                        colors.text.toArgb(),
                                                        colors.textSecondary.toArgb(),
                                                    )
                                                val summary = sentences.summary(bill, it, names)
                                                scope.launch {
                                                    val file =
                                                        withContext(Dispatchers.Default) { context.writeBillImage(summary, card, bill.id) }
                                                    context.shareBillImage(file)
                                                }
                                            }
                                        },
                                        close = {
                                            if (result != null && result.unclaimed.total > 0) alert = Alert.CLOSE else actions.close()
                                        },
                                        reopen = actions.reopen,
                                        delete = { alert = Alert.DELETE },
                                    ),
                                closesOnPick = { it.tag != SHARE_MENU_TAG },
                            )
                        }
                    }
                    done?.invoke()
                }
            },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (bill == null) {
                NotAvailable(state.loaded)
            } else {
                BillContent(state, bill, result, names, sentences, actions, ref) { line, what ->
                    when (what) {
                        LineAsk.SHARE -> shareAmongLine = line.toString()
                        LineAsk.EDIT -> editingLine = line.toString()
                        LineAsk.DELETE -> lineToDelete = line.toString()
                    }
                }
            }
            state.toast?.let { Toast(it, Modifier.align(Alignment.BottomCenter)) }
        }
        if (bill != null && result != null) TotalCard(state, bill, result, names, sentences)
        NavigationBarClearance()
    }

    if (bill != null) {
        val unclaimed = sentences.money(result?.unclaimed?.total ?: 0L, bill.currency)
        when (alert) {
            Alert.SPLIT_REST ->
                Prompt(
                    stringResource(R.string.bill_split_rest_title),
                    onDismiss = { alert = null },
                    buttons = {
                        PromptButton(stringResource(R.string.bill_cancel), { alert = null })
                        PromptButton(stringResource(R.string.bill_split_evenly), {
                            alert = null
                            actions.splitRest()
                        }, bold = true)
                    },
                ) { PromptMessage(sentences.splitRestMessage(bill, result)) }
            Alert.CLOSE ->
                Prompt(
                    stringResource(R.string.bill_close_title),
                    onDismiss = { alert = null },
                    buttons = {
                        PromptButton(stringResource(R.string.bill_cancel), { alert = null })
                        PromptButton(stringResource(R.string.bill_close), {
                            alert = null
                            actions.close()
                        }, bold = true)
                    },
                ) { PromptMessage(stringResource(R.string.bill_close_message, unclaimed)) }
            Alert.DELETE ->
                Prompt(
                    stringResource(R.string.bill_delete_title),
                    onDismiss = { alert = null },
                    buttons = {
                        PromptButton(stringResource(R.string.bill_cancel), { alert = null })
                        PromptButton(
                            stringResource(R.string.bill_delete),
                            {
                                alert = null
                                actions.delete()
                                leave()
                            },
                            color = ClearlistTheme.tokens.system.red,
                        )
                    },
                ) { PromptMessage(stringResource(if (ref.isShared) R.string.bill_delete_shared else R.string.bill_delete_personal)) }
            null -> Unit
        }
        lineToDelete?.let { id ->
            Prompt(
                stringResource(R.string.bill_delete_line_title),
                onDismiss = { lineToDelete = null },
                buttons = {
                    PromptButton(stringResource(R.string.bill_cancel), { lineToDelete = null })
                    PromptButton(
                        stringResource(R.string.bill_delete_line),
                        {
                            lineToDelete = null
                            actions.removeLine(UUID.fromString(id))
                        },
                        color = ClearlistTheme.tokens.system.red,
                    )
                },
            ) { PromptMessage(stringResource(R.string.bill_delete_line_message)) }
        }
        shareAmongLine?.let { id ->
            val line = bill.line(UUID.fromString(id))
            if (line != null) {
                val hadNone = BillMath.countedHadNone(bill.input)
                BillShareAmongSheet(
                    alert = state.alert,
                    onDismissAlert = actions.dismissAlert,
                    lineName = line.name,
                    people =
                        names.ordered(bill).map {
                            ShareAmongPerson(it.id, names.name(it), it.isGuest, hadNone = it.id in (hadNone[line.id] ?: emptySet()))
                        },
                    preselected = state.claimingFor ?: state.myParticipantId,
                    onShare = { group -> actions.shareAmong(line.id, group) },
                    onDismiss = { shareAmongLine = null },
                )
            }
        }
        editingLine?.let { id ->
            val line = bill.line(UUID.fromString(id))
            if (line != null) {
                BillEditLineSheet(line, bill.currency, onSave = { edited -> actions.saveLine(line, edited) }, onDismiss = {
                    editingLine =
                        null
                })
            }
        }
        if (showTotals) {
            BillTotalsSheet(
                bill,
                names,
                sentences,
                onDismiss = { showTotals = false },
                alert = state.alert,
                onDismissAlert = actions.dismissAlert,
            )
        }
        if (showEditor) {
            if (bill.source == BillSource.EXPENSE) {
                QuickExpenseSheet(QuickExpenseRequest(ref.listId, ref.isShared, ref), onDismiss = { showEditor = false })
            } else {
                editor(ref) { showEditor = false }
            }
        }
    }
}

private enum class LineAsk { SHARE, EDIT, DELETE }

private const val SHARE_MENU_TAG = "bill-share-summary"

/** The bar menu (iOS `optionsMenu`, :241-300). */
@Composable
private fun optionsEntries(
    bill: BillSnapshot,
    result: BillMath.Result?,
    manages: Boolean,
    ref: BillRef,
    inShare: Boolean,
    openSharing: () -> Unit,
    edit: () -> Unit,
    splitRest: () -> Unit,
    totals: () -> Unit,
    shareText: () -> Unit,
    shareImage: () -> Unit,
    close: () -> Unit,
    reopen: () -> Unit,
    delete: () -> Unit,
): List<MenuEntry> {
    if (inShare) {
        return listOf(
            MenuEntry(stringResource(R.string.bill_share_text), "text.alignleft") { shareText() },
            MenuEntry(stringResource(R.string.bill_share_image), "photo") { shareImage() },
        )
    }
    return buildList {
        // A quick expense is edited as one, closed or not (iOS `bill-edit-expense`, ViewsBillClaimView.swift:438-443).
        if (manages && bill.source == BillSource.EXPENSE) {
            add(MenuEntry(stringResource(R.string.bill_menu_edit_expense), "pencil", tag = BalanceTags.BILL_EDIT_EXPENSE) { edit() })
        } else if (manages && bill.isOpen) {
            add(MenuEntry(stringResource(R.string.bill_menu_edit), "pencil", tag = BillTags.EDIT) { edit() })
        }
        // Offered when it would change something (M9.10: a line nobody had stays unclaimed, so unclaimed money alone isn't enough).
        if (BillText.offersSplitTheRest(bill, manages)) {
            add(MenuEntry(stringResource(R.string.bill_split_rest), "divide.circle", tag = BillTags.SPLIT_REST) { splitRest() })
        }
        add(MenuEntry(stringResource(R.string.bill_everyone), "person.2", tag = BillTags.PEOPLE) { totals() })
        if (!ref.isShared &&
            result != null
        ) {
            add(MenuEntry(stringResource(R.string.bill_share_summary), "square.and.arrow.up", tag = SHARE_MENU_TAG) { openSharing() })
        }
        if (manages) {
            if (bill.isOpen) {
                add(MenuEntry(stringResource(R.string.bill_close), "lock", tag = BillTags.CLOSE) { close() })
            } else {
                add(MenuEntry(stringResource(R.string.bill_reopen), "lock.open", tag = BillTags.REOPEN) { reopen() })
            }
            // Destructive, so last, in a section of its own (iOS `Section`).
            add(
                MenuEntry(stringResource(R.string.bill_delete), "trash", destructive = true, divided = true, tag = BillTags.DELETE) {
                    delete()
                },
            )
        }
    }
}

@Composable
private fun NotAvailable(loaded: Boolean) {
    val colors = ClearlistTheme.colors
    if (!loaded) return
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BillSymbol("person.2", 40f, colors.textSecondary)
        BasicText(
            stringResource(R.string.bill_untitled),
            Modifier.padding(top = 12.dp),
            style = billText(AppTextStyle.TITLE3, colors.text, FontWeight.SemiBold),
        )
        BasicText(
            BillStoreError.NotFound().message.orEmpty(),
            Modifier.padding(top = 4.dp),
            style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary),
        )
    }
}

/** The scrolling part: header, progress, Claiming For and the lines (iOS `content`, :124-155). */
@Composable
private fun BillContent(
    state: BillClaimState,
    bill: BillSnapshot,
    result: BillMath.Result?,
    names: BillNames,
    sentences: BillSentences,
    actions: BillClaimActions,
    ref: BillRef,
    ask: (UUID, LineAsk) -> Unit,
) {
    val context = remember(bill, names) { BillRowContext(bill, names, sentences.locale) }
    val target = state.target
    val manages = state.manages
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding =
            androidx.compose.foundation.layout
                .PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header") { Header(bill, sentences) }
        if (result != null) {
            item(key = "progress") {
                Spacer14()
                Progress(bill, result, sentences)
            }
        }
        if (manages && bill.isOpen) {
            item(key = "chips") {
                Spacer14()
                ClaimingFor(bill, names, state.myParticipantId, target, actions)
            }
        }
        item(key = "gap") { Spacer14() }
        items(bill.lines, key = { it.id }) { line ->
            val unclaimed = context.unclaimedParts(line.id)
            val mine = target?.let { context.parts(it, line.id) } ?: 0L
            val title = sentences.lineTitle(line, bill.currency)
            val total = sentences.money(line.totalMinor, bill.currency)
            val caption = context.hadNoneCaption(line.id)
            val none = context.noneState(line, target, state.canMark)
            BillLineRow(
                content =
                    BillLineContent(
                        title = title,
                        total = total,
                        claimers = context.claimers(line.id),
                        unclaimed = if (unclaimed > 0) sentences.unclaimed(unclaimed) else null,
                        hadNone = caption?.let(sentences::hadNoneCaption),
                        hadNoneIsWarning = caption?.nobodyHadThis ?: false,
                        noneToggle =
                            none?.let {
                                NoneToggle(it.isOn, it.showsCapsule, sentences.noneLabel(it), BillTags.hadNone(line.name))
                            },
                        accessibilityLabel = "$title, $total",
                        accessibilityValue = sentences.lineValue(context, line, target),
                        tag = BillTags.line(line.name),
                    ),
                isInteractive = bill.isOpen,
                highlightsUnclaimed = bill.isOpen && unclaimed > 0,
                actions =
                    BillLineActions(
                        tap = { actions.tap(line.id) },
                        claimAll = { actions.claimAll(line.id) },
                        claimPart = { divisor -> actions.claimPart(line.id, divisor) },
                        unclaim = if (mine > 0) ({ actions.unclaim(line.id) }) else null,
                        shareAmong = if (manages) ({ ask(line.id, LineAsk.SHARE) }) else null,
                        edit = if (manages) ({ ask(line.id, LineAsk.EDIT) }) else null,
                        delete = if (manages) ({ ask(line.id, LineAsk.DELETE) }) else null,
                        toggleNone = none?.let { state -> { actions.toggleNone(line.id, state.isOn) } },
                        increment = { actions.increment(line.id) },
                        decrement = { actions.decrement(line.id) },
                    ),
            )
        }
    }
}

@Composable
private fun Spacer14() {
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun Header(
    bill: BillSnapshot,
    sentences: BillSentences,
) {
    val colors = ClearlistTheme.colors
    val mode = stringResource(if (bill.mode == BillMode.ONE_PAID) R.string.bill_mode_one_paid else R.string.bill_mode_pay_at_table)
    val whenText = listOfNotNull(sentences.dateText(bill.billDate), mode).joinToString(" · ")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(whenText, style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary))
        if (!bill.isOpen) {
            Row(
                Modifier.testTag(BillTags.CLOSED).background(colors.field, CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BillSymbol("lock.fill", 13f, colors.text)
                BasicText(
                    stringResource(R.string.bill_closed_banner),
                    style = billText(AppTextStyle.FOOTNOTE, colors.text, FontWeight.SemiBold),
                )
            }
        }
        billComplianceRes(bill.source)?.let { compliance ->
            Row(
                Modifier.testTag(BillTags.COMPLIANCE),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BillSymbol("info.circle", 13f, colors.textSecondary)
                BasicText(stringResource(compliance), style = billText(AppTextStyle.FOOTNOTE, colors.textSecondary))
            }
        }
    }
}

@Composable
private fun Progress(
    bill: BillSnapshot,
    result: BillMath.Result,
    sentences: BillSentences,
) {
    val colors = ClearlistTheme.colors
    val text = sentences.progress(result, bill.currency)
    val fraction = result.claimedFraction.toFloat().coerceIn(0f, 1f)
    Column(
        Modifier.fillMaxWidth().testTag(BillTags.PROGRESS).clearAndSetSemantics {
            contentDescription = text
            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
        },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StyleProgressBar(fraction, colors.accent, height = 6.dp)
        BasicText(text, style = billText(AppTextStyle.SUBHEADLINE, colors.text, FontWeight.SemiBold))
    }
}

@Composable
private fun ClaimingFor(
    bill: BillSnapshot,
    names: BillNames,
    myId: UUID?,
    target: UUID?,
    actions: BillClaimActions,
) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicText(
            stringResource(R.string.bill_claiming_for),
            style = billText(AppTextStyle.FOOTNOTE, colors.textSecondary, FontWeight.SemiBold),
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (myId == null) {
                item {
                    Chip(
                        stringResource(R.string.bill_you),
                        target == null,
                        BillTags.claimingFor("You"),
                    ) { actions.setClaimingFor(null) }
                }
            }
            items(names.ordered(bill), key = { it.id }) { person ->
                val name = names.name(person)
                Chip(name, target == person.id, BillTags.claimingFor(name)) {
                    actions.setClaimingFor(
                        if (person.id ==
                            myId
                        ) {
                            null
                        } else {
                            person.id
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Chip(
    name: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val shape = CircleShape
    BasicText(
        name,
        Modifier
            .testTag(tag)
            .heightIn(min = 44.dp)
            .background(if (selected) colors.selection else colors.surface, shape)
            .then(if (selected) Modifier else Modifier.border(1.dp, colors.separator, shape))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        style = billText(AppTextStyle.SUBHEADLINE, if (selected) colors.onSelection else colors.text, FontWeight.SemiBold),
    )
}

/** Your total, pinned at the foot (iOS `totalCard`, :190-233). */
@Composable
private fun TotalCard(
    state: BillClaimState,
    bill: BillSnapshot,
    result: BillMath.Result,
    names: BillNames,
    sentences: BillSentences,
) {
    val colors = ClearlistTheme.colors
    val target = state.target
    val share = target?.let { result.shares[it] } ?: BillMath.Share()
    val person = target?.let { bill.participant(it) }
    val others = person?.let { !names.isMe(it) } ?: false
    val currency = bill.currency
    val big = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE
    val card: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BasicText(
                sentences.totalTitle(share.total, currency, person?.takeIf { others }?.let { names.name(it) }),
                Modifier.testTag(BillTags.YOUR_TOTAL),
                style = billText(AppTextStyle.TITLE3, colors.text, FontWeight.Bold),
            )
            BreakdownRow(stringResource(R.string.bill_items), share.items, "items", currency, sentences)
            BreakdownRow(stringResource(R.string.bill_service), share.service, "service", currency, sentences)
            BreakdownRow(stringResource(R.string.bill_tip), share.tip, "tip", currency, sentences)
            BreakdownRow(stringResource(R.string.bill_breakdown_tax), share.tax, "tax", currency, sentences)
            BreakdownRow(stringResource(R.string.bill_discount), -share.discount, "discount", currency, sentences, isDiscount = true)
            target?.let { id -> sentences.oweLine(bill, result, id, names) }?.let { NoteRow(it, BillTags.OWE) }
            if (bill.mode == BillMode.PAY_AT_TABLE) sentences.cashLine(share.total, currency)?.let { NoteRow(it, BillTags.PUT_IN) }
            if (result.unclaimed.total > 0) {
                BasicText(
                    stringResource(R.string.bill_still_unclaimed, sentences.money(result.unclaimed.total, currency)),
                    Modifier.testTag(BillTags.UNCLAIMED),
                    style = billText(AppTextStyle.SUBHEADLINE, WarningText.color(), FontWeight.SemiBold),
                )
            }
        }
    }
    Column(Modifier.fillMaxWidth().shadow(8.dp, spotColor = Color.Black.copy(alpha = 0.12f)).background(colors.surface)) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
        if (big) Column(Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState())) { card() } else card()
    }
}

@Composable
private fun BreakdownRow(
    title: String,
    amount: Long,
    id: String,
    currency: String,
    sentences: BillSentences,
    isDiscount: Boolean = false,
) {
    if (amount == 0L) return
    val colors = ClearlistTheme.colors
    val text = if (isDiscount) "−" + sentences.money(-amount, currency) else sentences.money(amount, currency)
    Row(Modifier.fillMaxWidth().testTag(BillTags.breakdown(id)).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        BasicText(title, Modifier.weight(1f), style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary))
        BasicText(text, Modifier.padding(start = 8.dp), style = billText(AppTextStyle.SUBHEADLINE, colors.text))
    }
}

@Composable
private fun NoteRow(
    text: String,
    tag: String,
) {
    BasicText(text, Modifier.testTag(tag), style = billText(AppTextStyle.SUBHEADLINE, ClearlistTheme.colors.text, FontWeight.SemiBold))
}

/** The bottom toast: a refusal or a note, white on black at 85% (iOS `toastView`, :402-417). */
@Composable
private fun Toast(
    message: String,
    modifier: Modifier = Modifier,
) {
    BasicText(
        message,
        modifier
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp)
            .testTag(BillTags.TOAST)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        style = billText(AppTextStyle.SUBHEADLINE, Color.White, FontWeight.SemiBold),
    )
}
