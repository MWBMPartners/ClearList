package com.mwbm.clearlist.feature.cooking

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mwbm.clearlist.core.data.cooking.CookingNotice
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.LocalPageHex
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.cardFill
import com.mwbm.clearlist.core.designsystem.component.cardInset
import com.mwbm.clearlist.core.designsystem.component.isLargeText
import com.mwbm.clearlist.core.designsystem.component.pageCard
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookReply
import com.mwbm.clearlist.core.featureslogic.CookSessionState
import com.mwbm.clearlist.core.featureslogic.CookingTimes
import com.mwbm.clearlist.core.featureslogic.RecipeHue
import com.mwbm.clearlist.core.platform.AskForNotifications
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a tap on the cooking screen can ask for. */
internal class CookingActions(
    /** True when it set a timer going. */
    val tap: (CookPlan.EventKind, String) -> Boolean,
    val setServingTime: (Long) -> Unit,
    val end: () -> Unit,
    val leave: () -> Unit,
    val dismissNotice: () -> Unit,
)

/**
 * The session's screen, one step at a time or with the schedule: it ticks, keeps the phone awake and follows the shared
 * session while it is shown. [onEnded] when it has ended; [onSetTime] as [CookingStepsPage] takes it.
 */
@Composable
internal fun CookingSession(
    viewModel: CookingViewModel,
    state: CookSessionState,
    isOffline: Boolean,
    notice: CookingNotice?,
    isAnother: Boolean,
    onClose: () -> Unit,
    onEnded: () -> Unit,
    onSetTime: (() -> Unit)?,
) {
    var now by remember(state.anchor) { mutableLongStateOf(viewModel.now) }
    LaunchedEffect(state.anchor) {
        while (true) {
            now = viewModel.now
            delay(TICK_MILLIS)
        }
    }
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val project = remember(state.projectId) { state.projectId?.let(java.util.UUID::fromString) }
    if (project != null) Following(viewModel, project, state.sessionId)
    var ask by remember { mutableStateOf(false) }
    AskForNotifications(ask)
    val at = maxOf(now, viewModel.now)
    val tap: (CookPlan.EventKind, String) -> Boolean = { kind, step -> viewModel.tap(kind, step).also { if (it) ask = true } }
    if (state.isStepByStep) {
        CookingStepsPage(
            state = state,
            now = at,
            isAnother = isAnother,
            onClose = onClose,
            onSetTime = onSetTime,
            onRanOut = viewModel::ranOut,
            actions =
                StepActions(
                    show = viewModel::show,
                    tap = { kind, step -> tap(kind, step) },
                    setTimer = viewModel::setTimer,
                    restart = { step, minutes -> if (viewModel.restart(step, minutes)) ask = true },
                    end = { viewModel.end(onEnded) },
                ),
        )
        return
    }
    CookingPage(
        state = state,
        now = at,
        isOffline = isOffline,
        notice = notice,
        isAnother = isAnother,
        onClose = onClose,
        onRanOut = viewModel::ranOut,
        actions =
            CookingActions(
                tap = tap,
                setServingTime = viewModel::setServingTime,
                end = { viewModel.end(onEnded) },
                leave = {
                    viewModel.leave()
                    onClose()
                },
                dismissNotice = viewModel::dismissNotice,
            ),
    )
}

/** §16.6: about every 30 seconds while the screen is visible, besides taps, the project's row and coming back to it. */
@Composable
private fun Following(
    viewModel: CookingViewModel,
    project: java.util.UUID,
    session: String?,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(project, session) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            launch { viewModel.rowChanges(project).collect { viewModel.refresh(project) } }
            while (true) {
                viewModel.refresh(project)
                delay(REFRESH_MILLIS)
            }
        }
    }
    val members by remember(project) { viewModel.members(project) }.collectAsStateWithLifecycle(emptyList())
    // Names arrive after the first read.
    LaunchedEffect(members) { if (members.isNotEmpty()) viewModel.refresh(project) }
    val scope = rememberCoroutineScope()
    DisposableEffect(project) {
        var stop: (() -> Unit)? = null
        var gone = false
        scope.launch {
            val end = viewModel.follow(project)
            if (gone) end() else stop = end
        }
        onDispose {
            gone = true
            stop?.invoke()
        }
    }
}

private const val TICK_MILLIS = 1_000L
private const val REFRESH_MILLIS = 30_000L

private data class Action(
    val title: Int,
    val kind: CookPlan.EventKind,
)

private data class Actions(
    val primary: Action? = null,
    val secondary: Action? = null,
)

private fun actions(
    state: CookSessionState,
    step: CookPayload.Step,
    now: CookPlan.StepState,
): Actions {
    if (!state.canTap) return Actions()
    val done = Action(R.string.cooking_done, CookPlan.EventKind.FINISHED)
    val timed = state.isTimed(step.id)
    return when (now.status) {
        CookPlan.Status.READY, CookPlan.Status.BLOCKED ->
            // Without a schedule, a step with no time is just ticked off.
            if (!timed) {
                Actions(done)
            } else {
                val title =
                    if (now.status == CookPlan.Status.BLOCKED) R.string.cooking_start_anyway else R.string.cooking_start_timer
                Actions(Action(title, CookPlan.EventKind.STARTED), done)
            }
        CookPlan.Status.RUNNING ->
            Actions(done, Action(R.string.cooking_pause, CookPlan.EventKind.PAUSED).takeIf { timed })
        CookPlan.Status.PAUSED -> Actions(Action(R.string.cooking_resume, CookPlan.EventKind.RESUMED), done)
        CookPlan.Status.DONE -> Actions(secondary = Action(R.string.cooking_not_done, CookPlan.EventKind.REOPENED))
    }
}

private data class Confirmation(
    val message: String,
    val button: String,
    val kind: CookPlan.EventKind,
    val step: String,
)

/** Everything the screen draws from one [state] at one moment. */
private class Session(
    val state: CookSessionState,
    val plan: CookPlan.Plan,
    val live: CookPlan.Live,
    val words: CookingWords,
    val now: Long,
) {
    val states = live.steps.associateBy { it.id }
    val steps = state.payload.steps.associateBy { it.id }

    fun planned(id: String): CookPlan.Planned? = plan.steps.firstOrNull { it.id == id }

    /** Who has a step, in a shared session. */
    private fun owner(
        step: CookPayload.Step,
        now: CookPlan.StepState,
    ): String? {
        if (!state.isShared) return null
        val by = words.name(state, now.by)
        return when (now.status) {
            CookPlan.Status.DONE -> words.text(R.string.cooking_by, by)
            CookPlan.Status.RUNNING, CookPlan.Status.PAUSED ->
                if (now.by == state.me) words.text(R.string.cooking_yours) else words.text(R.string.cooking_has_it, by)
            CookPlan.Status.READY, CookPlan.Status.BLOCKED -> {
                val cook = planned(step.id)?.cook ?: return null
                if (cook == state.me) {
                    words.text(R.string.cooking_suggested_you)
                } else {
                    words.text(R.string.cooking_suggested_other, words.name(state, cook))
                }
            }
        }
    }

    fun detail(
        step: CookPayload.Step,
        now: CookPlan.StepState,
    ): String =
        listOfNotNull(
            words.status(now.status),
            step.minutes?.let { words.duration(it * 60L) },
            words.text(R.string.cooking_waiting).takeIf { step.handsOn == false },
            step.equipment
                .toSortedSet()
                .joinToString(", ")
                .takeIf { it.isNotEmpty() },
            owner(step, now),
        ).joinToString(" · ")

    /** The question a tap asks first: it takes over someone else's step, or starts on equipment that is in use. */
    fun question(
        action: Action,
        step: CookPayload.Step,
        now: CookPlan.StepState,
    ): String? {
        val other =
            if (!state.isShared) {
                null
            } else {
                when (now.status) {
                    CookPlan.Status.RUNNING, CookPlan.Status.PAUSED, CookPlan.Status.DONE -> now.by.takeIf { it != state.me }
                    CookPlan.Status.READY, CookPlan.Status.BLOCKED -> planned(step.id)?.cook.takeIf { it != state.me }
                }
            }
        var question =
            other?.let {
                val name = words.name(state, it)
                when (now.status) {
                    CookPlan.Status.READY, CookPlan.Status.BLOCKED -> words.text(R.string.cooking_take_on, name)
                    CookPlan.Status.DONE -> words.text(R.string.cooking_mark_not_done, name)
                    else -> words.text(R.string.cooking_change_it, name)
                }
            }
        if (action.kind == CookPlan.EventKind.STARTED) {
            val clashes = state.clashes(step.id, live)
            if (clashes.isNotEmpty()) {
                val warning = words.text(R.string.cooking_in_use, words.listed(clashes))
                question = question?.let { "$warning $it" } ?: words.text(R.string.cooking_start_anyway_question, warning)
            }
        }
        return question
    }

    /** What is late: the plan can't meet the serving time, or a step should have started. */
    fun behind(): String? {
        if (plan.lateBy > 0) return words.text(R.string.cooking_late_plan, words.duration(plan.lateBy))
        val count = live.steps.count { it.lateToStart }
        return if (count > 0) words.dueNow(count) else null
    }
}

@Composable
internal fun CookingPage(
    state: CookSessionState,
    now: Long,
    isOffline: Boolean,
    notice: CookingNotice?,
    isAnother: Boolean,
    onClose: () -> Unit,
    onRanOut: () -> Unit,
    actions: CookingActions,
) {
    val words = cookingWords()
    val plan = remember(state.payload, state.cooks) { state.plan }
    val session = Session(state, plan, state.live(plan, now), words, now)
    val live = session.live
    var picked by rememberSaveable(state.sessionId) { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }
    var confirmEnd by remember { mutableStateOf(false) }
    var serving by remember { mutableStateOf<Long?>(null) }

    val focus = state.focus(live, picked)
    val allDone = live.steps.isNotEmpty() && live.steps.all { it.status == CookPlan.Status.DONE }
    val showsAllDone = allDone && picked == null
    val step = focus?.let(session.steps::get)
    val current = focus?.let(session.states::get)
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val large = isLargeText()
    val hex =
        state.payload.dishes
            .firstOrNull()
            ?.let { RecipeHue.hex(it.title) }

    // Said once, when a timer runs out. One already out when the screen opened was announced by its alert.
    val overdue =
        live.steps
            .filter { it.overdue && state.isTimed(it.id) }
            .map { it.id }
            .toSet()
    var announced by remember(state.sessionId) { mutableStateOf(overdue) }
    val view = LocalView.current
    val timeUp = stringResource(R.string.cooking_time_up)
    LaunchedEffect(overdue) {
        val new = overdue - announced
        announced = overdue
        if (new.isNotEmpty()) {
            @Suppress("DEPRECATION")
            view.announceForAccessibility(timeUp)
            onRanOut()
        }
    }

    fun tap(
        kind: CookPlan.EventKind,
        id: String,
    ) {
        picked = null
        actions.tap(kind, id)
    }

    fun perform(
        action: Action,
        title: String,
        on: CookPayload.Step,
        at: CookPlan.StepState,
    ) {
        val question = session.question(action, on, at)
        if (question != null) {
            confirmation = Confirmation(question, title, action.kind, on.id)
        } else {
            tap(action.kind, on.id)
        }
    }

    CompositionLocalProvider(LocalPageHex provides hex) {
        PageScreen(
            Modifier.testTag("cooking-screen"),
            scroll = scroll,
            bar = {
                CookingTopBar(
                    stringResource(if (state.isShared) R.string.cooking_title_together else R.string.cooking_title),
                    onClose,
                ) {
                    MoreMenu(
                        state,
                        hasPicked = picked != null,
                        onServingTime = { serving = state.payload.serveAt },
                        onShowCurrent = { picked = null },
                        onEnd = { confirmEnd = true },
                        onLeave = actions.leave,
                    )
                }
            },
            foot =
                if (state.canTap && !showsAllDone && step != null && current != null) {
                    { BottomBar(actions(state, step, current), large) { action, title -> perform(action, title, step, current) } }
                } else {
                    null
                },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Banners(session, isOffline, isAnother)
                if (showsAllDone) {
                    Card(current = true, Modifier.testTag("cooking-current")) {
                        BasicText(
                            stringResource(R.string.cooking_all_done),
                            style = appText(24f, ClearlistTheme.colors.text, FontWeight.SemiBold),
                        )
                    }
                } else if (step != null && current != null) {
                    CurrentCard(session, step, current)
                    val secondary = actions(state, step, current).secondary
                    if (large && secondary != null) {
                        val title = stringResource(secondary.title)
                        PageButton(title, { perform(secondary, title, step, current) }, Modifier.testTag("cooking-secondary"))
                    }
                    NextCard(session, after = step.id)
                }
                Undo(session) { tap(CookPlan.EventKind.REOPENED, it) }
                Timers(session, except = focus) { picked = it }
                if (state.isShared) {
                    Everyone(session)
                    Small(stringResource(R.string.cooking_seen_by_all), 12f)
                }
                AllSteps(
                    session,
                    onShow = {
                        picked = it
                        scope.launch { scroll.scrollTo(0) }
                    },
                    perform = ::perform,
                )
            }
        }
    }

    confirmation?.let { asked ->
        Prompt(
            stringResource(R.string.cooking_title),
            onDismiss = { confirmation = null },
            buttons = {
                PromptButton(stringResource(R.string.cooking_cancel), { confirmation = null }, bold = true)
                PromptButton(asked.button, {
                    confirmation = null
                    tap(asked.kind, asked.step)
                }, Modifier.testTag("cooking-confirm"))
            },
        ) { PromptMessage(asked.message) }
    }
    if (confirmEnd) {
        EndPrompt(state.isShared && state.canTap, onDismiss = { confirmEnd = false }, onEnd = actions.end)
    }
    serving?.let { time ->
        Prompt(
            stringResource(R.string.cooking_serving_title),
            onDismiss = { serving = null },
            buttons = {
                PromptButton(stringResource(R.string.cooking_cancel), { serving = null })
                PromptButton(stringResource(R.string.cooking_set), {
                    serving = null
                    actions.setServingTime(time)
                }, bold = true)
            },
        ) { ServeAtRow(time, now, words) { serving = it } }
    }
    if (notice != null) {
        Prompt(
            stringResource(R.string.cooking_title),
            onDismiss = actions.dismissNotice,
            buttons = { PromptButton(stringResource(R.string.cooking_ok), actions.dismissNotice, bold = true) },
        ) { PromptMessage(words.notice(notice)) }
    }
}

/** "End cooking?", for [everyone] on a shared session. */
@Composable
internal fun EndPrompt(
    everyone: Boolean,
    onDismiss: () -> Unit,
    onEnd: () -> Unit,
) {
    Prompt(
        stringResource(if (everyone) R.string.cooking_end_for_all_question else R.string.cooking_end_question),
        onDismiss = onDismiss,
        buttons = {
            PromptButton(stringResource(R.string.cooking_cancel), onDismiss, bold = true)
            PromptButton(
                stringResource(if (everyone) R.string.cooking_end_for_all else R.string.cooking_end),
                {
                    onDismiss()
                    onEnd()
                },
                Modifier.testTag("cooking-end-confirm"),
                color = WarningText.color(),
            )
        },
    ) { PromptMessage(stringResource(R.string.cooking_end_message)) }
}

@Composable
private fun Small(
    text: String,
    size: Float,
    modifier: Modifier = Modifier,
) {
    BasicText(text, modifier, style = appText(size, ClearlistTheme.colors.textSecondary))
}

/** A card of this page (iOS `card`): the step in hand takes Tint's wash, and Ledger rules the others off. */
@Composable
private fun Card(
    current: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val fill = if (current && tokens.style == ClearlistStyle.TINT) pageColors().wash else tokens.cardFill
    Column(modifier.fillMaxWidth().pageCard(fill)) {
        Column(
            Modifier.padding(horizontal = tokens.cardInset, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
        if (!current && tokens.style == ClearlistStyle.LEDGER) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.colors.separator))
        }
    }
}

@Composable
private fun Heading(title: String) {
    StyleSectionTitle(title, Modifier.padding(top = 10.dp))
}

@Composable
private fun Banners(
    session: Session,
    isOffline: Boolean,
    isAnother: Boolean,
) {
    val state = session.state
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (isAnother) Banner(stringResource(R.string.cooking_another), "info.circle")
        if (state.isShared && isOffline) {
            val message = if (state.canTap) R.string.cooking_offline else R.string.cooking_offline_watching
            Banner(stringResource(message), "wifi.slash", warning = true)
        }
        if (state.isShared && !state.canTap) Banner(stringResource(R.string.cooking_watching), "eye")
        if (state.isScheduled) {
            val serving = session.words.day(state.payload.serveAt, session.now)
            BasicText(
                stringResource(R.string.cooking_serving_at, serving),
                style = appText(15f, ClearlistTheme.colors.text, FontWeight.SemiBold),
            )
            session.behind()?.let { Banner(it, "exclamationmark.triangle", warning = true) }
        }
    }
}

/** A line with its symbol: offline, watching, running late. */
@Composable
private fun Banner(
    text: String,
    symbol: String,
    warning: Boolean = false,
) {
    val color = if (warning) WarningText.color() else ClearlistTheme.colors.textSecondary
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("cooking-banner"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Symbol(symbol, 14f, color)
        BasicText(text, style = appText(14f, color))
    }
}

@Composable
private fun CurrentCard(
    session: Session,
    step: CookPayload.Step,
    now: CookPlan.StepState,
) {
    val state = session.state
    Card(current = true) {
        if (state.payload.dishes.size > 1) {
            BasicText(
                state.payload.dishTitle(step.dish),
                style = appText(14f, ClearlistTheme.colors.accent, FontWeight.SemiBold),
            )
        }
        BasicText(
            step.text,
            Modifier.testTag("cooking-current"),
            style = appText(26f, ClearlistTheme.colors.text, FontWeight.SemiBold),
        )
        if (state.isTimed(step.id) && (now.status == CookPlan.Status.RUNNING || now.status == CookPlan.Status.PAUSED)) {
            Timer(session.words, now, 48f)
        }
        Small(session.detail(step, now), 14f)
    }
}

/** What is left, or that time is up. TalkBack reads whole minutes, and nothing on its own. */
@Composable
private fun Timer(
    words: CookingWords,
    now: CookPlan.StepState,
    size: Float,
) {
    val remaining = now.remaining ?: 0
    if (now.overdue) {
        val color = WarningText.color()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Symbol("bell.fill", maxOf(17f, size / 2), color, Modifier.padding(end = 8.dp))
            BasicText(words.text(R.string.cooking_time_up), style = appText(maxOf(17f, size / 2), color, FontWeight.SemiBold))
        }
        return
    }
    val colors = ClearlistTheme.colors
    val paused = now.status == CookPlan.Status.PAUSED
    val spoken = words.text(if (paused) R.string.cooking_timer_paused else R.string.cooking_timer, words.spoken(remaining))
    BasicText(
        CookingTimes.clock(remaining),
        Modifier.testTag("cooking-timer").clearAndSetSemantics { contentDescription = spoken },
        style = AppFont.appNumber(size, FontWeight.SemiBold).copy(color = if (paused) colors.textSecondary else colors.text),
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun NextCard(
    session: Session,
    after: String,
) {
    val id = session.state.upNext(after, session.live, session.plan) ?: return
    val step = session.steps[id] ?: return
    val start = session.planned(id)?.start?.takeIf { session.state.isScheduled }
    Column(
        Modifier.semantics(mergeDescendants = true) {}.testTag("cooking-next"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Heading(stringResource(R.string.cooking_next))
        PageCard {
            PageRow(
                step.text,
                detail = start?.let { stringResource(R.string.cooking_planned_for, session.words.day(it, session.now)) },
                prose = true,
            )
        }
    }
}

/** Takes back the last "done" this person tapped. */
@Composable
private fun Undo(
    session: Session,
    onUndo: (String) -> Unit,
) {
    val state = session.state
    if (!state.canTap) return
    val last =
        state.allEvents
            .filter { it.by == state.me && (it.kind == CookPlan.EventKind.FINISHED || it.kind == CookPlan.EventKind.REOPENED) }
            .maxByOrNull { it.at }
    if (last == null || last.kind != CookPlan.EventKind.FINISHED) return
    if (session.states[last.step]?.status != CookPlan.Status.DONE) return
    val step = session.steps[last.step] ?: return
    val accent = ClearlistTheme.colors.accent
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("cooking-undo")
            .clickable(role = Role.Button) { onUndo(step.id) }
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("arrow.uturn.backward", 14f, accent)
        BasicText(
            stringResource(R.string.cooking_undo_done, step.text),
            style = appText(14f, accent),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Timers(
    session: Session,
    except: String?,
    onPick: (String) -> Unit,
) {
    val others =
        session.live.steps.filter {
            (it.status == CookPlan.Status.RUNNING || it.status == CookPlan.Status.PAUSED) &&
                it.id != except &&
                session.state.isTimed(it.id)
        }
    if (others.isEmpty()) return
    Heading(stringResource(R.string.cooking_timers))
    val hint = stringResource(R.string.cooking_shows_step)
    for (now in others) {
        val step = session.steps[now.id] ?: continue
        Card(current = false, Modifier.clickable(onClickLabel = hint, role = Role.Button) { onPick(now.id) }) {
            BasicText(
                step.text,
                style = appText(15f, ClearlistTheme.colors.text),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Timer(session.words, now, 28f)
            if (now.status == CookPlan.Status.PAUSED) Small(stringResource(R.string.cooking_paused), 13f)
        }
    }
}

@Composable
private fun Everyone(session: Session) {
    val state = session.state
    Heading(stringResource(R.string.cooking_everyone))
    Card(current = false) {
        for (cook in session.live.cooks) {
            val gone = cook.id in state.offProject || cook.id.startsWith(CookReply.GONE)
            val done = session.live.steps.count { it.status == CookPlan.Status.DONE && it.by == cook.id }
            val doing =
                when {
                    gone -> stringResource(R.string.cooking_left_project)
                    else ->
                        cook.current?.let { session.steps[it] }?.let { stringResource(R.string.cooking_doing, it.text) }
                            ?: cook.next?.let { session.steps[it] }?.let { stringResource(R.string.cooking_next_up, it.text) }
                            ?: stringResource(R.string.cooking_nothing_in_hand)
                }
            Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                BasicText(
                    session.words.name(state, cook.id),
                    style = appText(15f, ClearlistTheme.colors.text, FontWeight.SemiBold),
                )
                Small("$doing · ${stringResource(R.string.cooking_done_count, done)}", 13f)
            }
        }
    }
}

private fun symbol(status: CookPlan.Status): String =
    when (status) {
        CookPlan.Status.DONE -> "checkmark.circle.fill"
        CookPlan.Status.RUNNING -> "timer"
        CookPlan.Status.PAUSED -> "pause.circle"
        CookPlan.Status.READY -> "circle"
        CookPlan.Status.BLOCKED -> "circle.dotted"
    }

@Composable
private fun AllSteps(
    session: Session,
    onShow: (String) -> Unit,
    perform: (Action, String, CookPayload.Step, CookPlan.StepState) -> Unit,
) {
    val done = session.live.steps.count { it.status == CookPlan.Status.DONE }
    val colors = ClearlistTheme.colors
    Heading(stringResource(R.string.cooking_all_steps, done, session.live.steps.size))
    PageCard {
        session.state.payload.steps.forEachIndexed { number, step ->
            val now = session.states[step.id] ?: return@forEachIndexed
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier
                        .weight(1f)
                        .testTag("cooking-step-$number")
                        .clickable { onShow(step.id) }
                        .semantics(mergeDescendants = true) {}
                        .heightIn(min = 48.dp)
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val tint = if (now.status == CookPlan.Status.DONE) colors.accent else colors.textSecondary
                    Symbol(symbol(now.status), 17f, tint)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(step.text, style = appText(15f, colors.text))
                        Small(session.detail(step, now), 12f)
                    }
                }
                if (session.state.canTap) StepMenu(number, actions(session.state, step, now)) { a, t -> perform(a, t, step, now) }
            }
        }
    }
}

@Composable
private fun StepMenu(
    number: Int,
    actions: Actions,
    perform: (Action, String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.cooking_actions_for, number + 1)
    Box {
        Box(
            Modifier
                .testTag("cooking-step-menu-$number")
                .size(44.dp)
                .clickable(role = Role.Button) { open = true }
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Symbol("ellipsis", 17f, ClearlistTheme.colors.accent)
        }
        DropdownMenu(open, { open = false }, containerColor = ClearlistTheme.colors.surface) {
            for (action in listOfNotNull(actions.primary, actions.secondary)) {
                val title = stringResource(action.title)
                MenuLine(title, null) {
                    open = false
                    perform(action, title)
                }
            }
        }
    }
}

@Composable
internal fun MenuLine(
    title: String,
    symbol: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val color = ClearlistTheme.colors.text
    DropdownMenuItem(
        text = { Text(title, color = color) },
        onClick = onClick,
        modifier = modifier,
        leadingIcon = symbol?.let { { Symbol(it, 17f, color) } },
    )
}

/** The page's "More options"; [lines] is handed what closes the menu before a line acts. */
@Composable
internal fun CookingMenu(lines: @Composable (close: (() -> Unit) -> () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        StyleIconButton(
            "ellipsis",
            stringResource(R.string.cooking_more),
            { open = true },
            Modifier.testTag("cooking-more"),
        )
        DropdownMenu(open, { open = false }, containerColor = ClearlistTheme.colors.surface) {
            lines { then ->
                {
                    open = false
                    then()
                }
            }
        }
    }
}

@Composable
private fun MoreMenu(
    state: CookSessionState,
    hasPicked: Boolean,
    onServingTime: () -> Unit,
    onShowCurrent: () -> Unit,
    onEnd: () -> Unit,
    onLeave: () -> Unit,
) {
    // Alone and with nothing picked, a viewer would have an empty menu; cooking alone can always end.
    if (!state.canTap && !state.isShared && !hasPicked) return
    CookingMenu { close ->
        if (state.isScheduled && !state.isShared) {
            MenuLine(stringResource(R.string.cooking_serving_menu), "clock", onClick = close(onServingTime))
        }
        if (hasPicked) {
            MenuLine(stringResource(R.string.cooking_show_current), "arrow.up.to.line", onClick = close(onShowCurrent))
        }
        if (state.canTap) {
            MenuLine(
                stringResource(if (state.isShared) R.string.cooking_end_for_all else R.string.cooking_end),
                "xmark.circle",
                Modifier.testTag("cooking-end"),
                close(onEnd),
            )
        }
        if (state.isShared) {
            MenuLine(stringResource(R.string.cooking_leave), "iphone.slash", onClick = close(onLeave))
        }
    }
}

/** The step's buttons within reach. At the largest sizes only the main one is pinned, so the step stays in view. */
@Composable
private fun BottomBar(
    actions: Actions,
    large: Boolean,
    perform: (Action, String) -> Unit,
) {
    val pinned = actions.primary ?: actions.secondary ?: return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        val secondary = actions.secondary
        if (!large && actions.primary != null && secondary != null) {
            val title = stringResource(secondary.title)
            PageButton(title, { perform(secondary, title) }, Modifier.weight(1f).testTag("cooking-secondary"))
        }
        val title = stringResource(pinned.title)
        PageButton(title, { perform(pinned, title) }, Modifier.weight(1f).testTag("cooking-primary"), primary = true)
    }
}
