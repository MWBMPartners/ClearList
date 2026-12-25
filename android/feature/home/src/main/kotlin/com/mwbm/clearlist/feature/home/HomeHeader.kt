package com.mwbm.clearlist.feature.home

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.Greeting
import com.mwbm.clearlist.core.featureslogic.OpenTotals
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * The top of the lists in each style (iOS `HomeView.homeHeader`, ViewsHomeView.swift:834-913), hidden while searching:
 * Native's subtitle under its large title, Ledger's big count, Tint's title, Soft's greeting and summary card,
 * Compact's quick-add field.
 */
@Composable
internal fun HomeHeader(
    totals: OpenTotals,
    now: Instant,
    quickAdd: QuickAddState,
) {
    val colors = ClearlistTheme.colors
    val itemWord = pluralStringResource(R.plurals.home_item_word, totals.remaining)
    val lists = pluralStringResource(R.plurals.home_lists, totals.lists, totals.lists)
    when (ClearlistTheme.style) {
        ClearlistStyle.NATIVE ->
            // A grouped list's row: at least the row height, the text centred above its 4 pt bottom inset.
            Box(
                Modifier.fillMaxWidth().heightIn(min = LIST_ROW_MIN_HEIGHT).padding(bottom = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicText(
                    stringResource(
                        R.string.home_summary,
                        pluralStringResource(R.plurals.home_items, totals.remaining, totals.remaining),
                        lists,
                    ),
                    Modifier.padding(horizontal = 36.dp),
                    style = appText(15f, colors.textSecondary),
                )
            }
        ClearlistStyle.LEDGER ->
            Row(
                Modifier
                    .padding(horizontal = 24.dp, vertical = 12.dp)
                    .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AnimatedContent(
                    totals.remaining,
                    Modifier.alignByBaseline(),
                    transitionSpec = {
                        val up = targetState > initialState
                        (
                            slideInVertically(
                                ClearlistMotion.snappy(),
                            ) { if (up) it else -it } + fadeIn(ClearlistMotion.snappy())
                        ) togetherWith
                            (slideOutVertically(ClearlistMotion.snappy()) { if (up) -it else it } + fadeOut(ClearlistMotion.snappy()))
                    },
                    label = "open count",
                ) { count ->
                    BasicText("$count", style = numberText(72f, colors.text, FontWeight.Light).copy(letterSpacing = (-2).sp))
                }
                BasicText(
                    stringResource(R.string.home_ledger_summary, itemWord, lists),
                    Modifier.alignByBaseline(),
                    style = appText(17f, colors.textSecondary),
                )
            }
        ClearlistStyle.TINT ->
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    stringResource(com.mwbm.clearlist.core.designsystem.R.string.app_name),
                    Modifier.semantics { heading() },
                    style = appText(30f, colors.text, FontWeight.Bold).copy(letterSpacing = (-0.6).sp),
                )
                BasicText(
                    stringResource(
                        R.string.home_tint_summary,
                        pluralStringResource(R.plurals.home_items, totals.remaining, totals.remaining),
                        lists,
                    ),
                    style = appText(15f, colors.textSecondary),
                )
            }
        ClearlistStyle.SOFT -> SoftHeader(totals, itemWord, lists, now)
        ClearlistStyle.COMPACT ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { CompactQuickAdd(quickAdd) }
    }
}

@Composable
private fun SoftHeader(
    totals: OpenTotals,
    itemWord: String,
    lists: String,
    now: Instant,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val greeting =
        when (Greeting.at(now.atZone(ZoneId.systemDefault()).hour)) {
            Greeting.MORNING -> R.string.home_good_morning
            Greeting.AFTERNOON -> R.string.home_good_afternoon
            Greeting.EVENING -> R.string.home_good_evening
            Greeting.NIGHT -> R.string.home_good_night
        }
    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(stringResource(greeting), style = appText(14f, colors.textSecondary))
            BasicText(
                stringResource(R.string.home_your_lists),
                Modifier.semantics { heading() },
                style = appText(28f, colors.text, FontWeight.Bold).copy(letterSpacing = (-0.5).sp),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .background(colors.surface, RoundedCornerShape(tokens.metrics.cardRadius))
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val count = AppFont.app(22f, FontWeight.Bold)
            BasicText(
                buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            fontFamily = count.fontFamily,
                            fontWeight = count.fontWeight,
                            fontSize = count.fontSize,
                            color = colors.text,
                        ),
                    ) {
                        append("${totals.remaining}")
                    }
                    append(" ")
                    append(stringResource(R.string.home_summary, itemWord, lists))
                },
                Modifier.weight(1f),
                style = appText(15f, colors.textSecondary),
            )
            Spacer(Modifier.width(8.dp))
            Symbol(if (totals.remaining == 0) "checkmark.circle" else "cart", 19f, colors.accent)
        }
    }
}

/** Compact's quick add: the lists it can add to, the one it adds to now, and how to change it and add. */
internal class QuickAddState(
    val lists: List<ClearList>,
    val target: ClearList?,
    val onChooseList: (ClearList) -> Unit,
    /** V2's Home has a microphone beside the field; null elsewhere. */
    val voice: QuickAddVoice? = null,
    /** False when what came of Return is something to read, which the keyboard would cover. */
    val keepsTyping: () -> Boolean = { true },
    /** Adds the text to the list; false when nothing was added (the text stays). */
    val onAdd: suspend (String, ClearList) -> Boolean,
)

/**
 * The quick add's microphone (iOS `DictationButton`, ViewsComponentsDictationButton.swift): what it hears is put in the
 * field, never added by itself.
 */
internal class QuickAddVoice(
    val state: AskVoice,
    /** Starts listening, adding what is heard to [before]; stops when listening already. */
    val toggle: (before: String, onText: (String) -> Unit) -> Unit,
    val stop: () -> Unit,
    val refused: () -> Unit,
    /** Return after dictating: the words that are no command are each an item. */
    val onAdd: suspend (String, ClearList) -> Boolean,
)

/**
 * Compact's field at the top of Lists (iOS `CompactQuickAdd`, ViewsHomeView.swift:1736-1809): type an item and it goes
 * on the chosen list (the primary grocery list unless another is picked in the menu chip), with the success haptic,
 * the field emptied and, unless Return brought back something to read, kept focused.
 */
@Composable
internal fun CompactQuickAdd(
    state: QuickAddState,
    /** V2's Home says "Add an item…" (ViewsDashboardView.swift:168). */
    placeholder: String = stringResource(R.string.home_quick_add),
    /** What TalkBack calls the field, when it does more than add. */
    fieldLabel: String? = null,
    /** Ask ClearList with what is typed; null hides the button. */
    onAsk: ((String) -> Unit)? = null,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val haptics = rememberClearlistHaptics()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    // Set once words have been heard, so they are added as several items; [written] is what dictation last put in.
    var heard by rememberSaveable { mutableStateOf(false) }
    var written by remember { mutableStateOf("") }
    val voice = state.voice
    if (voice != null) {
        val stop by rememberUpdatedState(voice.stop)
        LifecycleResumeEffect(Unit) { onPauseOrDispose { stop() } }
    }
    val target = state.target
    // Lists shows this field in Compact only; V2's Home shows it in every style.
    val pickerStyle = ClearlistTheme.style != ClearlistStyle.COMPACT
    val shape = RoundedCornerShape(tokens.metrics.fieldRadius)
    val fieldStyle = appText(15f, colors.text)
    val label =
        fieldLabel
            ?: target?.let { stringResource(R.string.home_quick_add_to, it.name) }
            ?: stringResource(R.string.home_quick_add_label)

    fun add() {
        val list = target ?: return
        if (text.isBlank()) return
        val typed = text
        val addTyped = voice?.takeIf { heard }?.onAdd ?: state.onAdd
        voice?.stop?.invoke()
        scope.launch {
            if (addTyped(typed, list)) {
                haptics(ClearlistHaptic.SUCCESS)
                text = ""
                heard = false
                if (state.keepsTyping()) focus.requestFocus() else focusManager.clearFocus()
            }
        }
    }
    val bar =
        Modifier
            .fillMaxWidth()
            .background(colors.addBar, shape)
            .border(1.dp, colors.separator, shape)
            .padding(start = 14.dp, end = 6.dp)
    val field: @Composable RowScope.() -> Unit = {
        Symbol("plus", 15f, colors.accent)
        BasicTextField(
            value = text,
            onValueChange = {
                // Any change that isn't dictation's is the person's, and ends it.
                if (voice != null && voice.state.isRecording && it != written) voice.stop()
                if (it.isEmpty()) heard = false
                text = it
            },
            singleLine = true,
            textStyle = fieldStyle,
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { add() }),
            modifier =
                Modifier
                    .weight(1f)
                    .focusRequester(focus)
                    .semantics { contentDescription = label },
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
                        BasicText(
                            placeholder,
                            // TalkBack has the field's label; read after it, the prompt says it twice.
                            Modifier.semantics { hideFromAccessibility() },
                            // Tint's and Native's textTertiary is short of 4.5:1 on the fields the other styles fill.
                            style = fieldStyle.copy(color = if (pickerStyle) colors.textSecondary else colors.textTertiary),
                        )
                    }
                    field()
                }
            },
        )
        if (voice != null) {
            QuickAddMicrophone(voice.state.isRecording, voice.refused) {
                written = text
                voice.toggle(text) {
                    written = it
                    text = it
                    heard = true
                }
            }
        }
        if (onAsk != null && text.isNotBlank()) {
            val spoken = stringResource(R.string.ask_button_label)
            Box(
                Modifier
                    .clickable(role = Role.Button) {
                        voice?.stop?.invoke()
                        onAsk(text)
                        // An answer or the Ask sheet is coming.
                        focusManager.clearFocus()
                        text = ""
                        heard = false
                    }.semantics(mergeDescendants = true) { contentDescription = spoken }
                    .testTag("ask-button")
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.ask_button),
                    Modifier.semantics { hideFromAccessibility() },
                    style = appText(14f, colors.accent, FontWeight.SemiBold),
                )
            }
        }
    }
    val picker: @Composable () -> Unit = {
        if (target != null) {
            val chipLabel = stringResource(R.string.home_quick_add_list, target.name)
            Box {
                Row(
                    Modifier
                        .heightIn(min = 34.dp)
                        .background(colors.field, RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { menuOpen = true }
                        .semantics(mergeDescendants = true) { contentDescription = chipLabel }
                        .padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        target.name,
                        Modifier.weight(1f, fill = false).semantics { hideFromAccessibility() },
                        style = appText(13f, if (pickerStyle) colors.text else colors.textSecondary, FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Symbol("chevron.down", 11f, colors.textSecondary)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    for (list in state.lists) {
                        DropdownMenuItem(
                            text = { Text(list.name) },
                            onClick = {
                                menuOpen = false
                                state.onChooseList(list)
                            },
                            trailingIcon = if (list.id == target.id) ({ Symbol("checkmark", 15f, colors.text) }) else null,
                        )
                    }
                }
            }
        }
    }
    voice?.state?.problem?.let {
        BasicText(
            stringResource(
                if (it == AskVoice.Problem.NOT_ALLOWED) R.string.ask_dictate_denied else R.string.ask_dictate_unavailable,
            ),
            style = appText(13f, colors.textSecondary),
        )
    }
    // At large text the list picker has a line of its own, under the field: the two don't share one.
    if (largeText()) {
        Column(bar.padding(bottom = 6.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = field,
            )
            picker()
        }
    } else {
        Row(bar.height(48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            field()
            picker()
        }
    }
}

/** The quick add's microphone button (iOS `quick-add-mic`); asks for the permission first. */
@Composable
private fun QuickAddMicrophone(
    recording: Boolean,
    onRefused: () -> Unit,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val colors = ClearlistTheme.colors
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) onToggle() else onRefused()
        }
    val spoken = stringResource(if (recording) R.string.home_quick_add_voice_stop else R.string.home_quick_add_voice)
    Box(
        Modifier
            .clickable(role = Role.Button) {
                val allowed = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (recording || allowed) onToggle() else permission.launch(Manifest.permission.RECORD_AUDIO)
            }.semantics(mergeDescendants = true) { contentDescription = spoken }
            .testTag("quick-add-mic")
            .heightIn(min = 48.dp)
            .widthIn(min = 40.dp),
        contentAlignment = Alignment.Center,
    ) {
        Symbol(if (recording) "mic.fill" else "mic", 16f, if (recording) WarningText.color() else colors.textSecondary)
    }
}
