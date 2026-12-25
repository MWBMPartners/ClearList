package com.mwbm.clearlist.feature.cooking

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.LocalPageHex
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageChips
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.StyleProgressBar
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.cardFill
import com.mwbm.clearlist.core.designsystem.component.isLargeText
import com.mwbm.clearlist.core.designsystem.component.noteSize
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.component.tactile
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.CookAlertText
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookSessionState
import com.mwbm.clearlist.core.featureslogic.CookingTimes
import com.mwbm.clearlist.core.featureslogic.RecipeHue
import com.mwbm.clearlist.core.featureslogic.RecipeLineText
import kotlinx.coroutines.delay

/** What the step-by-step page can ask for. */
internal class StepActions(
    val show: (String) -> Unit,
    val tap: (CookPlan.EventKind, String) -> Unit,
    val setTimer: (String, Int) -> Unit,
    val restart: (String, Int) -> Unit,
    val end: () -> Unit,
)

/** A step, where it stands, and its place in the recipe. */
private class StepRow(
    val index: Int,
    val step: CookPayload.Step,
    val now: CookPlan.StepState,
) {
    val id: String get() = step.id

    /** Still to come: running, or paused with time left. */
    val isTiming: Boolean
        get() =
            step.minutes != null &&
                !now.overdue &&
                (now.status == CookPlan.Status.RUNNING || now.status == CookPlan.Status.PAUSED)
    val isUp: Boolean get() = step.minutes != null && now.overdue
    val name: String get() = CookAlertText.label(step.text, step.minutes)
}

/**
 * Cooking alone, one step at a time (iOS `CookingSteps`): the step large, its timer already set to the recipe's time,
 * and the way back and on at the foot. A timer goes on when the cook moves to another step, and is then held at the top
 * by name until it is dealt with. [onSetTime] leaves for a schedule that ends at a serving time; null where there is
 * nothing to plan from.
 */
@Composable
internal fun CookingStepsPage(
    state: CookSessionState,
    now: Long,
    isAnother: Boolean,
    onClose: () -> Unit,
    onSetTime: (() -> Unit)?,
    onRanOut: () -> Unit,
    actions: StepActions,
) {
    val words = cookingWords()
    val plan = remember(state.payload, state.cooks) { state.plan }
    val live = state.live(plan, now)
    val rows =
        state.payload.steps
            .zip(live.steps)
            .mapIndexed { index, (step, stepState) -> StepRow(index, step, stepState) }
    val shown = state.focus(live, null)
    val row = rows.firstOrNull { it.id == shown } ?: rows.lastOrNull() ?: return
    val dish = state.payload.dishTitle(row.step.dish)
    var confirmEnd by rememberSaveable { mutableStateOf(false) }
    var confirmFinish by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(row.id) { scroll.scrollTo(0) }

    // Said once, when a timer runs out, by what it was for. One already out when the screen opened had its alert.
    val up = rows.filter { it.isUp }
    var announced by remember(state.sessionId) { mutableStateOf(up.map { it.id }.toSet()) }
    val view = LocalView.current
    val haptics = rememberClearlistHaptics()
    val said = up.map { stringResource(R.string.cooking_times_up_for, it.name) }
    LaunchedEffect(up.map { it.id }) {
        val new = up.indices.filter { up[it].id !in announced }
        announced = up.map { it.id }.toSet()
        if (new.isNotEmpty()) {
            @Suppress("DEPRECATION")
            new.forEach { view.announceForAccessibility(said[it]) }
            haptics(ClearlistHaptic.WARNING)
            onRanOut()
        }
    }

    val last = row.index + 1 >= rows.size

    fun forward() {
        if (!last) {
            actions.show(rows[row.index + 1].id)
            // A timer still to come goes on; anything else is done with.
            if (!row.isTiming) actions.tap(CookPlan.EventKind.FINISHED, row.id)
        } else if (rows.any { it.isTiming }) {
            confirmFinish = true
        } else {
            actions.tap(CookPlan.EventKind.FINISHED, row.id)
            actions.end()
        }
    }

    CompositionLocalProvider(LocalPageHex provides RecipeHue.hex(dish)) {
        PageScreen(
            Modifier.testTag("cooking-screen"),
            scroll = scroll,
            bar = {
                CookingTopBar(dish.ifEmpty { stringResource(R.string.cooking_title) }, onClose) {
                    CookingMenu { close ->
                        if (onSetTime != null) {
                            MenuLine(
                                stringResource(R.string.cooking_set_time),
                                "clock",
                                Modifier.testTag("cooking-set-time"),
                                close(onSetTime),
                            )
                        }
                        MenuLine(
                            stringResource(R.string.cooking_end),
                            "xmark.circle",
                            Modifier.testTag("cooking-end"),
                            close { confirmEnd = true },
                        )
                    }
                }
            },
            foot = {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (row.index > 0) {
                        PageButton(
                            stringResource(R.string.cooking_step_back),
                            { actions.show(rows[row.index - 1].id) },
                            (if (isLargeText()) Modifier.weight(1f) else Modifier.width(110.dp)).testTag("cooking-back"),
                        )
                    }
                    PageButton(
                        stringResource(if (last) R.string.cooking_finish else R.string.cooking_next_step),
                        ::forward,
                        Modifier.weight(1f).testTag("cooking-forward"),
                        primary = true,
                    )
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (isAnother) PageNote(stringResource(R.string.cooking_another))
                if (state.payload.dishes.size > 1) {
                    PageChips(
                        state.payload.dishes.map { it.key },
                        { state.payload.dishTitle(it) },
                        row.step.dish,
                        { key ->
                            // To what is left of that dish.
                            val own = rows.filter { it.step.dish == key }
                            val open = own.firstOrNull { it.now.status != CookPlan.Status.DONE } ?: own.firstOrNull()
                            open?.let { actions.show(it.id) }
                        },
                        tag = { "cooking-dish-$it" },
                    )
                }
                Progress(row.index, rows.size)
                rows
                    .filter { it.id != row.id && (it.isTiming || it.isUp) }
                    .sortedWith(compareBy({ !it.isUp }, { it.now.remaining ?: 0 }))
                    .forEach { other ->
                        Strip(other, words, { actions.show(other.id) }) { actions.tap(CookPlan.EventKind.FINISHED, other.id) }
                    }
            }
            Current(row, state, words, actions)
            if (!last) Following(rows.drop(row.index + 1), row, state, actions)
        }
    }

    if (confirmEnd) {
        EndPrompt(everyone = false, onDismiss = { confirmEnd = false }, onEnd = actions.end)
    }
    if (confirmFinish) {
        Prompt(
            stringResource(R.string.cooking_still_running),
            onDismiss = { confirmFinish = false },
            buttons = {
                PromptButton(stringResource(R.string.cooking_keep), { confirmFinish = false }, bold = true)
                PromptButton(
                    stringResource(R.string.cooking_finish_anyway),
                    {
                        confirmFinish = false
                        actions.end()
                    },
                    Modifier.testTag("cooking-finish-anyway"),
                    color = WarningText.color(),
                )
            },
        ) {
            PromptMessage(
                rows
                    .filter { it.isTiming }
                    .map { words.text(R.string.cooking_time_left, it.name, CookingTimes.clock(it.now.remaining ?: 0)) }
                    .joinToString("\n"),
            )
        }
    }
}

@Composable
private fun Progress(
    index: Int,
    count: Int,
) {
    val tokens = ClearlistTheme.tokens
    val fill = pageColors().fill
    val ledger = tokens.style == ClearlistStyle.LEDGER
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(
            stringResource(R.string.cooking_step_of, index + 1, count),
            style = AppFont.appNumber(tokens.noteSize, FontWeight.Medium).copy(color = tokens.colors.textSecondary),
        )
        if (count > MAX_SEGMENTS) {
            StyleProgressBar((index + 1f) / count, fill)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(count) { step ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(if (ledger) 2.dp else 4.dp)
                            .background(
                                if (step <= index) fill else tokens.colors.track,
                                RoundedCornerShape(if (ledger) 0.dp else 2.dp),
                            ),
                    )
                }
            }
        }
    }
}

private const val MAX_SEGMENTS = 12

/** A timer the cook has moved on from: what it is for, and how long is left. */
@Composable
private fun Strip(
    row: StepRow,
    words: CookingWords,
    onShow: () -> Unit,
    onDone: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = pageColors()
    val ledger = tokens.style == ClearlistStyle.LEDGER
    val shape = RoundedCornerShape(minOf(tokens.metrics.cardRadius, 14.dp))
    val ink = if (row.isUp) colors.onFill else tokens.colors.text
    val paused = row.now.status == CookPlan.Status.PAUSED
    val remaining = row.now.remaining ?: 0
    val label =
        if (row.isUp) {
            stringResource(R.string.cooking_times_up_for, row.name)
        } else {
            stringResource(
                if (paused) R.string.cooking_strip_paused else R.string.cooking_strip,
                row.name,
                words.spoken(remaining),
            )
        }
    val hint = stringResource(R.string.cooking_shows_step)
    val large = isLargeText()
    val contents: @Composable (Modifier) -> Unit = { nameModifier ->
        val symbol =
            if (row.isUp) {
                "bell.fill"
            } else if (paused) {
                "pause.circle"
            } else {
                "timer"
            }
        Symbol(symbol, 17f, if (row.isUp) ink else colors.accent)
        BasicText(row.name, nameModifier, style = appText(15f, ink, FontWeight.Medium))
        BasicText(
            if (row.isUp) stringResource(R.string.cooking_times_up) else CookingTimes.clock(remaining),
            style = AppFont.appNumber(16f, FontWeight.SemiBold).copy(color = ink),
            maxLines = 1,
        )
    }
    val show =
        Modifier
            .testTag("cooking-strip-${row.index}")
            .clickable(onClick = onShow)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick(hint) {
                    onShow()
                    true
                }
            }.heightIn(min = 48.dp)
            .padding(vertical = 8.dp)
    val done: @Composable () -> Unit = {
        if (row.isUp) {
            val name = stringResource(R.string.cooking_done_named, row.name)
            Box(
                Modifier
                    .testTag("cooking-strip-done-${row.index}")
                    .clickable(role = Role.Button, onClick = onDone)
                    .semantics { contentDescription = name }
                    .widthIn(min = 52.dp)
                    .heightIn(min = 44.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.cooking_done),
                    Modifier.clearAndSetSemantics {},
                    style = appText(15f, ink, FontWeight.SemiBold),
                )
            }
        }
    }
    val fill =
        if (row.isUp) {
            colors.fill
        } else if (ledger) {
            tokens.colors.surface
        } else {
            tokens.cardFill
        }
    val card =
        Modifier
            .fillMaxWidth()
            .background(fill, shape)
            .then(
                if (row.isUp) {
                    Modifier
                } else {
                    Modifier.border(1.dp, if (ledger) tokens.colors.rule else tokens.colors.separator, shape)
                },
            ).padding(horizontal = 14.dp)
    if (large) {
        Column(card) {
            Column(show.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) { contents(Modifier) }
            done()
        }
    } else {
        Row(card, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                show.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) { contents(Modifier.weight(1f)) }
            done()
        }
    }
}

@Composable
private fun Current(
    row: StepRow,
    state: CookSessionState,
    words: CookingWords,
    actions: StepActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = pageColors()
    val fill =
        when (tokens.style) {
            ClearlistStyle.TINT -> colors.wash
            ClearlistStyle.LEDGER -> Color.Transparent
            ClearlistStyle.COMPACT -> tokens.colors.field
            else -> tokens.colors.surface
        }
    val inset =
        when (tokens.style) {
            ClearlistStyle.LEDGER -> 0.dp
            ClearlistStyle.COMPACT -> 14.dp
            else -> 20.dp
        }
    Column(
        Modifier.fillMaxWidth().background(fill, RoundedCornerShape(tokens.metrics.cardRadius)).padding(inset),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        BasicText(
            row.step.text,
            Modifier.testTag("cooking-current"),
            style =
                appText(
                    if (tokens.style == ClearlistStyle.COMPACT) 20f else 26f,
                    tokens.colors.text,
                    if (tokens.style == ClearlistStyle.LEDGER) FontWeight.Normal else FontWeight.Bold,
                ),
        )
        if (row.step.equipment.isNotEmpty()) {
            PageNote(
                row.step.equipment
                    .toSortedSet()
                    .joinToString(", "),
            )
        }
        val minutes = row.step.minutes
        if (minutes == null) {
            PageAction(
                stringResource(R.string.cooking_add_timer),
                "timer",
                { actions.setTimer(row.id, FIRST_MINUTES) },
                Modifier.testTag("cooking-add-timer"),
            )
        } else {
            Face(row, minutes, words)
            val times = remember(row.step.text) { CookPayload.timers(row.step.text) }
            if (times.size > 1) {
                PageChips(
                    times,
                    { RecipeLineText.time(it) },
                    minutes,
                    { chosen ->
                        val idle =
                            row.now.status == CookPlan.Status.READY || row.now.status == CookPlan.Status.BLOCKED
                        if (idle) actions.setTimer(row.id, chosen) else actions.restart(row.id, chosen)
                    },
                    tag = { "cooking-time-$it" },
                )
            }
            Controls(row, minutes, state, actions)
        }
    }
}

private const val FIRST_MINUTES = 5

/** The timer, each style's way: Native's ring, Ledger's big light figures, a bar under the others. */
@Composable
private fun Face(
    row: StepRow,
    minutes: Int,
    words: CookingWords,
) {
    val tokens = ClearlistTheme.tokens
    val colors = pageColors()
    val running = row.now.status == CookPlan.Status.RUNNING
    val paused = row.now.status == CookPlan.Status.PAUSED
    val total = minutes * 60L
    val left = if (running || paused) maxOf(0L, row.now.remaining ?: 0) else total
    val share = minOf(1f, left.toFloat() / total)
    val ink =
        when {
            row.isUp -> WarningText.color()
            paused -> tokens.colors.textSecondary
            tokens.style == ClearlistStyle.TINT -> colors.accent
            else -> tokens.colors.text
        }
    val spoken =
        when {
            row.isUp -> stringResource(R.string.cooking_time_up)
            paused -> stringResource(R.string.cooking_timer_paused, words.spoken(left))
            running -> stringResource(R.string.cooking_timer, words.spoken(left))
            else -> stringResource(R.string.cooking_timer_not_started, words.duration(left))
        }
    val text = if (row.isUp) stringResource(R.string.cooking_times_up) else CookingTimes.clock(left)

    @Composable
    fun Figures(
        size: Float,
        style: TextStyle,
        modifier: Modifier = Modifier,
    ) {
        BasicText(
            text,
            modifier.testTag("cooking-timer").clearAndSetSemantics { contentDescription = spoken },
            style = style.copy(color = ink),
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = (size * 0.4f).sp, maxFontSize = size.sp, stepSize = 1.sp),
        )
    }
    when (tokens.style) {
        ClearlistStyle.NATIVE -> {
            val track = tokens.colors.track
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.size(RING), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(RING)) {
                        val width = RING_WIDTH.toPx()
                        val at = Offset(width / 2, width / 2)
                        val ring = Size(size.width - width, size.height - width)
                        drawArc(track, 0f, 360f, false, at, ring, style = Stroke(width))
                        drawArc(colors.fill, -90f, 360f * share, false, at, ring, style = Stroke(width, cap = StrokeCap.Round))
                    }
                    val size = if (row.isUp) 30f else 46f
                    Figures(size, AppFont.appNumber(size, FontWeight.Bold), Modifier.padding(horizontal = 22.dp))
                }
            }
        }
        ClearlistStyle.LEDGER ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val size = if (row.isUp) 52f else 92f
                Figures(size, appText(size, ink, FontWeight.Light).copy(fontFeatureSettings = AppFont.TABULAR_DIGITS))
                StyleProgressBar(share, colors.fill, height = 3.dp)
            }
        else -> {
            val compact = tokens.style == ClearlistStyle.COMPACT
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val size =
                    if (row.isUp) {
                        44f
                    } else if (compact) {
                        52f
                    } else {
                        72f
                    }
                Figures(size, AppFont.appNumber(size, if (compact) FontWeight.Medium else FontWeight.Bold))
                StyleProgressBar(share, colors.fill, height = if (compact) 4.dp else 8.dp)
            }
        }
    }
}

private val RING: Dp = 200.dp
private val RING_WIDTH: Dp = 11.dp

@Composable
private fun Controls(
    row: StepRow,
    minutes: Int,
    state: CookSessionState,
    actions: StepActions,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (row.isUp) {
            TimerButton(stringResource(R.string.cooking_one_more), "cooking-plus", { actions.restart(row.id, 1) })
            TimerButton(
                stringResource(R.string.cooking_done),
                "cooking-timer-button",
                { actions.tap(CookPlan.EventKind.FINISHED, row.id) },
                main = true,
            )
        } else {
            val less = state.timer(row.now, -1)
            TimerButton(
                stringResource(R.string.cooking_less),
                "cooking-minus",
                { actions.setTimer(row.id, less) },
                narrow = stringResource(R.string.cooking_minute_less),
                enabled = less != minutes,
            )
            val (title, press) =
                when (row.now.status) {
                    CookPlan.Status.RUNNING ->
                        stringResource(R.string.cooking_pause) to { actions.tap(CookPlan.EventKind.PAUSED, row.id) }
                    CookPlan.Status.PAUSED ->
                        stringResource(R.string.cooking_resume) to { actions.tap(CookPlan.EventKind.RESUMED, row.id) }
                    else ->
                        stringResource(R.string.cooking_start_for, RecipeLineText.time(minutes).replace("min", "Min")) to {
                            if (row.now.status == CookPlan.Status.DONE) {
                                actions.restart(row.id, minutes)
                            } else {
                                actions.tap(CookPlan.EventKind.STARTED, row.id)
                            }
                        }
                }
            TimerButton(title, "cooking-timer-button", press, main = true)
            TimerButton(
                stringResource(R.string.cooking_plus),
                "cooking-plus",
                { actions.setTimer(row.id, state.timer(row.now, 1)) },
                narrow = stringResource(R.string.cooking_minute_more),
            )
        }
    }
}

/** [narrow]: a minute button, which TalkBack reads as this and which repeats while held. */
@Composable
private fun RowScope.TimerButton(
    title: String,
    tag: String,
    onClick: () -> Unit,
    main: Boolean = false,
    narrow: String? = null,
    enabled: Boolean = true,
) {
    val tokens = ClearlistTheme.tokens
    val colors = pageColors()
    // Where the card is itself coloured, only a solid button stands out on it.
    val solid = main && (tokens.style == ClearlistStyle.TINT || tokens.style == ClearlistStyle.COMPACT)
    val shape = RoundedCornerShape(tokens.metrics.fieldRadius)
    val fill =
        if (solid) {
            colors.fill
        } else if (main) {
            colors.tag
        } else {
            tokens.colors.surface
        }
    val ink =
        if (solid) {
            colors.onFill
        } else if (main) {
            colors.onTag
        } else {
            tokens.colors.text
        }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val repeat by rememberUpdatedState(onClick)
    val held = remember { booleanArrayOf(false) }
    if (narrow != null) {
        LaunchedEffect(pressed, enabled) {
            if (pressed && enabled) {
                delay(REPEAT_AFTER_MILLIS)
                while (true) {
                    held[0] = true
                    repeat()
                    delay(REPEAT_EVERY_MILLIS)
                }
            }
        }
    }
    Box(
        Modifier
            .then(if (narrow == null) Modifier.weight(1f) else Modifier)
            .testTag(tag)
            .widthIn(min = 54.dp)
            .heightIn(min = 50.dp)
            .tactile(source)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(fill, shape)
            .then(
                if (main) {
                    Modifier
                } else {
                    val rule = tokens.style == ClearlistStyle.LEDGER
                    Modifier.border(1.dp, if (rule) tokens.colors.rule else tokens.colors.separator, shape)
                },
            ).clickable(source, ripple(), enabled, role = Role.Button) {
                // The press that repeated has had its turns.
                if (!held[0]) onClick()
                held[0] = false
            }.then(if (narrow != null) Modifier.semantics { contentDescription = narrow } else Modifier)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            title,
            if (narrow != null) Modifier.clearAndSetSemantics {} else Modifier,
            style =
                appText(16f, ink, FontWeight.SemiBold).copy(
                    textAlign = TextAlign.Center,
                    // "−1" stays "−1" right to left.
                    textDirection = if (narrow != null) TextDirection.Ltr else TextDirection.Content,
                ),
        )
    }
}

private const val REPEAT_AFTER_MILLIS = 500L
private const val REPEAT_EVERY_MILLIS = 100L

/** What follows: every later step, to go to. */
@Composable
private fun Following(
    rows: List<StepRow>,
    current: StepRow,
    state: CookSessionState,
    actions: StepActions,
) {
    val colors = ClearlistTheme.colors
    val accent = pageColors().accent
    PageSection(stringResource(R.string.cooking_next)) {
        for (row in rows) {
            PageRow(
                row.step.text,
                Modifier
                    .testTag("cooking-step-${row.index}")
                    .clickable { actions.show(row.id) }
                    .semantics(mergeDescendants = true) {},
                detail = state.payload.dishTitle(row.step.dish).takeIf { row.step.dish != current.step.dish },
                prose = true,
                leading = {
                    BasicText(
                        "${row.index + 1}",
                        Modifier.widthIn(min = 20.dp),
                        style = AppFont.appNumber(15f, FontWeight.SemiBold).copy(color = colors.textSecondary),
                    )
                },
                trailing = {
                    val minutes = row.step.minutes
                    if (row.now.status == CookPlan.Status.DONE) {
                        Symbol("checkmark", 14f, accent, contentDescription = stringResource(R.string.cooking_done))
                    } else if (minutes != null) {
                        BasicText(
                            RecipeLineText.time(minutes),
                            style = AppFont.appNumber(13f).copy(color = colors.textSecondary),
                        )
                    }
                },
            )
        }
    }
}
