package com.mwbm.clearlist.feature.receipts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.EditableReceiptItem
import com.mwbm.clearlist.core.featureslogic.ReceiptQuantity
import com.mwbm.clearlist.core.featureslogic.ReceiptReviewText
import com.mwbm.clearlist.core.model.AisleCategory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

/**
 * The review screen the scanner shows a receipt it read on (iOS `ReceiptReviewView`, M11c): its view model lives in
 * the scanner's showing, as the scanner's does.
 */
public object ReviewReceipt : ReceiptReview {
    @Composable
    override fun Content(
        receipt: ScannedReceipt,
        done: () -> Unit,
    ) {
        val viewModel = hiltViewModel<ReceiptReviewViewModel, ReceiptReviewViewModel.Factory>(key = "review") { it.create(receipt) }
        ReceiptReviewScreen(viewModel, done)
    }
}

/** The review screen on its view model; [done] closes the scanner (Cancel, or once saved and the check-off answered). */
@Composable
public fun ReceiptReviewScreen(
    viewModel: ReceiptReviewViewModel,
    done: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val close by rememberUpdatedState(done)
    LaunchedEffect(state.isFinished) { if (state.isFinished) close() }
    val actions =
        remember(viewModel) {
            ReceiptReviewActions(
                cancel = { close() },
                storeName = viewModel::setStoreName,
                day = viewModel::setDay,
                paymentMethod = viewModel::setPaymentMethod,
                loyaltyCard = viewModel::setLoyaltyCard,
                householdMember = viewModel::setHouseholdMember,
                toggleEditing = viewModel::toggleEditing,
                rename = viewModel::rename,
                decrement = viewModel::decrement,
                increment = viewModel::increment,
                unitPrice = viewModel::setUnitPriceText,
                category = viewModel::setCategory,
                verify = viewModel::verify,
                remove = viewModel::remove,
                addMissingItem = viewModel::addMissingItem,
                subtotal = viewModel::setSubtotalText,
                tax = viewModel::setTaxText,
                total = viewModel::setTotalText,
                addDifference = viewModel::addDifference,
                markAllVerified = viewModel::markAllVerified,
                save = viewModel::save,
                checkOff = viewModel::checkOff,
                skipCheckOff = viewModel::skipCheckOff,
                beginSplit = viewModel::beginSplit,
                openSplit = viewModel::openSplit,
                declineSplit = viewModel::declineSplit,
                splitClosed = viewModel::splitClosed,
            )
        }
    ReceiptReviewScreen(state, actions)
}

/** What the review's controls do. */
@Immutable
internal class ReceiptReviewActions(
    val cancel: () -> Unit = {},
    val storeName: (String) -> Unit = {},
    val day: (LocalDate) -> Unit = {},
    val paymentMethod: (String) -> Unit = {},
    val loyaltyCard: (UUID?) -> Unit = {},
    val householdMember: (UUID?) -> Unit = {},
    val toggleEditing: (UUID) -> Unit = {},
    val rename: (UUID, String) -> Unit = { _, _ -> },
    val decrement: (UUID) -> Unit = {},
    val increment: (UUID) -> Unit = {},
    val unitPrice: (UUID, String) -> Unit = { _, _ -> },
    val category: (UUID, AisleCategory) -> Unit = { _, _ -> },
    val verify: (UUID) -> Unit = {},
    val remove: (UUID) -> Unit = {},
    val addMissingItem: () -> Unit = {},
    val subtotal: (String) -> Unit = {},
    val tax: (String) -> Unit = {},
    val total: (String) -> Unit = {},
    val addDifference: () -> Unit = {},
    val markAllVerified: () -> Unit = {},
    val save: () -> Unit = {},
    val checkOff: () -> Unit = {},
    val skipCheckOff: () -> Unit = {},
    val beginSplit: () -> Unit = {},
    val openSplit: () -> Unit = {},
    val declineSplit: () -> Unit = {},
    val splitClosed: () -> Unit = {},
)

/**
 * "Review Receipt" (iOS `ReceiptReviewView.body`, :79-123) for [state]: Cancel (off while saving) over the AI
 * fallback banner, Store Details, the items and the totals, which scroll; the bar at the foot with the lines left to
 * review, Mark All Verified and Save Receipt; and, after saving, "Check Off Grocery Items?". The scanner's sheet can't
 * be swiped away meanwhile (iOS `interactiveDismissDisabled`). [listState] scrolls the content (screenshots of the foot).
 */
@Composable
internal fun ReceiptReviewScreen(
    state: ReceiptReviewState,
    actions: ReceiptReviewActions,
    listState: LazyListState = rememberLazyListState(),
) {
    val colors = ClearlistTheme.colors
    val haptics = rememberClearlistHaptics()
    val form = state.form
    val locale = LocalLocale.current.platformLocale
    Column(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            // Above the keyboard: the scanner's sheet keeps clear of the navigation bar beneath it already.
            .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars)),
    ) {
        // iOS's bar over a scrolling review stands 5 taller than over the scanner's pages (review-*.png).
        SheetBar(
            stringResource(R.string.review_title),
            height = REVIEW_BAR_HEIGHT,
            centre = SHEET_BAR_CENTRE,
            titleStyle = sheetBarTitle(),
            centredOnly = true,
            leading = {
                SheetButton(
                    stringResource(R.string.scanner_cancel),
                    sheetButtonText(enabled = !state.isSaving),
                    enabled = !state.isSaving,
                    glassDarkFill = SystemGlass,
                    onClick = actions.cancel,
                )
            },
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            state.aiFallbackMessage?.let { message ->
                item(key = "fallback") {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) { AiFallbackBanner(message) }
                }
            }
            if (state.usedPersonalKey) {
                item(key = "personal-key") {
                    BasicText(
                        stringResource(R.string.review_personal_key),
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 6.dp)
                            .testTag("receipt-personal-key-note"),
                        style = appText(12f, ClearlistTheme.colors.textSecondary),
                    )
                }
            }
            item(key = "store") { StoreDetails(state, actions, locale) }
            item(key = "items") { SectionLabel(stringResource(R.string.review_items, form.items.size)) }
            items(form.items, key = { it.id }) { item ->
                Column(Modifier.fillMaxWidth().background(colors.surface)) {
                    ItemRow(item, state.priceDeltas[item.id], state.currencyCode, locale) { actions.toggleEditing(item.id) }
                    if (form.editingItemId == item.id) {
                        ItemEditor(item, actions) {
                            haptics(ClearlistHaptic.SUCCESS)
                            actions.verify(item.id)
                        }
                    }
                    Divider(Modifier.padding(start = 52.dp))
                }
            }
            item(key = "add") { AddMissingItem(actions.addMissingItem) }
            item(key = "totals") { Totals(state, actions, locale) }
            item(key = "foot") { Spacer(Modifier.height(120.dp)) }
        }
        BottomBar(
            state,
            markAllVerified = {
                haptics(ClearlistHaptic.SUCCESS)
                actions.markAllVerified()
            },
            save = {
                if (!state.isSaving) haptics(ClearlistHaptic.SUCCESS)
                actions.save()
            },
        )
    }
    state.checkOff?.let { prompt -> CheckOffAlert(prompt, actions) }
    GrocerySplitAlert(state.split, actions)
    state.splitRequest?.let { request -> GrocerySplitSheetSlot(request, actions.splitClosed) }
}

// Store details (iOS `headerSection`, :127-213)

@Composable
private fun StoreDetails(
    state: ReceiptReviewState,
    actions: ReceiptReviewActions,
    locale: Locale,
) {
    val form = state.form
    val accent = ClearlistTheme.colors.accent
    Column {
        SectionLabel(stringResource(R.string.review_store_details))
        Section(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), spacing = 12.dp) {
            DetailRow(stringResource(R.string.review_store)) {
                TextInput(
                    form.storeName,
                    actions.storeName,
                    stringResource(R.string.review_store_placeholder),
                    appText(16f, SystemLabel.primary()),
                    Modifier.weight(1f),
                )
            }
            Divider()
            DetailRow(stringResource(R.string.review_date)) { DateButton(form.receiptDate, locale, actions.day) }
            Divider()
            val unknown = stringResource(R.string.review_payment_unknown)
            DetailRow(stringResource(R.string.review_payment)) {
                MenuPicker(
                    form.paymentOptions.map { it.ifEmpty { unknown } },
                    form.paymentOptions.indexOf(form.paymentMethod),
                    accent,
                ) { actions.paymentMethod(form.paymentOptions[it]) }
            }
            if (state.loyaltyCards.isNotEmpty()) {
                Divider()
                val cards = listOf(null) + state.loyaltyCards
                val none = stringResource(R.string.review_card_none)
                DetailRow(stringResource(R.string.review_card)) {
                    MenuPicker(
                        cards.map { card -> card?.let { stringResource(R.string.review_emoji_name, it.emoji, it.cardName) } ?: none },
                        cards.indexOfFirst { it?.id == form.loyaltyCardId },
                        accent,
                    ) { actions.loyaltyCard(cards[it]?.id) }
                }
            }
            if (state.householdMembers.size > 1) {
                Divider()
                val members = listOf(null) + state.householdMembers
                val nobody = stringResource(R.string.review_by_nobody)
                DetailRow(stringResource(R.string.review_by)) {
                    MenuPicker(
                        members.map { member -> member?.let { stringResource(R.string.review_emoji_name, it.emoji, it.name) } ?: nobody },
                        members.indexOfFirst { it?.id == form.householdMemberId },
                        accent,
                    ) { actions.householdMember(members[it]?.id) }
                }
            }
        }
    }
}

/** A store-details row: its label at least 70 wide (15, secondary), then the control. */
@Composable
private fun DetailRow(
    label: String,
    content: @Composable RowScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(label, Modifier.widthIn(min = 70.dp), style = appText(15f, ClearlistTheme.colors.textSecondary), maxLines = 1)
        content()
    }
}

/**
 * The day (iOS's compact `DatePicker`, `in: ...Date.now`, `.date`): the medium date on the system fill, a capsule; a tap
 * opens the calendar, where no day after today can be picked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateButton(
    date: Instant,
    locale: Locale,
    onPick: (LocalDate) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val shape = RoundedCornerShape(50)
    BasicText(
        ReceiptReviewText.day(date, zone, locale),
        Modifier
            .heightIn(min = 34.dp)
            .clip(shape)
            .background(tertiaryFill(), shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button) { picking = true }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        style = systemText(SystemLabel.primary()),
        maxLines = 1,
    )
    if (picking) {
        val today = LocalDate.now(zone)
        val selected = date.atZone(zone).toLocalDate()
        val picker =
            rememberDatePickerState(
                initialSelectedDateMillis = selected.utcMillis(),
                selectableDates =
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= today.utcMillis()

                        override fun isSelectableYear(year: Int): Boolean = year <= today.year
                    },
            )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    picker.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate()) }
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(android.R.string.cancel)) } },
        ) { DatePicker(picker) }
    }
}

/** Material's date picker counts days as UTC midnights. */
private fun LocalDate.utcMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

/**
 * A menu picker (iOS 26's `Picker` in a row): the choice and ⌃⌄ in [tint]; a tap opens every option, the chosen one
 * ticked.
 */
@Composable
private fun MenuPicker(
    options: List<String>,
    selectedIndex: Int,
    tint: Color,
    leadingInset: Dp = 12.dp,
    onSelect: (Int) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .heightIn(min = 35.dp)
                .clip(RoundedCornerShape(50))
                .clickable(interactionSource = null, indication = ripple(), role = Role.DropdownList) { open = true }
                .padding(start = leadingInset, end = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                options.getOrElse(selectedIndex) { "" },
                Modifier.widthIn(max = 220.dp),
                style = systemText(tint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Symbol("chevron.up.chevron.down", 13f, tint)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = tokens.colors.surface,
        ) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                                if (index == selectedIndex) Symbol("checkmark", 14f, tokens.colors.text)
                            }
                            BasicText(option, style = systemText(tokens.colors.text), maxLines = 1)
                        }
                    },
                    onClick = {
                        open = false
                        if (index != selectedIndex) onSelect(index)
                    },
                    modifier = Modifier.semantics { selected = index == selectedIndex },
                )
            }
        }
    }
}

// Items (iOS `itemsSection`, :217-460)

/**
 * A line (iOS `receiptItemRow`): its emoji, its name ("New Item" while it has none) and "2 × £1.85" for more than one,
 * the line's total with the price alert under it, and verified (green tick) or to check (orange triangle, the row
 * washed orange). A tap opens or closes its editor.
 */
@Composable
private fun ItemRow(
    item: EditableReceiptItem,
    delta: Double?,
    currencyCode: String,
    locale: Locale,
    onClick: () -> Unit,
) {
    val system = ClearlistTheme.tokens.system
    val flagged = item.needsReview && !item.isVerified
    val statusLabel =
        when {
            item.isVerified -> stringResource(R.string.review_verified)
            item.needsReview -> stringResource(R.string.review_needs_review)
            else -> null
        }
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (flagged) system.orange.copy(alpha = 0.06f) else Color.Transparent)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { statusLabel?.let { stateDescription = it } }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
            BasicText(item.emoji, style = appText(28f, SystemLabel.primary()), maxLines = 1)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                item.name.ifEmpty { stringResource(R.string.review_new_item) },
                style = appText(16f, SystemLabel.primary(), FontWeight.Medium),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.quantity > 1) {
                BasicText(
                    stringResource(
                        R.string.review_quantity_at,
                        item.quantity,
                        CurrencyFormat.asCurrency(item.unitPrice, currencyCode, locale),
                    ),
                    style = appText(13f, ClearlistTheme.colors.textSecondary),
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(32.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                CurrencyFormat.asCurrency(item.totalPrice, currencyCode, locale),
                style = appText(16f, SystemLabel.primary(), FontWeight.SemiBold).copy(fontFeatureSettings = AppFont.TABULAR_DIGITS),
                maxLines = 1,
            )
            delta?.let { PriceAlert(it, locale) }
        }
        when {
            item.isVerified -> StatusIcon("checkmark.circle.fill", system.green)
            item.needsReview -> StatusIcon("exclamationmark.triangle.fill", system.orange)
        }
    }
}

@Composable
private fun StatusIcon(
    symbol: String,
    tint: Color,
) {
    Spacer(Modifier.width(12.dp))
    Symbol(symbol, 18f, tint)
}

/**
 * The price alert (≥ 5% against the six-month median) on a capsule, as Analytics' change: dearer ↑ in the warning colour,
 * cheaper with a green ↓ (red and green text don't pass contrast). Its line reads it in words, "Up 21%", in place of
 * its number (iOS's accessibilityLabel).
 */
@Composable
private fun PriceAlert(
    delta: Double,
    locale: Locale,
) {
    val system = ClearlistTheme.tokens.system
    val up = delta > 0
    val tint = if (up) WarningText.color() else system.green
    val fill = if (up) system.orange else system.green
    val percent = ReceiptReviewText.pricePercent(delta, locale)
    val label = stringResource(if (up) R.string.review_price_up else R.string.review_price_down, percent)
    Row(
        Modifier
            .background(fill.copy(alpha = 0.12f), RoundedCornerShape(50))
            .padding(horizontal = 5.dp, vertical = 2.dp)
            .semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(if (up) "arrow.up" else "arrow.down", 11f, tint)
        BasicText(
            percent,
            Modifier.semantics { hideFromAccessibility() },
            style = appText(12f, if (up) tint else ClearlistTheme.colors.text, FontWeight.SemiBold),
        )
    }
}

/**
 * A line's editor (iOS `itemEditView`, :346-460), on the canvas under its row: Name (its emoji and aisle follow it),
 * Quantity from 1 to 999 with the Unit Price, Category, "Verified", and "Remove Item".
 */
@Composable
private fun ItemEditor(
    item: EditableReceiptItem,
    actions: ReceiptReviewActions,
    onVerify: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val system = ClearlistTheme.tokens.system
    val secondary = ClearlistTheme.colors.textSecondary
    Column(
        Modifier.fillMaxWidth().background(colors.canvas).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EditorRow {
            EditorLabel(stringResource(R.string.review_name))
            TextInput(
                item.name,
                { actions.rename(item.id, it) },
                stringResource(R.string.review_name_placeholder),
                appText(15f, SystemLabel.primary()),
                Modifier.weight(1f).roundedBorder(),
                key = item.id,
            )
        }
        EditorRow {
            EditorLabel(stringResource(R.string.review_qty))
            val canDecrease = item.quantity > 1
            StepperButton(
                "minus.circle.fill",
                stringResource(R.string.review_decrease_quantity),
                if (canDecrease) ScannerAccent else system.gray4,
            ) { if (canDecrease) actions.decrement(item.id) }
            BasicText(
                item.quantity.toString(),
                Modifier.width(40.dp),
                style =
                    appText(17f, SystemLabel.primary(), FontWeight.SemiBold)
                        .copy(fontFeatureSettings = AppFont.TABULAR_DIGITS, textAlign = TextAlign.Center),
                maxLines = 1,
            )
            StepperButton("plus.circle.fill", stringResource(R.string.review_increase_quantity), ScannerAccent) {
                if (item.quantity < ReceiptQuantity.range.last) actions.increment(item.id)
            }
            Spacer(Modifier.weight(1f))
            BasicText(stringResource(R.string.review_unit_price), style = appText(14f, secondary), maxLines = 1)
            TextInput(
                item.unitPriceText,
                { actions.unitPrice(item.id, it) },
                stringResource(R.string.review_price_placeholder),
                appText(15f, SystemLabel.primary()),
                Modifier.widthIn(min = 80.dp).roundedBorder(),
                key = item.id,
                keyboardType = KeyboardType.Decimal,
                label = stringResource(R.string.review_unit_price),
            )
        }
        EditorRow {
            EditorLabel(stringResource(R.string.review_category))
            val categories = AisleCategory.entries
            MenuPicker(
                categories.map { stringResource(R.string.review_emoji_name, it.emoji, it.displayName) },
                categories.indexOf(item.category),
                SystemLabel.primary(),
                leadingInset = 0.dp,
            ) { actions.category(item.id, categories[it]) }
            Spacer(Modifier.weight(1f))
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    // A green tick beside the word on a green tint: white on green is too faint to read.
                    .background(system.green.copy(alpha = 0.15f), RoundedCornerShape(50))
                    .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onVerify)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("checkmark.circle.fill", 14f, system.green)
                BasicText(
                    stringResource(R.string.review_verified),
                    style = appText(14f, SystemLabel.primary(), FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
        Row(
            Modifier
                // 48 dp to hit: a miss beside Verified deleted a line (FL2-S9).
                .heightIn(min = MinTouch)
                .clickable(interactionSource = null, indication = ripple(), role = Role.Button) { actions.remove(item.id) }
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("trash", 14f, system.red)
            BasicText(stringResource(R.string.review_remove_item), style = appText(14f, system.red), maxLines = 1)
        }
    }
}

@Composable
private fun EditorRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** An editor row's label: 14, secondary, at least 60 wide. */
@Composable
private fun EditorLabel(text: String) {
    BasicText(text, Modifier.widthIn(min = 60.dp), style = appText(14f, ClearlistTheme.colors.textSecondary), maxLines = 1)
}

@Composable
private fun StepperButton(
    symbol: String,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    // 48 to tap (iOS's 44 pt frame); the glyph stays 24.
    Box(
        Modifier
            .size(48.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, 24f, tint) }
}

/** "Add Missing Item": a blank line, its editor open; centred under the lines in the receipt scanner's teal. */
@Composable
private fun AddMissingItem(onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().background(ClearlistTheme.colors.surface), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("plus.circle.fill", 17f, ScannerAccent)
            BasicText(stringResource(R.string.review_add_missing), style = appText(15f, ScannerAccent, FontWeight.Medium))
        }
    }
}

// Totals (iOS `totalsSection`, :464-525)

@Composable
private fun Totals(
    state: ReceiptReviewState,
    actions: ReceiptReviewActions,
    locale: Locale,
) {
    val form = state.form
    Column {
        SectionLabel(stringResource(R.string.review_totals))
        Section(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), spacing = 12.dp) {
            val symbol = CurrencyFormat.symbol(state.currencyCode, locale)
            TotalRow(stringResource(R.string.review_subtotal), symbol, form.subtotalText, actions.subtotal)
            Divider()
            TotalRow(stringResource(R.string.review_tax), symbol, form.taxText, actions.tax)
            Divider()
            TotalRow(stringResource(R.string.review_total), symbol, form.totalText, actions.total, bold = true)
            form.mismatch(locale)?.let { mismatch ->
                MismatchWarning(
                    stringResource(
                        R.string.review_mismatch,
                        CurrencyFormat.asCurrency(mismatch.itemSum, state.currencyCode, locale),
                        CurrencyFormat.asCurrency(mismatch.total, state.currencyCode, locale),
                    ),
                    actions.addDifference,
                )
            }
        }
    }
}

/** A total (iOS `totalRow`): its label 70 wide, the currency symbol, and the amount as typed on the decimal pad. */
@Composable
private fun TotalRow(
    label: String,
    symbol: String,
    text: String,
    onChange: (String) -> Unit,
    bold: Boolean = false,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            label,
            Modifier.width(70.dp),
            style =
                appText(
                    15f,
                    if (bold) SystemLabel.primary() else ClearlistTheme.colors.textSecondary,
                    if (bold) FontWeight.Bold else FontWeight.Normal,
                ),
            maxLines = 1,
        )
        BasicText(symbol, style = appText(15f, ClearlistTheme.colors.textSecondary), maxLines = 1)
        TextInput(
            text,
            onChange,
            stringResource(R.string.review_price_placeholder),
            appText(if (bold) 18f else 16f, SystemLabel.primary(), if (bold) FontWeight.Bold else FontWeight.Normal)
                .copy(fontFeatureSettings = AppFont.TABULAR_DIGITS),
            Modifier.weight(1f),
            keyboardType = KeyboardType.Decimal,
            label = label,
        )
    }
}

/** The lines don't come to the total (more than 2p out): why, and "Add Difference", on a yellow wash. */
@Composable
private fun MismatchWarning(
    message: String,
    onAddDifference: () -> Unit,
) {
    val yellow = systemYellow()
    Row(
        Modifier
            .fillMaxWidth()
            .background(yellow.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("exclamationmark.triangle.fill", 17f, yellow)
        BasicText(message, Modifier.weight(1f), style = appText(13f, ClearlistTheme.colors.textSecondary))
        BasicText(
            stringResource(R.string.review_add_difference),
            Modifier
                .heightIn(min = MinTouch)
                .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onAddDifference)
                .wrapContentHeight(),
            style = appText(13f, ScannerAccent, FontWeight.Medium).copy(textAlign = TextAlign.End),
            maxLines = 2,
        )
    }
}

// The foot (iOS `bottomBar`, :529-579)

@Composable
private fun BottomBar(
    state: ReceiptReviewState,
    markAllVerified: () -> Unit,
    save: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val reviewCount = state.form.reviewCount
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Divider()
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (reviewCount > 0) {
                Row(
                    Modifier.semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol("exclamationmark.triangle.fill", 17f, ClearlistTheme.tokens.system.orange)
                    BasicText(
                        pluralStringResource(R.plurals.review_need_review, reviewCount, reviewCount),
                        style = appText(14f, ClearlistTheme.colors.textSecondary),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Every line already verified: no button that does nothing, and Save takes the width (FL2-S10).
                if (!state.form.isFullyVerified) {
                    BarButton(
                        stringResource(R.string.review_mark_all_verified),
                        appText(15f, ScannerAccent, FontWeight.Medium),
                        ScannerAccent.copy(alpha = 0.12f),
                        enabled = true,
                        onClick = markAllVerified,
                    )
                }
                BarButton(
                    stringResource(R.string.review_save),
                    appText(15f, colors.onAccentFill, FontWeight.SemiBold),
                    colors.accentFill,
                    enabled = !state.isSaving,
                    onClick = save,
                )
            }
        }
    }
}

@Composable
private fun RowScope.BarButton(
    title: String,
    style: TextStyle,
    fill: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .weight(1f)
            .clip(shape)
            .background(fill, shape)
            .clickable(enabled = enabled, interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(title, style = style, maxLines = 1) }
}

/** "Check Off Grocery Items?" (iOS's alert after saving): Check Off N Item(s), or Skip. Back skips. */
@Composable
private fun CheckOffAlert(
    prompt: CheckOffPrompt,
    actions: ReceiptReviewActions,
) {
    AlertDialog(
        onDismissRequest = actions.skipCheckOff,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.review_check_off_title)) },
        text = { Text(pluralStringResource(R.plurals.review_check_off_message, prompt.count, prompt.count, prompt.listName)) },
        confirmButton = {
            TextButton(onClick = actions.checkOff) { Text(pluralStringResource(R.plurals.review_check_off, prompt.count, prompt.count)) }
        },
        dismissButton = { TextButton(onClick = actions.skipCheckOff) { Text(stringResource(R.string.review_skip)) } },
    )
}

// Shared parts

/** A section's title in capitals (iOS `sectionLabel`, `.textCase(.uppercase)`): 13 semibold, secondary, 20 in, 20 above and 8 below. */
@Composable
private fun SectionLabel(title: String) {
    BasicText(
        title.uppercase(currentLocale()),
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
        style = appText(13f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold),
        maxLines = 1,
    )
}

/** A section's rows on the style's surface, edge to edge. */
@Composable
private fun Section(
    padding: Modifier,
    spacing: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(ClearlistTheme.colors.surface).then(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/**
 * A text field as iOS's plain or rounded-border `TextField`: [text] as it opens, then every change goes to
 * [onChange]; [placeholder] while it's empty. The field keeps its own text (per [key]), so typing never waits on the
 * view model.
 */
@Composable
private fun TextInput(
    text: String,
    onChange: (String) -> Unit,
    placeholder: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    key: Any? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    /** The field's name for TalkBack, where a sibling text names it and the field is only "0.00" (iOS `accessibilityLabel`). */
    label: String? = null,
) {
    var value by rememberSaveable(key) { mutableStateOf(text) }
    BasicTextField(
        value,
        { new ->
            if (new != value) {
                value = new
                onChange(new)
            }
        },
        if (label != null) modifier.semantics { contentDescription = label } else modifier,
        textStyle = style,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done),
        cursorBrush = SolidColor(ClearlistTheme.colors.accent),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    BasicText(
                        placeholder,
                        style = style.copy(color = ClearlistTheme.tokens.system.placeholder),
                        maxLines = 1,
                    )
                }
                field()
            }
        },
    )
}

/** UIKit's rounded-rect text field: 34 tall, white (black in dark mode) with a hairline border, corners of 5. */
@Composable
private fun Modifier.roundedBorder(): Modifier {
    val dark = ClearlistTheme.tokens.darkMode
    val shape = RoundedCornerShape(5.dp)
    return heightIn(min = 34.dp)
        .background(if (dark) Color.Black else Color.White, shape)
        .border(0.5.dp, if (dark) Color(0xFF2C2C2E) else Color(0xFFCCCCCE), shape)
        .padding(horizontal = 7.dp, vertical = 7.dp)
}

/** Text iOS sets without a font of its own (the date picker's, a picker's choice): the system body, 17. */
@Composable
@ReadOnlyComposable
private fun systemText(color: Color): TextStyle = AppFont.app(ClearlistStyle.NATIVE, 17f).copy(color = color)

/** UIKit's `tertiarySystemFill` (the compact date picker's capsule): #767680 at 12%, 24% in dark mode. */
@Composable
@ReadOnlyComposable
private fun tertiaryFill(): Color = Color(0xFF767680).copy(alpha = if (ClearlistTheme.tokens.darkMode) 0.24f else 0.12f)

/** The review's bar: 71 tall, its title and Cancel 37 below its top (review-*.png). */
private val REVIEW_BAR_HEIGHT = 71.dp

/** SwiftUI's `.yellow` (UIKit `systemYellow`). */
@Composable
@ReadOnlyComposable
private fun systemYellow(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFFFFD60A) else Color(0xFFFFCC00)
