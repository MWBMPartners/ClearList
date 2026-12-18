package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.MatrixRun
import com.mwbm.clearlist.core.data.OptimiseEdits
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.DayMapLayout
import com.mwbm.clearlist.core.featureslogic.DayOptimise
import com.mwbm.clearlist.core.featureslogic.OptimisePlan
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// "Optimise Day" (holiday plan M9a, docs/plans/designs/M9a-now-next-map-optimise.md §4.6; iOS ViewsOptimiseDaySheet.swift): a sheet from the
// Day screen's toolbar. It checks travel times (cache, the `places` function, straight-line estimates: TripViewModel.optimise), shows the day
// in the quickest order with the time it saves, and applies it on "Use This Order". The Day screen shows the undo toast.
//   optimise-sheet, optimise-close, optimise-loading, optimise-saving, optimise-row-<uuid>, optimise-moved-<uuid>, optimise-apply,
//   optimise-cancel, optimise-already, optimise-done, optimise-rules, optimise-estimates, optimise-changed; the toolbar's day-optimise.
// Deviation: the sheet is the design system's (LocalSheetWindow), as the Day map's and the other trip sheets are, not a Material ModalBottomSheet.

/**
 * Whether the Day screen shows its Optimise Day button (iOS `canOptimise`, ViewsTripDayView.swift:133): the person can edit, the day is today
 * or later in the stop's zone, and two to twenty plans can move.
 */
internal fun showsOptimiseButton(
    state: TripState,
    stop: ClearList,
    day: String,
    now: Instant,
): Boolean =
    state.access.canEdit &&
        day >= TripTime.localDate(now, state.zone(stop)) &&
        DayOptimise.isEligible(OptimiseEdits.plans(state.items(stop.id), day, state.defaultTravelMode))

/**
 * The detents the sheet offers (iOS `presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.medium, .large])`): at accessibility
 * font scales the medium sheet would show no rows and truncate its labels, so it opens fully expanded and stays there.
 */
internal fun optimiseDetents(accessible: Boolean): List<SheetDetent> =
    if (accessible) listOf(SheetDetent.Large) else listOf(SheetDetent.Medium, SheetDetent.Large)

/**
 * The sheet (`optimise-sheet`), titled "Optimise Day": "Checking travel times…" with Cancel (`optimise-close`) while the run is out, then
 * the saving and the day in its new order with "Use This Order" and "Keep Current Order", or "Your plans are already in the quickest order."
 * with Done. Once the run is back the bar drops Cancel: Keep Current Order or Done would do the same. [OptimiseUi.changed] adds the
 * "The Day Changed" alert, whose OK closes the sheet.
 */
@Composable
internal fun OptimiseSheet(
    ui: OptimiseUi,
    stop: ClearList,
    state: TripState,
    onApply: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val accessible = DayMapLayout.isAccessible(LocalDensity.current.fontScale)
    val sheet =
        rememberClearlistSheetState(
            optimiseDetents(accessible),
            if (accessible) SheetDetent.Large else LocalStopSheetDetent.current,
        )
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(onClose)
    val dismiss: () -> Unit = {
        scope.launch {
            sheet.hide()
            close()
        }
    }
    val title = stringResource(R.string.optimise_day)
    // Cancel only while travel times load. After that the buttons below are the way out (Use This Order or Keep Current Order,
    // or Done when the day is already quickest): Cancel would do the same as Keep or Done.
    val loading = ui.run == null
    LocalSheetWindow.current.Show(sheet, { close() }, showsGrabber = false, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize().testTag("optimise-sheet").semantics { paneTitle = title }) {
            SheetBar(
                title,
                height = FORM_BAR_HEIGHT,
                centre = FORM_BAR_CENTRE,
                leading = {
                    if (loading) {
                        SheetButton(
                            stringResource(R.string.optimise_close),
                            appText(17f, colors.text),
                            modifier = Modifier.testTag("optimise-close"),
                        ) { dismiss() }
                    }
                },
            )
            val run = ui.run
            if (run == null) {
                OptimiseLoading()
            } else {
                OptimiseResult(run, stop, state, ui.day, onApply = onApply, onKeep = dismiss)
            }
        }
    }
    if (ui.changed) {
        Prompt(
            stringResource(R.string.optimise_changed_title),
            onDismiss = onClose,
            buttons = {
                PromptButton(stringResource(R.string.optimise_changed_ok), onClose, Modifier.testTag("optimise-changed"), bold = true)
            },
        ) { PromptMessage(stringResource(R.string.optimise_changed_message)) }
    }
}

@Composable
private fun OptimiseLoading() {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = colors.textSecondary, strokeWidth = 2.dp)
        BasicText(
            stringResource(R.string.optimise_loading),
            Modifier.testTag("optimise-loading"),
            style = appText(15f, colors.textSecondary),
        )
    }
}

@Composable
private fun OptimiseResult(
    run: MatrixRun,
    stop: ClearList,
    state: TripState,
    day: String,
    onApply: () -> Unit,
    onKeep: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val worth = DayOptimise.isWorthApplying(run.result)
    val zone = state.zone(stop)
    val items = TripPlanEdits.plans(state.items(stop.id), day).associateBy { it.id.toString().lowercase() }
    Column(Modifier.fillMaxSize()) {
        if (worth) {
            // The minutes are floored, so the headline never overclaims.
            BasicText(
                stringResource(R.string.optimise_saving, TripText.duration((run.result.saved / SECONDS_PER_MINUTE).toInt())),
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .semantics { heading() }
                    .testTag("optimise-saving"),
                style = appText(20f, colors.text, FontWeight.SemiBold),
            )
        } else {
            BasicText(
                stringResource(R.string.optimise_already),
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).testTag("optimise-already"),
                style = appText(17f, colors.text, FontWeight.SemiBold),
            )
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            if (worth) {
                item {
                    BasicText(
                        stringResource(R.string.optimise_new_order),
                        Modifier.padding(horizontal = 20.dp, vertical = 6.dp).semantics { heading() },
                        style = appText(13f, colors.textSecondary, FontWeight.SemiBold),
                    )
                }
                val before = run.plans.map { it.id }
                val plans = run.plans.associateBy { it.id }
                items(
                    run.result.order
                        .withIndex()
                        .toList(),
                    key = { it.value },
                ) { (index, id) ->
                    val plan = plans[id]
                    val item = items[id]
                    if (plan != null && item != null) {
                        val moved = DayOptimise.isMovable(plan) && before.getOrNull(index) != id
                        OptimiseRow(plan, item, rowNumber(index, run.result.order, plans), moved, zone)
                    }
                }
            }
            item { OptimiseFootnotes(run) }
        }
        OptimiseButtons(worth, onApply, onKeep)
    }
}

/** 1-based among the waypoints; placeless and crossed-out plans have none. */
internal fun rowNumber(
    index: Int,
    order: List<String>,
    plans: Map<String, OptimisePlan>,
): Int? {
    val plan = plans[order[index]] ?: return null
    if (!DayOptimise.isWaypoint(plan)) return null
    return order.take(index + 1).count { id -> plans[id]?.let(DayOptimise::isWaypoint) == true }
}

/** A row's one spoken label: "2, Tate Modern, no time", plus ", moved". Rows without a number start at the name (iOS `OptimiseText.rowLabel`). */
internal fun optimiseRowLabel(
    number: Int?,
    name: String,
    time: String?,
    anyTime: String,
    moved: Boolean,
    movedWord: String,
): String {
    val parts = listOfNotNull(number?.toString(), name, time ?: anyTime.lowercase(Locale.ROOT))
    return parts.joinToString(", ") + if (moved) ", ${movedWord.lowercase(Locale.ROOT)}" else ""
}

/** A plan in the new order (`optimise-row-<uuid>`): one element; fixed plans' names are secondary; moved plans end with the arrows (`optimise-moved-<uuid>`). */
@Composable
private fun OptimiseRow(
    plan: OptimisePlan,
    item: ListItem,
    number: Int?,
    moved: Boolean,
    zone: ZoneId,
) {
    val colors = ClearlistTheme.colors
    val time = TripText.planTime(item.startAt, item.endAt, item.durationMinutes, zone)
    val anyTime = stringResource(R.string.plan_any_time)
    val label = optimiseRowLabel(number, item.name, time, anyTime, moved, stringResource(R.string.optimise_moved))
    val fixed = !DayOptimise.isMovable(plan)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .semantics {
                testTag = "optimise-row-${plan.id}"
                contentDescription = label
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            number?.toString().orEmpty(),
            Modifier.heightIn(min = 22.dp).clearAndSetSemantics {},
            style = appText(15f, colors.textSecondary, FontWeight.SemiBold),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(item.name, Modifier.clearAndSetSemantics {}, style = appText(17f, if (fixed) colors.textSecondary else colors.text))
            BasicText(time ?: anyTime, Modifier.clearAndSetSemantics {}, style = appText(13f, colors.textSecondary))
        }
        if (moved) {
            // The row's label says "moved", so the icon is only a mark (iOS hides it from VoiceOver).
            Box(Modifier.semantics { testTag = "optimise-moved-${plan.id}" }) {
                Symbol("arrow.up.arrow.down", 15f, colors.textSecondary)
            }
        }
    }
}

/** The rule, and whether some or all of the times are estimates (13 sp, secondary). */
@Composable
private fun OptimiseFootnotes(run: MatrixRun) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(stringResource(R.string.optimise_rules), Modifier.testTag("optimise-rules"), style = appText(13f, colors.textSecondary))
        if (run.usesEstimates || run.allEstimated) {
            BasicText(
                stringResource(if (run.allEstimated) R.string.optimise_all_estimates else R.string.optimise_some_estimates),
                Modifier.testTag("optimise-estimates"),
                style = appText(13f, colors.textSecondary),
            )
        }
    }
}

/** "Use This Order" and "Keep Current Order", or Done; stacked full width at accessibility text sizes. */
@Composable
private fun OptimiseButtons(
    worth: Boolean,
    onApply: () -> Unit,
    onKeep: () -> Unit,
) {
    val stacked = DayMapLayout.isAccessible(LocalDensity.current.fontScale)
    val buttons: List<Triple<Int, Boolean, () -> Unit>> =
        if (worth) {
            listOf(Triple(R.string.optimise_apply, true, onApply), Triple(R.string.optimise_keep, false, onKeep))
        } else {
            listOf(Triple(R.string.optimise_done, true, onKeep))
        }
    val tags = if (worth) listOf("optimise-apply", "optimise-cancel") else listOf("optimise-done")
    val content: @Composable (Modifier) -> Unit = { each ->
        buttons.forEachIndexed {
            index,
            (text, prominent, click),
            ->
            OptimiseButton(stringResource(text), prominent, tags[index], each, click)
        }
    }
    if (stacked) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            content(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            content(Modifier)
        }
    }
}

/** A capsule button, 48 dp tall: prominent in the accent, else outlined text on the field colour. */
@Composable
private fun OptimiseButton(
    text: String,
    prominent: Boolean,
    tag: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (prominent) colors.accentFill else colors.field, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text,
            style =
                appText(17f, if (prominent) colors.onAccentFill else colors.accent, FontWeight.SemiBold)
                    .copy(textAlign = TextAlign.Center),
        )
    }
}

private const val SECONDS_PER_MINUTE = 60L
