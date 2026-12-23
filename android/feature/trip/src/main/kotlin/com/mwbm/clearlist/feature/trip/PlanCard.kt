package com.mwbm.clearlist.feature.trip

import android.content.ClipData
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.CheckboxButton
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.CrossOutFade
import com.mwbm.clearlist.core.designsystem.component.ItemLinkChip
import com.mwbm.clearlist.core.designsystem.component.LinkChip
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.PlanDrag
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.VoteTally
import com.mwbm.clearlist.core.featureslogic.VoteText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.openLink
import java.time.ZoneId

/**
 * What a plan card's menu, swipes and TalkBack actions do; the screen supplies them (iOS `PlanActions`,
 * ViewsPlanCard.swift:14-28). [moveEarlier] and [moveLater] are null at the day's ends and in Ideas.
 */
internal class PlanActions(
    val open: () -> Unit,
    val toggleCheck: () -> Unit,
    val toggleCrossOut: () -> Unit,
    val moveToDay: (String) -> Unit,
    val moveToIdeas: () -> Unit,
    val moveToStop: (ClearList) -> Unit,
    val delete: () -> Unit,
    /** The stop's days (for "Move to Day") with their "Sun 2 Jun" titles. */
    val days: List<String>,
    /** The other stops of the trip (for "Move to Stop"). */
    val stops: List<ClearList>,
    val moveEarlier: (() -> Unit)? = null,
    val moveLater: (() -> Unit)? = null,
    /**
     * "Move to Stop" is a copy plus a removal (docs/groups/DESIGN.md D27): where the rules don't let this person remove the plan, the
     * menu says "Copy to…" (iOS `PlanActions.movesAsCopy`, `ItemMove.stopTitle`). A duplicate is the worst case, never a loss.
     */
    val movesAsCopy: Boolean = false,
    /**
     * F2 §4.1: the plan's start as a minute of its day in the stop's zone; null clears it (`TripPlanEdits.setTime`). Null
     * where the time can't be set here (iOS `PlanActions.setTime`).
     */
    val setTime: ((Int?) -> Unit)? = null,
    /** F2 §9.1: today, in the stop's zone, when it's one of [days] (`TripToday.day`), for "Move to Today"; else null. */
    val today: String? = null,
)

/**
 * A plan as a card (iOS `PlanCard`, ViewsPlanCard.swift), shared by the stop agenda and the Day screen: a check button
 * (`plan-check-<uuid>`), the time, the name, one secondary line (place, booking, cost) and the link chip, in one card
 * (`plan-<uuid>`) that opens Item Details. It checks and crosses out like a list row (M2): with Double Tap a double tap crosses
 * out and a single tap waits for the window; the long-press menu always has Cross Out. Dragging it (a long press, then moving)
 * carries `clearlist-plan:<uuid>`; every drag has the menu's and TalkBack's equivalents. On a day, the time is a button
 * (`plan-time-<uuid>`) and the menu has "Set Time…": both open a time picker (`plan-time-picker`, F2 §4.1).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlanCard(
    item: ListItem,
    zone: ZoneId,
    deviceZone: ZoneId,
    accent: androidx.compose.ui.graphics.Color,
    access: TripAccess,
    actions: PlanActions,
    crossOutGesture: CrossOutGesture,
    modifier: Modifier = Modifier,
    isIdea: Boolean = false,
    /** Set on a shared trip's live Idea cards while votes are shown (M9c §A6; iOS `PlanCard.vote`). */
    vote: PlanVoteUi? = null,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val uuid = item.id.toString().lowercase()
    val canCrossOut = access.canEdit && !item.isChecked
    // Double Tap mode: only an unchecked plan an editor can change waits for a second tap (iOS `usesDoubleTap`).
    val doubleTapCrossesOut = canCrossOut && crossOutGesture == CrossOutGesture.DOUBLE_TAP
    val fade = CrossOutFade.alpha(item.isCrossedOut, false)
    var menuOpen by remember { mutableStateOf(false) }
    var editingTime by remember { mutableStateOf(false) }
    // A plan on a day that this person may edit (F2 §4.1). Ideas and viewers keep the time as text.
    val setTime = actions.setTime.takeIf { access.canEdit && !isIdea && item.dayDate != null }
    val setTimeLabel = stringResource(R.string.plan_set_time)
    val use24Hour = rememberUse24Hour()
    val done = stringResource(R.string.plan_done)
    val notDone = stringResource(R.string.plan_not_done)
    val label =
        TripText.planLabel(
            item.name,
            item.startAt,
            item.endAt,
            item.durationMinutes,
            zone,
            item.place?.name,
            item.bookingRef,
            item.costMinor,
            item.currency,
            item.isChecked,
            item.isCrossedOut,
        )
    val yourTime = item.startAt?.let { TripText.yourTime(it, zone, deviceZone) }
    val moveTo = stringResource(R.string.plan_move_to_action)
    val crossOut = stringResource(if (item.isCrossedOut) R.string.menu_restore_crossed_out else R.string.menu_cross_out)
    val moveEarlier = stringResource(R.string.plan_move_earlier)
    val moveLater = stringResource(R.string.plan_move_later)
    val ideasLabel = stringResource(R.string.plan_move_to_ideas)
    val deleteLabel = stringResource(R.string.plan_delete)
    val a11yActions =
        buildList {
            if (access.canEdit) {
                add(CustomAccessibilityAction(if (item.isChecked) notDone else done) { true.also { actions.toggleCheck() } })
                if (canCrossOut) add(CustomAccessibilityAction(crossOut) { true.also { actions.toggleCrossOut() } })
                if (setTime != null) add(CustomAccessibilityAction(setTimeLabel) { true.also { editingTime = true } })
                actions.moveEarlier?.let { go -> add(CustomAccessibilityAction(moveEarlier) { true.also { go() } }) }
                actions.moveLater?.let { go -> add(CustomAccessibilityAction(moveLater) { true.also { go() } }) }
                // Never "Move to <the plan's current day>".
                for (day in actions.days.filter { it != item.dayDate }) {
                    add(CustomAccessibilityAction(moveTo.format(TripText.headerDate(day))) { true.also { actions.moveToDay(day) } })
                }
                if (item.dayDate != null) add(CustomAccessibilityAction(ideasLabel) { true.also { actions.moveToIdeas() } })
                for (stop in actions.stops) {
                    add(
                        CustomAccessibilityAction(moveTo.format(stop.name)) { true.also { actions.moveToStop(stop) } },
                    )
                }
                add(CustomAccessibilityAction(deleteLabel) { true.also { actions.delete() } })
            }
        }
    val menu = planMenu(item, access, canCrossOut, actions, vote.takeIf { isIdea }, setTime?.let { { editingTime = true } })
    val shape = RoundedCornerShape(12.dp)
    val details: @Composable (Modifier) -> Unit = { frame ->
        Column(
            frame
                .heightIn(min = MinTouch)
                .combinedClickable(
                    role = Role.Button,
                    onClick = actions.open,
                    onDoubleClick = if (doubleTapCrossesOut) actions.toggleCrossOut else null,
                ).semantics {
                    testTag = "plan-$uuid"
                    contentDescription = label
                    role = Role.Button
                    if (yourTime != null) stateDescription = yourTime
                    customActions = a11yActions
                }.padding(vertical = 6.dp),
            verticalArrangement =
                androidx.compose.foundation.layout.Arrangement
                    .spacedBy(2.dp),
        ) {
            val secondary = if (isIdea || item.isChecked) colors.textTertiary else colors.textSecondary
            TripText.planTime(item.startAt, item.endAt, item.durationMinutes, zone)?.let { time ->
                val start = item.startAt
                if (setTime != null && start != null) {
                    // A button inside the card's button (as the link chip is), in the accent so it reads as one. Its taps come
                    // from its own frame grown over the card's top padding and 20 dp to its end (iOS `timeButton`), never over
                    // the name (F2 §9.2): Compose's widening of small targets to 48 dp would reach down over it, so it's off here.
                    val changeTime = stringResource(R.string.plan_change_time, TripText.time(start, zone, use24Hour = use24Hour))
                    val viewConfiguration = LocalViewConfiguration.current
                    val noWidening = remember(viewConfiguration) { NoTouchWidening(viewConfiguration) }
                    CompositionLocalProvider(LocalViewConfiguration provides noWidening) {
                        BasicText(
                            time,
                            Modifier
                                .alpha(fade)
                                .growTaps(top = TIME_HIT_TOP, bottom = TIME_HIT_BOTTOM, end = TIME_HIT_END)
                                .clickable(role = Role.Button) { editingTime = true }
                                .padding(top = TIME_HIT_TOP, bottom = TIME_HIT_BOTTOM, end = TIME_HIT_END)
                                .clearAndSetSemantics {
                                    testTag = "plan-time-$uuid"
                                    contentDescription = changeTime
                                    role = Role.Button
                                    onClick {
                                        editingTime = true
                                        true
                                    }
                                },
                            style = appNumber(13f, if (item.isChecked) colors.textTertiary else accent, FontWeight.SemiBold),
                        )
                    }
                } else {
                    BasicText(time, Modifier.alpha(fade), style = appNumber(13f, secondary, FontWeight.SemiBold))
                }
            }
            BasicText(
                item.name,
                Modifier.alpha(fade),
                style =
                    appText(17f, if (item.isChecked) colors.textSecondary else colors.text).copy(
                        textDecoration = if (item.isChecked || item.isCrossedOut) TextDecoration.LineThrough else null,
                    ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TripText.planDetails(item.place?.name, item.bookingRef, item.costMinor, item.currency)?.let { details ->
                BasicText(
                    details,
                    Modifier.alpha(fade),
                    style = appText(13f, colors.textSecondary),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val link = item.link
            val host = link?.let(LinkUrl::displayHost)
            if (link != null && host != null) {
                LinkChip(item.name, ItemLinkChip(host, null) { context.openLink(link) }, item.isChecked, Modifier.alpha(fade))
            }
        }
    }
    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(colors.surface, shape)
                .planLift(access.allowsDrag, menu.isNotEmpty(), PlanDrag.payload(item.id)) { menuOpen = true }
                .padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement =
                androidx.compose.foundation.layout.Arrangement
                    .spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                Modifier
                    .testTag("plan-check-$uuid")
                    .semantics { contentDescription = if (item.isChecked) done else notDone },
            ) {
                CheckboxButton(item.name, item.isChecked, accent, onToggle = { if (access.canEdit) actions.toggleCheck() })
            }
            val underText = vote != null && isIdea && LocalDensity.current.fontScale >= VOTE_UNDER_TEXT_FONT_SCALE
            if (vote != null && underText) {
                // At large text the button goes under the text so the name keeps its width (iOS: accessibility sizes).
                Column(Modifier.weight(1f)) {
                    details(Modifier.fillMaxWidth())
                    PlanVoteButton(vote, accent, uuid)
                }
            } else {
                details(Modifier.weight(1f))
                if (vote != null && isIdea) PlanVoteButton(vote, accent, uuid)
            }
        }
        ContextMenu(menuOpen, onDismiss = { menuOpen = false }, entries = menu, modifier = Modifier.widthIn(min = 250.dp))
    }
    if (editingTime && setTime != null) {
        PlanTimeDialog(item, zone, accent, use24Hour, onDismiss = { editingTime = false }) { minute ->
            editingTime = false
            setTime(minute)
        }
    }
}

/**
 * The plan's time (F2 §4.1; iOS `PlanCard.timePopover`, `plan-time-picker`): starts at the plan's time, else 09:00 (as Item
 * Details' Time switch does). OK sets it, once, so the day re-flows once and only when the minute changed; "No Time"
 * (`plan-time-none`) clears a timed plan's start, end and duration.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlanTimeDialog(
    item: ListItem,
    zone: ZoneId,
    accent: androidx.compose.ui.graphics.Color,
    use24Hour: Boolean,
    onDismiss: () -> Unit,
    onSet: (Int?) -> Unit,
) {
    val current = item.startAt?.let { TripTime.minuteOfDay(it, zone) }
    val start = current ?: DEFAULT_PLAN_MINUTE
    val picker = rememberTimePickerState(start / 60, start % 60, use24Hour)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("plan-time-picker"),
        title = { Text(stringResource(R.string.plan_time)) },
        text = { TimePicker(picker) },
        confirmButton = {
            // iOS's Done (`plan-time-done`): the time shown, so an untimed plan takes 09:00 as it opens.
            TextButton(
                {
                    val minute = picker.hour * 60 + picker.minute
                    if (minute != current) onSet(minute) else onDismiss()
                },
                Modifier.testTag("plan-time-done"),
            ) { Text(stringResource(android.R.string.ok), color = accent) }
        },
        dismissButton = {
            if (current != null) {
                TextButton({ onSet(null) }, Modifier.testTag("plan-time-none")) {
                    Text(stringResource(R.string.plan_no_time), color = accent)
                }
            } else {
                TextButton(onDismiss) { Text(stringResource(R.string.trip_cancel), color = accent) }
            }
        },
    )
}

private const val DEFAULT_PLAN_MINUTE = 9 * 60

/** The time button's taps reach into the card's top padding, the gap above the name and 20 dp to its end (F2 §9.2). */
private val TIME_HIT_TOP = 6.dp
private val TIME_HIT_BOTTOM = 2.dp
private val TIME_HIT_END = 20.dp

/**
 * Lays this out [top] + [bottom] shorter and [end] narrower, [top] higher: what it draws stays where it was and nothing around it
 * moves, while the modifiers after it (padded by as much) cover the grown frame, so their taps reach past its edges.
 */
private fun Modifier.growTaps(
    top: Dp,
    bottom: Dp,
    end: Dp,
): Modifier =
    layout { measurable, constraints ->
        val up = top.roundToPx()
        val tall = up + bottom.roundToPx()
        val wide = end.roundToPx()
        val placeable =
            measurable.measure(
                constraints.copy(
                    minWidth = constraints.minWidth + wide,
                    maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + wide else constraints.maxWidth,
                    minHeight = constraints.minHeight + tall,
                    maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight + tall else constraints.maxHeight,
                ),
            )
        layout((placeable.width - wide).coerceAtLeast(0), (placeable.height - tall).coerceAtLeast(0)) {
            // Start-aligned in either direction: right to left, the grown end is on the left, so the text stays at the start.
            placeable.placeRelative(0, -up)
        }
    }

/** The device's touch settings without Compose's widening of small targets to the 48 dp minimum (F2 §9.2). */
private class NoTouchWidening(
    base: ViewConfiguration,
) : ViewConfiguration by base {
    override val minimumTouchTargetSize: DpSize get() = DpSize.Zero
}

/** The card's context menu (iOS `PlanCard.menu` and `PlanMoveMenus`, ViewsPlanCard.swift). */
@Composable
private fun planMenu(
    item: ListItem,
    access: TripAccess,
    canCrossOut: Boolean,
    actions: PlanActions,
    vote: PlanVoteUi?,
    /** Opens the time picker (F2 §4.1); null where the time can't be set. */
    onSetTime: (() -> Unit)?,
): List<MenuEntry> {
    val viewDetails = stringResource(R.string.menu_view_details)
    val cross = stringResource(if (item.isCrossedOut) R.string.menu_restore_crossed_out else R.string.menu_cross_out)
    val earlier = stringResource(R.string.plan_move_earlier)
    val later = stringResource(R.string.plan_move_later)
    val toToday = stringResource(R.string.plan_move_to_today)
    val toDay = stringResource(R.string.plan_move_to_day)
    val toIdeas = stringResource(R.string.plan_move_to_ideas)
    val toStop = stringResource(if (actions.movesAsCopy) R.string.plan_copy_to_stop else R.string.plan_move_to_stop)
    val copyTo = stringResource(R.string.plan_copy_to_action)
    val delete = stringResource(R.string.plan_delete)
    val moveTo = stringResource(R.string.plan_move_to_action)
    val setTime = stringResource(R.string.plan_set_time)
    val voteLabel = stringResource(R.string.plan_vote)
    val removeVote = stringResource(R.string.plan_vote_remove)
    return buildList {
        add(MenuEntry(viewDetails, "info.circle", onClick = actions.open))
        // Viewers vote too, so this sits outside the editors-only entries (iOS `PlanCard.menu`, ViewsPlanCard.swift:164-169).
        if (vote != null) {
            add(
                MenuEntry(
                    if (vote.mine) removeVote else voteLabel,
                    if (vote.mine) "hand.thumbsup.fill" else "hand.thumbsup",
                    onClick = vote.toggle,
                ),
            )
        }
        if (!access.canEdit) return@buildList
        if (canCrossOut) {
            add(MenuEntry(cross, if (item.isCrossedOut) "arrow.uturn.backward" else "strikethrough", onClick = actions.toggleCrossOut))
        }
        onSetTime?.let { add(MenuEntry(setTime, "clock", onClick = it)) }
        actions.moveEarlier?.let { go -> add(MenuEntry(earlier, "arrow.up", onClick = go)) }
        actions.moveLater?.let { go -> add(MenuEntry(later, "arrow.down", onClick = go)) }
        // F2 §9.1: during the stop, a plan not on today moves there from the menu's top level (iOS `PlanMoveMenus`).
        actions.today?.takeIf { it != item.dayDate }?.let { today ->
            add(MenuEntry(toToday, "sun.max", onClick = { actions.moveToDay(today) }))
        }
        // Move to Day and Move to Stop are submenus in iOS; here each destination is a row under a small heading.
        if (actions.days.isNotEmpty()) {
            add(MenuEntry(toDay, null, header = true))
            for (day in actions.days) {
                add(MenuEntry(TripText.headerDate(day), "calendar", enabled = day != item.dayDate, onClick = { actions.moveToDay(day) }))
            }
        }
        if (item.dayDate != null) add(MenuEntry(toIdeas, "lightbulb", onClick = actions.moveToIdeas))
        if (actions.stops.isNotEmpty()) {
            add(MenuEntry(toStop, null, header = true))
            for (stop in actions.stops) {
                add(
                    MenuEntry(
                        (if (actions.movesAsCopy) copyTo else moveTo).format(stop.name),
                        "arrow.right.circle",
                        onClick = { actions.moveToStop(stop) },
                    ),
                )
            }
        }
        add(MenuEntry(delete, "trash", destructive = true, divided = true, onClick = actions.delete))
    }
}

private const val PLAN_CLIP_LABEL = "plan"

/**
 * A long press lifts the card (iOS `.draggable` with `.contextMenu`, which share the long press): moving the finger after it
 * carries [payload] (`clearlist-plan:<uuid>`) to a drop target; letting go without moving opens the menu ([onMenu]). TalkBack's long
 * click opens the menu too; every drag has the card's menu and actions as its equivalents.
 */
@OptIn(ExperimentalFoundationApi::class)
@Suppress("DEPRECATION")
@Composable
internal fun Modifier.planLift(
    drags: Boolean,
    menu: Boolean,
    payload: String,
    onMenu: () -> Unit,
): Modifier {
    if (!menu && !drags) return this
    val haptics =
        com.mwbm.clearlist.core.designsystem.haptics
            .rememberClearlistHaptics()
    val open by androidx.compose.runtime.rememberUpdatedState(onMenu)
    return semantics { onLongClick { true.also { open() } } }
        .dragAndDropSource(
            block = {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    haptics(com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic.MEDIUM)
                    // The press that lifted the card isn't also a tap on it.
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) {
                            if (menu) open()
                            break
                        }
                        if (drags && (change.position - press.position).getDistance() > viewConfiguration.touchSlop) {
                            startTransfer(DragAndDropTransferData(ClipData.newPlainText(PLAN_CLIP_LABEL, payload)))
                            break
                        }
                    }
                }
            },
        )
}

/** From this font scale the vote button sits under the text (iOS: accessibility type sizes; M9c §A6). */
internal const val VOTE_UNDER_TEXT_FONT_SCALE: Float = 1.5f

/**
 * The thumbs-up on an Idea card (iOS `PlanVoteButton`, ViewsPlanCard.swift:189-221; `plan-vote-<uuid>`): the count beside it once
 * anyone has voted, on a pill (the accent's tint when it's this person's vote). One element for TalkBack: "Vote", its state the
 * tally in words ([VoteText.value]), selected when it is this person's vote. At least 48 x 48 dp ([MinTouch]; iOS 44 pt).
 */
@Composable
internal fun PlanVoteButton(
    vote: PlanVoteUi,
    accent: androidx.compose.ui.graphics.Color,
    uuid: String,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val haptics = rememberClearlistHaptics()
    val label = stringResource(R.string.plan_vote)
    val value = VoteText.value(VoteTally(vote.count, vote.mine))
    val tint = if (vote.mine) accent else colors.textSecondary
    Box(
        modifier
            .sizeIn(minWidth = MinTouch, minHeight = MinTouch)
            .clickable(role = Role.Button) {
                haptics(ClearlistHaptic.LIGHT)
                vote.toggle()
            }.semantics(mergeDescendants = true) {
                testTag = "plan-vote-$uuid"
                contentDescription = label
                stateDescription = value
                selected = vote.mine
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .background(if (vote.mine) accent.copy(alpha = 0.15f) else colors.field, CircleShape)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement =
                androidx.compose.foundation.layout.Arrangement
                    .spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(if (vote.mine) "hand.thumbsup.fill" else "hand.thumbsup", 15f, tint)
            if (vote.count > 0) BasicText("${vote.count}", style = appNumber(15f, tint, FontWeight.SemiBold))
        }
    }
}
