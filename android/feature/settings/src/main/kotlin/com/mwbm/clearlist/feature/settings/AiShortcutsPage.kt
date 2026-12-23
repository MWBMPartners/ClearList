package com.mwbm.clearlist.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.FormMetrics
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.systemSheetBackground
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.type.FontDesign

/** AI Shortcuts Pack pushed in Settings, on its own view model; the share sheet and the assistant are Android's. */
@Composable
internal fun AiShortcutsRoute(onBack: () -> Unit) {
    val viewModel = pageViewModel<AiShortcutsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val shareSheet = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    LaunchedEffect(state.sharing) {
        state.sharing?.let { json ->
            viewModel.shared()
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, json)
            shareSheet.launch(Intent.createChooser(send, null))
        }
    }
    AiShortcutsPage(
        onBack = onBack,
        onAction = { action ->
            when (action) {
                ShortcutAction.SHARE_DATA -> viewModel.shareData()
                ShortcutAction.OPEN_ASSISTANT -> context.openAssistant()
            }
        },
    )
    state.error?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::errorShown,
            text = { Text(message) },
            confirmButton = { TextButton(viewModel::errorShown) { Text(stringResource(R.string.ai_shortcuts_ok)) } },
        )
    }
}

/** Android's digital assistant (Google Assistant, or Gemini where it has replaced it); nothing without one. */
private fun Context.openAssistant() {
    try {
        startActivity(Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // As iOS's `UIApplication.open` with nothing to open it.
    }
}

/**
 * AI Shortcuts Pack (iOS `AIShortcutsPackView`, ViewsAIShortcutsPackView.swift): the back button and "AI Shortcuts
 * Pack", then a plain list of the six cards, each the emoji and name, what it does, its actions as tags, "How to Set Up"
 * opening the numbered steps, and its button. [initiallyOpen] opens cards' steps (by index) for screenshots.
 */
@Composable
internal fun AiShortcutsPage(
    onBack: () -> Unit,
    onAction: (ShortcutAction) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    initiallyOpen: Set<Int> = emptySet(),
) {
    val title = stringResource(R.string.ai_shortcuts_title)
    var open by rememberSaveable { mutableStateOf(initiallyOpen.toList()) }
    // iOS's plain list: Native keeps the system's background, the other styles their canvas (`styledList`).
    val background = if (ClearlistTheme.style == ClearlistStyle.NATIVE) systemSheetBackground() else ClearlistTheme.colors.canvas
    Column(Modifier.fillMaxSize().background(background).semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            itemsIndexed(ShortcutConcept.ALL) { index, concept ->
                Separator()
                ConceptCard(
                    concept,
                    expanded = index in open,
                    onToggle = { open = if (index in open) open - index else open + index },
                    onAction = { onAction(concept.action) },
                )
            }
            item { Spacer(Modifier.height(footInset() + 16.dp)) }
        }
    }
}

/** A plain list's separator, from the cards' names to the trailing edge. */
@Composable
private fun Separator() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = SEPARATOR_START)
            .height(0.5.dp)
            .background(ClearlistTheme.colors.separator),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConceptCard(
    concept: ShortcutConcept,
    expanded: Boolean,
    onToggle: () -> Unit,
    onAction: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = CARD_VERTICAL),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
            BasicText(concept.emoji, style = textStyle(AppTextStyle.TITLE2, colors.text))
            Spacer(Modifier.width(8.dp))
            BasicText(stringResource(concept.name), style = appText(17f, colors.text, FontWeight.SemiBold))
        }
        BasicText(stringResource(concept.description), style = textStyle(AppTextStyle.SUBHEADLINE, formSecondaryText()))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            concept.tags.forEach { tag ->
                BasicText(
                    stringResource(tag),
                    Modifier
                        .background(colors.field, StyleMetrics.Capsule)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    style = appText(11f, colors.text, FontWeight.Medium),
                )
            }
        }
        // iOS's DisclosureGroup: its label and a chevron that turns down as the steps open.
        val shown = stringResource(if (expanded) R.string.ai_shortcuts_expanded else R.string.ai_shortcuts_collapsed)
        // 48 dp tall to touch (house style §9): this row and the action below sit 10 apart, too close for Compose's reach.
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = shown },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                stringResource(R.string.ai_shortcuts_how_to),
                Modifier.weight(1f),
                style = appText(14f, colors.text, FontWeight.Medium),
            )
            // Turned to point down when open. Right to left the chevron is drawn mirrored, pointing left, so it turns
            // the other way (M14b).
            val down = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f
            Symbol("chevron.right", 14f, colors.text, Modifier.rotate(if (expanded) down else 0f))
        }
        if (expanded) {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                concept.steps.forEachIndexed { index, step ->
                    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BasicText(
                            stringResource(R.string.ai_shortcuts_step_number, index + 1),
                            style = appText(13f, formSecondaryText(), FontWeight.SemiBold, FontDesign.ROUNDED),
                        )
                        BasicText(stringResource(step), style = appText(13f, colors.text))
                    }
                }
            }
        }
        val (label, symbol) =
            when (concept.action) {
                ShortcutAction.OPEN_ASSISTANT -> R.string.ai_shortcuts_open_assistant to "arrow.up.right.square"
                ShortcutAction.SHARE_DATA -> R.string.ai_shortcuts_share_data to "square.and.arrow.up"
            }
        Row(
            Modifier.heightIn(min = MinTouch).clickable(role = Role.Button, onClick = onAction),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(FormMetrics.LabelIconWidth), contentAlignment = Alignment.CenterStart) { Symbol(symbol, 14f, colors.text) }
            BasicText(stringResource(label), style = appText(14f, colors.text, FontWeight.Medium))
        }
    }
}

/** Where the cards' separators start (settings-aishortcuts-*: under the names, past the emoji). */
private val SEPARATOR_START = 56.dp

/** iOS's `.padding(.vertical, 6)` inside a plain list row's own inset. */
private val CARD_VERTICAL = 17.dp
