package com.mwbm.clearlist.feature.analytics

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.tactile
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.designsystem.rememberMediumDate
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.SpendingExport
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** iOS has no identifiers on the sheet; these are the tags tests find its parts by. */
internal object ExportTags {
    const val FROM = "export-from"
    const val TO = "export-to"

    fun option(kind: SpendingExport): String = "export-${kind.name.lowercase().replace('_', '-')}"
}

/**
 * Export Spending (iOS `ExportSheet` in a sheet, from Analytics' Export Spending): its view model lives as long as this
 * showing does. A written export opens the Android share sheet; [onDismiss] runs once the sheet has slid away (Close,
 * a drag, Back).
 */
@Composable
public fun ExportSheet(onDismiss: () -> Unit) {
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Export needs a ViewModelStoreOwner" }
    val stores = remember(parent) { SheetStores.of(parent) }
    val owner = remember(stores, showing, parent) { stores.owner(showing, parent) }
    val viewModel = hiltViewModel<ExportViewModel>(owner, key = "export")
    val activity = LocalActivity.current
    DisposableEffect(stores, showing) { onDispose { if (activity?.isChangingConfigurations != true) stores.clear(showing) } }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // The file written: the share sheet opens with it, once.
    LaunchedEffect(state.exported) {
        state.exported?.let { file ->
            viewModel.exportShared()
            context.share(file)
        }
    }
    val actions =
        remember(viewModel) {
            ExportActions(viewModel::setStartDay, viewModel::setEndDay, viewModel::export, viewModel::dismissFailure)
        }
    ExportSheet(state, actions, onDismiss = {
        stores.clear(showing)
        onDismiss()
    })
}

private fun Context.share(file: ExportedFile) {
    try {
        startActivity(shareIntent(file))
    } catch (_: ActivityNotFoundException) {
        // No app can take it: as iOS's share sheet with nowhere to send, nothing happens.
    }
}

/** What the sheet's controls do. */
@Immutable
internal class ExportActions(
    val setStartDay: (LocalDate) -> Unit = {},
    val setEndDay: (LocalDate) -> Unit = {},
    val export: (SpendingExport) -> Unit = {},
    val dismissFailure: () -> Unit = {},
)

/**
 * The sheet for [state] (iOS `NavigationStack` at the large detent, no grabber): "Export Spending" and Done (top right,
 * as every sheet that only shows information), the Date Range card, the three option cards; "Preparing Export…" over
 * the content while a file is made; "Couldn't Export Spending".
 */
@Composable
internal fun ExportSheet(
    state: ExportState,
    actions: ExportActions,
    onDismiss: () -> Unit,
) {
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    var closed by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        if (!closed) {
            closed = true
            scope.launch {
                sheet.hide()
                dismissed()
            }
        }
    }
    val colors = ClearlistTheme.colors
    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = false, containerColor = colors.canvas) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(top = SHEET_BAR_HEIGHT)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                DateRange(state, actions)
                for (kind in SpendingExport.entries) OptionCard(kind) { actions.export(kind) }
                Spacer(Modifier.height(20.dp))
                BottomClearance()
            }
            // Over the whole sheet, the bar's background too; Done and the title stay above it, as iOS's toolbar does.
            if (state.isExporting) Preparing()
            SheetBar(stringResource(R.string.export_title), stringResource(R.string.export_done), close)
        }
    }
    state.failure?.let { reason ->
        AlertDialog(
            onDismissRequest = actions.dismissFailure,
            title = { Text(stringResource(R.string.export_failed)) },
            text = { Text(stringResource(R.string.export_failed_message, reason)) },
            confirmButton = { TextButton(onClick = actions.dismissFailure) { Text(stringResource(R.string.export_ok)) } },
        )
    }
}

private val SHEET_BAR_HEIGHT = 71.dp
private val SHEET_BAR_CENTRE = 38.5.dp

/** Clear of the navigation bar (or, drawn in place, the home indicator it stands in for). */
@Composable
private fun BottomClearance() {
    val inPlace = LocalSheetsInPlace.current
    Spacer(if (inPlace != null) Modifier.height(inPlace.bottomInset) else Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
}

/**
 * The sheet's bar (iOS 26's inline title in a large sheet): 71 tall, Done on glass 16 in at the trailing edge
 * (`.confirmationAction`) and the title centred, 38.5 below the sheet's top (export-*.png).
 */
@Composable
private fun SheetBar(
    title: String,
    done: String,
    onDone: () -> Unit,
) {
    Box(Modifier.fillMaxWidth().height(SHEET_BAR_HEIGHT).padding(horizontal = 16.dp)) {
        GlassButtons(Modifier.align(Alignment.TopEnd).padding(top = SHEET_BAR_CENTRE - BAR_HEIGHT / 2)) {
            Box(
                Modifier
                    .height(BAR_HEIGHT)
                    .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onDone)
                    .padding(horizontal = 15.dp),
                contentAlignment = Alignment.Center,
            ) { BasicText(done, style = systemText(17f, SystemLabel.primary()), maxLines = 1) }
        }
        BasicText(
            title,
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = SHEET_BAR_CENTRE - 11.dp, start = 100.dp, end = 100.dp)
                .semantics { heading() },
            style = appText(17f, SystemLabel.primary(), FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Date Range (iOS `dateRangeSection`): the title, then the two compact date pickers with "to" between, on the style's
 * card hugging its content.
 */
@Composable
private fun DateRange(
    state: ExportState,
    actions: ExportActions,
) {
    Column(Modifier.exportCard(Color.Transparent, fillWidth = false).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BasicText(
            stringResource(R.string.export_date_range),
            Modifier.semantics { heading() },
            style = appText(15f, SystemLabel.primary(), FontWeight.SemiBold),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DateButton(state.days.start, stringResource(R.string.export_from), ExportTags.FROM, actions.setStartDay)
            BasicText(stringResource(R.string.export_to_word), style = systemText(17f, SystemLabel.secondary()))
            DateButton(state.days.end, stringResource(R.string.export_to), ExportTags.TO, actions.setEndDay)
        }
    }
}

/**
 * A compact `DatePicker` (iOS `.labelsHidden()`, `.date`): the medium date on the system fill, a capsule; a tap opens
 * the calendar. TalkBack reads its hidden label ("From", "To") and the day.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateButton(
    day: LocalDate,
    label: String,
    tag: String,
    onPick: (LocalDate) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val locale = currentLocale()
    val dates = rememberMediumDate(locale)
    val text = remember(day, dates) { dates.format(day) }
    val shape = RoundedCornerShape(50)
    BasicText(
        text,
        Modifier
            .heightIn(min = 34.dp)
            .clip(shape)
            .background(tertiaryFill(), shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button) { picking = true }
            .semantics {
                contentDescription = label
                stateDescription = text
            }.testTag(tag)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        style = systemText(17f, SystemLabel.primary()),
        maxLines = 1,
    )
    if (picking) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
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

/**
 * An export's card (iOS `exportOptionCard`): its symbol in the brand colour, its title and what it holds, and the share
 * glyph; the style's card washed in the brand colour (Tint), pressed as iOS's tactile buttons are.
 */
@Composable
private fun OptionCard(
    kind: SpendingExport,
    onClick: () -> Unit,
) {
    val brand = ClearlistTheme.tokens.brand
    val (title, description, symbol) =
        when (kind) {
            SpendingExport.ALL_RECEIPTS -> Triple(R.string.export_all_receipts, R.string.export_all_receipts_description, "doc.text.fill")
            SpendingExport.MONTHLY_SUMMARY ->
                Triple(R.string.export_monthly_summary, R.string.export_monthly_summary_description, "chart.bar.fill")
            SpendingExport.ITEM_PRICES -> Triple(R.string.export_item_prices, R.string.export_item_prices_description, "tablecells.fill")
        }
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .tactile(source)
            .exportCard(brand)
            .clickable(source, ripple(), role = Role.Button, onClick = onClick)
            .testTag(ExportTags.option(kind))
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) { Symbol(symbol, 24f, brand) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(stringResource(title), style = appText(16f, SystemLabel.primary(), FontWeight.SemiBold))
            BasicText(stringResource(description), style = appText(13f, SystemLabel.secondary()))
        }
        Symbol("square.and.arrow.up", 17f, SystemLabel.secondary())
    }
}

/**
 * iOS `cardStyle(accentColor:)` (UtilitiesTheme.swift:63-93): the style's card, Tint's washed in [accent] at 12%, Ledger's
 * and Compact's ringed; full width unless it hugs its content.
 */
@Composable
private fun Modifier.exportCard(
    accent: Color,
    fillWidth: Boolean = true,
): Modifier {
    val card = ClearlistTheme.metrics.card
    return this
        .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
        .clip(card.shape)
        .background(card.fill, card.shape)
        .background(accent.copy(alpha = accent.alpha * card.accentWashAlpha), card.shape)
        .then(card.border?.let { Modifier.border(1.dp, it, card.shape) } ?: Modifier)
}

/**
 * "Preparing Export…" (iOS's overlay): the sheet dimmed by black at 30% (`ignoresSafeArea`), and a spinner and the
 * words in white on a frosted panel (iOS's `.ultraThinMaterial`, drawn flat), centred between the bar and the foot.
 */
@Composable
private fun Preparing() {
    val text = stringResource(R.string.export_preparing)
    val inPlace = LocalSheetsInPlace.current
    val foot =
        if (inPlace !=
            null
        ) {
            Modifier.padding(bottom = inPlace.bottomInset)
        } else {
            Modifier.windowInsetsPadding(WindowInsets.navigationBars)
        }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.3f))
            // Taps stop here, as on the overlay iOS draws over the cards.
            .pointerInput(Unit) { detectTapGestures {} }
            .padding(top = SHEET_BAR_HEIGHT)
            .then(foot)
            .semantics(mergeDescendants = true) { contentDescription = text },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .background(materialColor(), RoundedCornerShape(16.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(Modifier.height(24.dp).width(24.dp), color = SystemLabel.secondary(), strokeWidth = 2.5.dp)
            BasicText(text, style = appText(15f, Color.White))
        }
    }
}

/** `.ultraThinMaterial` over a dimmed sheet, as a flat colour. */
@Composable
@ReadOnlyComposable
private fun materialColor(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xCC2C2C2E) else Color(0xCCB8B8BA)

/** UIKit's `tertiarySystemFill` (the compact date picker's capsule): #767680 at 12%, 24% in dark mode. */
@Composable
@ReadOnlyComposable
private fun tertiaryFill(): Color = Color(0xFF767680).copy(alpha = if (ClearlistTheme.tokens.darkMode) 0.24f else 0.12f)

/** Text iOS sets without a font of its own (the pickers' dates, "to", Close): the system font. */
@Composable
@ReadOnlyComposable
private fun systemText(
    size: Float,
    color: Color,
): TextStyle = AppFont.app(ClearlistStyle.NATIVE, size).copy(color = color)

/** UIKit's label colours (SwiftUI `.primary`, `.secondary`), which the sheet draws its text in whatever the style. */
private object SystemLabel {
    @Composable
    @ReadOnlyComposable
    fun primary(): Color = if (ClearlistTheme.tokens.darkMode) Color.White else Color.Black

    @Composable
    @ReadOnlyComposable
    fun secondary(): Color = if (ClearlistTheme.tokens.darkMode) Color(0x99EBEBF5) else Color(0x993C3C43)
}
