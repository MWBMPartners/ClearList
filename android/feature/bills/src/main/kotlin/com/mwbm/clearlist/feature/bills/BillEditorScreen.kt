package com.mwbm.clearlist.feature.bills

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.PromptTextField
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formSections
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import com.mwbm.clearlist.feature.listdetail.EventDateDialog
import com.mwbm.clearlist.feature.listdetail.PickerCapsule
import com.mwbm.clearlist.feature.receipts.AiFallbackBanner
import java.time.LocalDate
import java.time.ZoneId

// The bill editor (holiday plan M7, docs/plans/designs/M7-bills.md §5.4): a scan's lines to check, a bill typed by hand, or a
// saved bill's lines, extras, people and payer for a manager to change. It holds a [BillEditorForm] and saves through the bill's
// store. iOS: ViewsBillEditorView.swift.

/** What the editor's controls do. */
@Immutable
internal class BillEditorActions(
    val edit: ((BillEditorForm) -> BillEditorForm) -> Unit = {},
    val addGuest: (String) -> Unit = {},
    val requestRemoval: (Person.Key) -> Unit = {},
    val confirmRemoval: () -> Unit = {},
    val cancelRemoval: () -> Unit = {},
    val save: () -> Unit = {},
    val dismissError: () -> Unit = {},
    val dismissSkippedNote: () -> Unit = {},
    val alreadySplitHandled: () -> Unit = {},
    val start: () -> Unit = {},
)

/** The editor as a sheet (Edit Bill over the claim screen; Add Bill over the bills list): [onSaved] gets the new or edited bill. */
@Composable
public fun BillEditorSheet(
    request: BillEditorRequest,
    onDismiss: () -> Unit,
    onSaved: (BillRef) -> Unit = {},
) {
    // A new bill holding a scan or typing can't be swiped or backed away: Cancel asks first (iOS `interactiveDismissDisabled`).
    var guarded by remember { mutableStateOf(false) }
    BillSheet(onDismiss, dismissible = !guarded) { close ->
        BillEditorHost(request, close, onSaved = onSaved, onSavedClose = close, onGuard = { guarded = it })
    }
}

/**
 * The editor on its view model, for a page of a sheet that already exists (the scanner's review): [onCancel] leaves without
 * saving; [onSaved] runs once a bill is saved, after any note has been read, then [onSavedClose] closes it.
 */
@Composable
internal fun BillEditorHost(
    request: BillEditorRequest,
    onCancel: () -> Unit,
    onSaved: (BillRef) -> Unit,
    onSavedClose: () -> Unit,
    /** A grocery split the server already has a bill for (iOS `onAlreadySplit`). */
    onAlreadySplit: () -> Unit = {},
    /** Tells a sheet around the editor whether closing it would lose something (see [BillEditorPage]). */
    onGuard: (Boolean) -> Unit = {},
) {
    val owner = rememberBillShowing()
    val viewModel = hiltViewModel<BillEditorViewModel, BillEditorViewModel.Factory>(owner, key = "bill-editor") { it.create(request) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sentences = rememberBillSentences()
    val actions = remember(viewModel) { viewModel.actions { viewModel.start(sentences.words) } }
    BillEditorPage(state, actions, onCancel, onSaved, onSavedClose, onAlreadySplit = onAlreadySplit, onGuard = onGuard)
}

internal fun BillEditorViewModel.actions(start: () -> Unit): BillEditorActions =
    BillEditorActions(
        edit = ::edit,
        addGuest = ::addGuest,
        requestRemoval = ::requestRemoval,
        confirmRemoval = ::confirmRemoval,
        cancelRemoval = ::cancelRemoval,
        save = ::save,
        dismissError = ::dismissError,
        dismissSkippedNote = ::dismissSkippedNote,
        alreadySplitHandled = ::alreadySplitHandled,
        start = start,
    )

@Composable
internal fun BillEditorPage(
    state: BillEditorState,
    actions: BillEditorActions,
    onCancel: () -> Unit,
    onSaved: (BillRef) -> Unit,
    onSavedClose: () -> Unit,
    initialAddGuest: Boolean = false,
    onAlreadySplit: () -> Unit = {},
    onGuard: (Boolean) -> Unit = {},
) {
    LaunchedEffect(Unit) { actions.start() }
    val alreadySplitHandled by rememberUpdatedState(onAlreadySplit)
    LaunchedEffect(state.alreadySplit) {
        if (state.alreadySplit) {
            actions.alreadySplitHandled()
            alreadySplitHandled()
        }
    }
    val form = state.form
    val saved = state.saved
    val saveHandled by rememberUpdatedState(onSaved)
    val closeHandled by rememberUpdatedState(onSavedClose)
    // A save finished: the caller hears of it, and the editor closes unless a note is still to be read (iOS :467-475).
    LaunchedEffect(saved) {
        if (saved != null) {
            saveHandled(saved)
            if (state.skippedNote == null) closeHandled()
        }
    }
    // A new bill that holds a scan or typing is kept behind a question; a grocery split's receipt stays on its list (iOS
    // `needsDiscardCheck`, ViewsBillEditorView.swift:74).
    val needsDiscardCheck = state.isNew && !form.isGrocerySplit && form.hasEntries
    val guardChanged by rememberUpdatedState(onGuard)
    SideEffect { guardChanged(needsDiscardCheck) }
    var discarding by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = needsDiscardCheck) { discarding = true }
    var addingGuest by rememberSaveable { mutableStateOf(initialAddGuest) }
    var guestName by rememberSaveable { mutableStateOf("") }
    // Off while a save runs and once it has landed (the sheet is still sliding away), so Save Bill can't make a second bill.
    val canSave = state.canSave
    val sections =
        listOf(
            whereAndWhen(form, actions),
            linesSection(form, actions),
            // A grocery split's lines are pre-claimed: Who Had What follows them (iOS :104).
            if (form.isGrocerySplit) whoHadWhatSection(form, actions) else null,
            extrasSection(form, actions),
            totalsSection(form),
            peopleSection(state, actions) { addingGuest = true },
            payingSection(form, actions),
        ).filterNotNull()
    Column(Modifier.fillMaxSize()) {
        SheetBar(
            stringResource(
                when {
                    !state.isNew -> R.string.bill_edit
                    form.isGrocerySplit -> R.string.bill_split_receipt_title
                    else -> R.string.bill_new
                },
            ),
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = {
                SheetButton(
                    stringResource(R.string.bill_cancel),
                    barButtonText(),
                    Modifier.testTag(BillTags.CANCEL),
                    onClick = { if (needsDiscardCheck) discarding = true else onCancel() },
                )
            },
            trailing = {
                SheetButton(
                    stringResource(R.string.bill_save),
                    barButtonText(semibold = true).let { if (canSave) it else it.copy(color = formSecondaryText()) },
                    Modifier.testTag(BillTags.SAVE),
                    enabled = canSave,
                    onClick = actions.save,
                )
            },
        )
        // Lazy, and each line keyed by its id: a keystroke recomposes the rows on screen, not all 300 lines.
        LazyColumn(Modifier.weight(1f).fillMaxWidth().imePadding()) {
            state.aiFallbackMessage?.let { message ->
                item(
                    key = "ai-fallback",
                ) { AiFallbackBanner(message, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), isBill = true) }
            }
            formSections(sections)
            item(key = "end") { Spacer(Modifier.height(32.dp)) }
        }
        NavigationBarClearance()
    }

    if (discarding) {
        // iOS's confirmation dialog (ViewsBillEditorView.swift:135-138): Discard Bill in red, Keep Editing.
        Prompt(
            stringResource(R.string.bill_discard_title),
            onDismiss = { discarding = false },
            buttons = {
                PromptButton(stringResource(R.string.bill_keep_editing), { discarding = false }, bold = true)
                PromptButton(stringResource(R.string.bill_discard), {
                    discarding = false
                    onCancel()
                }, color = ClearlistTheme.tokens.system.red)
            },
        ) {}
    }
    if (addingGuest) {
        Prompt(
            stringResource(R.string.bill_add_guest),
            onDismiss = {
                addingGuest = false
                guestName = ""
            },
            buttons = {
                PromptButton(stringResource(R.string.bill_cancel), {
                    addingGuest = false
                    guestName = ""
                })
                PromptButton(stringResource(R.string.bill_guest_add), {
                    actions.addGuest(guestName)
                    addingGuest = false
                    guestName = ""
                }, bold = true)
            },
        ) {
            PromptTextField(guestName, { guestName = it }, stringResource(R.string.bill_guest_name), onDone = {
                actions.addGuest(guestName)
                addingGuest = false
                guestName = ""
            })
        }
    }
    if (state.removal != null) {
        Prompt(
            stringResource(R.string.bill_remove_person, state.removalName),
            onDismiss = actions.cancelRemoval,
            buttons = {
                PromptButton(stringResource(R.string.bill_cancel), actions.cancelRemoval)
                PromptButton(stringResource(R.string.bill_remove), actions.confirmRemoval, color = ClearlistTheme.tokens.system.red)
            },
        ) { PromptMessage(stringResource(R.string.bill_remove_person_message)) }
    }
    state.skippedNote?.let { note ->
        Prompt(
            stringResource(R.string.bill_saved_with_note),
            onDismiss = {
                actions.dismissSkippedNote()
                onSavedClose()
            },
            buttons = {
                PromptButton(stringResource(R.string.bill_ok), {
                    actions.dismissSkippedNote()
                    onSavedClose()
                }, bold = true)
            },
        ) { PromptMessage(note) }
    }
    state.errorMessage?.let { message ->
        Prompt(
            stringResource(R.string.bill_save_failed),
            onDismiss = actions.dismissError,
            buttons = { PromptButton(stringResource(R.string.bill_ok), actions.dismissError, bold = true) },
        ) { PromptMessage(message) }
    }
}

private typealias Rows = List<@Composable (FormRowPosition) -> Unit>

// Where and When (iOS :156-189)

@Composable
private fun whereAndWhen(
    form: BillEditorForm,
    actions: BillEditorActions,
): FormSection {
    val colors = ClearlistTheme.colors
    val zone = remember { ZoneId.systemDefault() }
    val locale = LocalLocale.current.platformLocale
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    rows += { position ->
        FormRow(position) {
            BillTextField(
                form.merchant,
                { value -> actions.edit { it.copy(merchant = value) } },
                stringResource(R.string.bill_merchant_placeholder),
                Modifier.fillMaxWidth().testTag(BillTags.MERCHANT),
            )
        }
    }
    val date = form.date
    if (date != null) {
        rows += { position ->
            var picking by rememberSaveable { mutableStateOf(false) }
            FormRow(position) {
                BasicText(stringResource(R.string.bill_date), Modifier.weight(1f), style = formBody(colors.text))
                Box(Modifier.testTag(BillTags.DATE)) {
                    PickerCapsule(BillDates.text(BillDates.string(date), locale) ?: date.toString(), true, { picking = true })
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .testTag(BillTags.DATE_REMOVE)
                        .clickable(role = Role.Button) { actions.edit { it.copy(date = null) } }
                        .semantics { contentDescription = "" }
                        .defaultMinSize(minWidth = MinTouch, minHeight = MinTouch),
                    contentAlignment = Alignment.Center,
                ) { RemoveDateIcon() }
            }
            if (picking) {
                EventDateDialog(
                    date.atTime(12, 0).atZone(zone).toInstant(),
                    zone,
                    colors.accent,
                    onDismiss = { picking = false },
                    selectable = BillDates.EARLIEST..LocalDate.of(9999, 12, 31),
                ) { day ->
                    picking = false
                    actions.edit { it.copy(date = day) }
                }
            }
        }
    } else {
        rows += { position ->
            FormActionRow(
                position,
                stringResource(R.string.bill_add_date),
                onClick = { actions.edit { it.copy(date = LocalDate.now()) } },
                modifier = Modifier.testTag(BillTags.DATE),
            )
        }
    }
    rows += { position ->
        var choosing by rememberSaveable { mutableStateOf(false) }
        FormActionRow(
            position,
            stringResource(R.string.bill_currency),
            onClick = { choosing = true },
            value = form.currency,
            chevron = true,
            modifier = Modifier.testTag(BillTags.CURRENCY),
        )
        if (choosing) BillCurrencySheet(form.currency, { choosing = false }) { code -> actions.edit { it.copy(currency = code) } }
    }
    val footer = if (form.source == BillSource.SCAN && !form.currencyFromReceipt) stringResource(R.string.bill_currency_guessed) else null
    return FormSection(stringResource(R.string.bill_section_where), rows, footer = footer)
}

@Composable
private fun RemoveDateIcon() {
    val description = stringResource(R.string.bill_remove_date)
    BillSymbol("xmark.circle.fill", 17f, ClearlistTheme.colors.textSecondary, Modifier, description)
}

// Lines (iOS :191-252)

@Composable
private fun linesSection(
    form: BillEditorForm,
    actions: BillEditorActions,
): FormSection {
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    form.lines.forEachIndexed { index, line ->
        rows += { position ->
            SwipeActionsRow(
                trailing =
                    listOf(
                        SwipeAction(stringResource(R.string.bill_delete_line), "trash", ClearlistTheme.tokens.system.red) {
                            actions.edit { f -> f.copy(lines = f.lines.filter { it.id != line.id }) }
                        },
                    ),
            ) { LineRow(index, line, actions, position) }
        }
    }
    rows += { position ->
        FormActionRow(
            position,
            stringResource(R.string.bill_add_line),
            onClick = { actions.edit { it.copy(lines = it.lines + BillEditorForm.Line()) } },
            symbol = "plus.circle.fill",
            modifier = Modifier.testTag(BillTags.ADD_LINE),
        )
    }
    if (form.hasTooManyLines) {
        rows += { position ->
            FormRow(position) {
                BasicText(
                    BillStoreError.TooManyLines().message.orEmpty(),
                    Modifier.testTag(BillTags.TOO_MANY_LINES),
                    style = billText(AppTextStyle.FOOTNOTE, WarningText.color()),
                )
            }
        }
    }
    val keys: List<Any> = form.lines.map { it.id } + "add-line" + (if (form.hasTooManyLines) listOf("too-many") else emptyList())
    return FormSection(stringResource(R.string.bill_section_lines), rows, rowKeys = keys)
}

@Composable
private fun LineRow(
    index: Int,
    line: BillEditorForm.Line,
    actions: BillEditorActions,
    position: FormRowPosition,
) {
    val stacked = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE
    val update: (BillEditorForm.Line) -> Unit = { new ->
        actions.edit { f ->
            f.copy(
                lines =
                    f.lines.map {
                        if (it.id ==
                            line.id
                        ) {
                            new
                        } else {
                            it
                        }
                    },
            )
        }
    }
    FormRow(position) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BillTextField(line.name, {
                update(line.copy(name = it))
            }, stringResource(R.string.bill_line_name), Modifier.fillMaxWidth().testTag(BillTags.lineName(index)))
            val quantity: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    // What is typed is kept as typed (it can be cleared and retyped); a number clamps to 1…999 (iOS :225-228).
                    var typed by remember(line.id, line.quantity) { mutableStateOf(line.quantity.toString()) }
                    // The placeholder stays short ("Qty"); the field is read aloud as "Quantity" (iOS `.accessibilityLabel`).
                    val spoken = stringResource(R.string.bill_line_quantity_label)
                    BillTextField(
                        typed,
                        { text ->
                            val quantity = BillQuantity.parse(text)
                            typed = quantity?.toString() ?: ""
                            if (quantity != null) update(line.copy(quantity = quantity))
                        },
                        stringResource(R.string.bill_line_quantity),
                        Modifier
                            .widthIn(min = 40.dp, max = 56.dp)
                            .semantics { contentDescription = spoken }
                            .testTag(BillTags.lineQuantity(index)),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textAlign = TextAlign.Center,
                    )
                    QuantityStepper(line.quantity, { update(line.copy(quantity = it)) }, BillTags.lineStepper(index))
                }
            }
            val price: @Composable (Modifier) -> Unit = { modifier ->
                BillTextField(
                    line.totalText,
                    { update(line.copy(totalText = it)) },
                    stringResource(R.string.bill_line_total),
                    modifier.testTag(BillTags.lineTotal(index)),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textAlign = if (stacked) TextAlign.Start else TextAlign.End,
                )
            }
            if (stacked) {
                quantity()
                price(Modifier.fillMaxWidth())
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    quantity()
                    Spacer(Modifier.width(12.dp))
                    price(Modifier.weight(1f))
                }
            }
        }
    }
}

/** A quantity stepper (iOS `Stepper`, 1…999): minus and plus on the field colour. */
@Composable
internal fun QuantityStepper(
    value: Int,
    onChange: (Int) -> Unit,
    tag: String,
) {
    val colors = ClearlistTheme.colors
    // iOS names the stepper "Quantity" (`Stepper("Quantity", ...)`, :258): each button says what it changes.
    val label = stringResource(R.string.bill_line_quantity_label)
    Row(Modifier.then(if (tag.isEmpty()) Modifier else Modifier.testTag(tag)).background(colors.field, CircleShape).clip(CircleShape)) {
        listOf("−" to -1, "+" to 1).forEach { (glyph, step) ->
            Box(
                // 36 tall, which Compose's touch reach takes to 48; 48 wide, as nothing beside a half can reach for it
                // (iOS's Stepper halves are about 47 pt).
                Modifier
                    .heightIn(min = 36.dp)
                    .widthIn(min = MinTouch)
                    .semantics { contentDescription = "$label $glyph" }
                    .clickable(enabled = value + step in 1..999, role = Role.Button) { onChange((value + step).coerceIn(1, 999)) },
                contentAlignment = Alignment.Center,
            ) { BasicText(glyph, style = billText(20f, if (value + step in 1..999) colors.text else formSecondaryText())) }
        }
    }
}

// Extras (iOS :254-291)

@Composable
private fun extrasSection(
    form: BillEditorForm,
    actions: BillEditorActions,
): FormSection {
    val taxIncluded = form.taxIncludedMinor?.takeIf { it > 0 }
    val sentences = rememberBillSentences()
    val footer = taxIncluded?.let { stringResource(R.string.bill_tax_included, sentences.money(it, form.currency)) }
    val rows: Rows =
        listOf(
            { position ->
                ExtraRow(
                    position,
                    stringResource(R.string.bill_service),
                    form.serviceText,
                    form.serviceSplit,
                    "service",
                    actions,
                    { f, t -> f.copy(serviceText = t) },
                    { f, s -> f.copy(serviceSplit = s) },
                )
            },
            { position ->
                ExtraRow(
                    position,
                    stringResource(R.string.bill_tip),
                    form.tipText,
                    form.tipSplit,
                    "tip",
                    actions,
                    { f, t -> f.copy(tipText = t) },
                    { f, s -> f.copy(tipSplit = s) },
                )
            },
            { position ->
                ExtraRow(
                    position,
                    stringResource(R.string.bill_tax_added),
                    form.taxText,
                    form.taxSplit,
                    "tax",
                    actions,
                    { f, t -> f.copy(taxText = t) },
                    { f, s -> f.copy(taxSplit = s) },
                )
            },
            { position ->
                ExtraRow(
                    position,
                    stringResource(R.string.bill_discount),
                    form.discountText,
                    form.discountSplit,
                    "discount",
                    actions,
                    { f, t -> f.copy(discountText = t) },
                    { f, s -> f.copy(discountSplit = s) },
                )
            },
        )
    return FormSection(stringResource(R.string.bill_section_extras), rows, footer = footer)
}

@Composable
private fun ExtraRow(
    position: FormRowPosition,
    title: String,
    text: String,
    split: BillSplit,
    id: String,
    actions: BillEditorActions,
    setText: (BillEditorForm, String) -> BillEditorForm,
    setSplit: (BillEditorForm, BillSplit) -> BillEditorForm,
) {
    val colors = ClearlistTheme.colors
    var menu by remember { mutableStateOf(false) }
    FormRow(position) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(title, Modifier.weight(1f), style = formBody(colors.text))
                Spacer(Modifier.width(8.dp))
                BillTextField(
                    text,
                    { value -> actions.edit { setText(it, value) } },
                    "0",
                    Modifier.widthIn(min = 80.dp, max = 160.dp).testTag(BillTags.extra(id)).semantics { contentDescription = title },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textAlign = TextAlign.End,
                )
            }
            Box {
                Row(
                    Modifier.testTag(BillTags.split(id)).clickable(role = Role.DropdownList) { menu = true }.heightIn(min = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(stringResource(R.string.bill_split), style = billText(AppTextStyle.SUBHEADLINE, colors.text))
                    BasicText(
                        stringResource(if (split == BillSplit.PRO_RATA) R.string.bill_split_pro_rata else R.string.bill_split_equal),
                        style = billText(AppTextStyle.SUBHEADLINE, colors.accent),
                    )
                    BillSymbol("chevron.up.chevron.down", 12f, colors.accent)
                }
                ContextMenu(
                    expanded = menu,
                    onDismiss = { menu = false },
                    entries =
                        listOf(
                            MenuEntry(stringResource(R.string.bill_split_pro_rata), null, checked = split == BillSplit.PRO_RATA) {
                                actions.edit { setSplit(it, BillSplit.PRO_RATA) }
                            },
                            MenuEntry(stringResource(R.string.bill_split_equal), null, checked = split == BillSplit.EQUAL) {
                                actions.edit { setSplit(it, BillSplit.EQUAL) }
                            },
                        ),
                )
            }
        }
    }
}

// Totals (iOS :293-334)

@Composable
private fun totalsSection(form: BillEditorForm): FormSection {
    val colors = ClearlistTheme.colors
    val sentences = rememberBillSentences()
    val problems = form.problems()
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    rows += { position ->
        FormRow(position, Modifier.testTag(BillTags.LINES_TOTAL).semantics(mergeDescendants = true) {}) {
            BasicText(stringResource(R.string.bill_lines_total), Modifier.weight(1f), style = formBody(colors.text))
            BasicText(sentences.money(form.linesTotal(), form.currency), style = formBody(colors.text).copy(fontFeatureSettings = "tnum"))
        }
    }
    rows += { position ->
        FormRow(position, Modifier.testTag(BillTags.TOTAL).semantics(mergeDescendants = true) {}) {
            BasicText(
                stringResource(R.string.bill_total),
                Modifier.weight(1f),
                style = formBody(colors.text).copy(fontWeight = FontWeight.SemiBold),
            )
            BasicText(
                form.billTotal()?.let { sentences.money(it, form.currency) } ?: "—",
                style = formBody(colors.text).copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
            )
        }
    }
    for (problem in problems) {
        when (problem) {
            is BillMath.Problem.TotalMismatch ->
                rows += { position ->
                    FormRow(position) {
                        BasicText(
                            stringResource(R.string.bill_total_mismatch, sentences.money(problem.printed, form.currency)),
                            Modifier.testTag(BillTags.TOTAL_MISMATCH),
                            style = billText(AppTextStyle.FOOTNOTE, WarningText.color()),
                        )
                    }
                }
            BillMath.Problem.DiscountExceedsItems ->
                rows += { position ->
                    FormRow(position) {
                        BasicText(
                            stringResource(R.string.bill_discount_too_big),
                            Modifier.testTag(BillTags.DISCOUNT_TOO_BIG),
                            style = billText(AppTextStyle.FOOTNOTE, WarningText.color()),
                        )
                    }
                }
            BillMath.Problem.TooLarge ->
                rows += { position ->
                    FormRow(position) {
                        BasicText(
                            BillStoreError.TooLarge().message.orEmpty(),
                            Modifier.testTag(BillTags.TOO_LARGE),
                            style = billText(AppTextStyle.FOOTNOTE, WarningText.color()),
                        )
                    }
                }
            else -> Unit
        }
    }
    return FormSection(null, rows)
}

// Who Was There? (iOS :336-380, :405-438)

@Composable
private fun peopleSection(
    state: BillEditorState,
    actions: BillEditorActions,
    addGuest: () -> Unit,
): FormSection {
    val colors = ClearlistTheme.colors
    val form = state.form
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    for (person in form.people) {
        if (person.isGuest) {
            rows += { position ->
                SwipeActionsRow(
                    trailing =
                        listOf(
                            SwipeAction(stringResource(R.string.bill_remove), "trash", ClearlistTheme.tokens.system.red) {
                                actions.requestRemoval(person.key)
                            },
                        ),
                ) {
                    FormRow(position, Modifier.semantics(mergeDescendants = true) {}) {
                        BasicText(person.name, style = formBody(colors.text))
                        Spacer(Modifier.width(8.dp))
                        GuestBadge()
                    }
                }
            }
        } else {
            rows += { position ->
                FormToggleRow(
                    position,
                    person.name,
                    person.included,
                    { on ->
                        if (on) {
                            actions.edit { f ->
                                f.copy(
                                    people =
                                        f.people.map {
                                            if (it.key ==
                                                person.key
                                            ) {
                                                it.copy(included = true)
                                            } else {
                                                it
                                            }
                                        },
                                )
                            }
                        } else {
                            actions.requestRemoval(person.key)
                        }
                    },
                    Modifier.testTag(BillTags.person(person.name)),
                    enabled = !(person.isMe && state.isNew),
                )
            }
        }
    }
    rows += { position ->
        FormActionRow(
            position,
            stringResource(R.string.bill_add_guest_action),
            onClick = addGuest,
            symbol = "person.badge.plus",
            modifier = Modifier.testTag(BillTags.ADD_GUEST),
        )
    }
    if (state.suggestions.isNotEmpty()) {
        rows += { position ->
            FormRow(position) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (name in state.suggestions) {
                        BasicText(
                            "+ $name",
                            Modifier
                                .testTag(BillTags.suggest(name))
                                .heightIn(min = 36.dp)
                                .border(1.dp, colors.separator, RoundedCornerShape(50))
                                .clickable(role = Role.Button) { actions.addGuest(name) }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            style = billText(AppTextStyle.SUBHEADLINE, colors.accent),
                        )
                    }
                }
            }
        }
    }
    return FormSection(stringResource(R.string.bill_section_people), rows)
}

// Who's Paying? (iOS :382-401)

@Composable
private fun payingSection(
    form: BillEditorForm,
    actions: BillEditorActions,
): FormSection {
    val colors = ClearlistTheme.colors
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    rows += { position ->
        FormRow(position) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .testTag(BillTags.MODE)
                    .background(colors.field, RoundedCornerShape(10.dp))
                    .padding(2.dp),
            ) {
                val modes =
                    listOf(
                        BillMode.ONE_PAID to R.string.bill_mode_one_paid,
                        BillMode.PAY_AT_TABLE to R.string.bill_mode_pay_at_table,
                    )
                modes.forEach { (mode, label) ->
                    val on = form.mode == mode
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp)
                            .background(
                                if (on) colors.surface else androidx.compose.ui.graphics.Color.Transparent,
                                RoundedCornerShape(8.dp),
                            ).clickable(role = Role.RadioButton) { actions.edit { it.copy(mode = mode) } }
                            .semantics { selected = on }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            stringResource(label),
                            style =
                                billText(
                                    AppTextStyle.SUBHEADLINE,
                                    colors.text,
                                    if (on) FontWeight.SemiBold else FontWeight.Normal,
                                ).copy(textAlign = TextAlign.Center),
                        )
                    }
                }
            }
        }
    }
    if (form.mode == BillMode.ONE_PAID) {
        rows += { position ->
            var menu by remember { mutableStateOf(false) }
            val payer = form.effectivePayer
            FormRow(position, Modifier.testTag(BillTags.PAYER).clickable(role = Role.DropdownList) { menu = true }) {
                BasicText(stringResource(R.string.bill_paid_by), Modifier.weight(1f), style = formBody(colors.text))
                BasicText(
                    form.included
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
                        form.included.map { person ->
                            MenuEntry(person.name, null, checked = person.key == payer) { actions.edit { it.copy(payer = person.key) } }
                        },
                )
            }
        }
    }
    return FormSection(stringResource(R.string.bill_section_paying), rows)
}
