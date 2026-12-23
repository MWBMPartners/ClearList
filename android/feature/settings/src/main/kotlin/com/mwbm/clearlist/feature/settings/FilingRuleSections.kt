package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.ListsAbout
import com.mwbm.clearlist.core.data.inbox.StoredFilingRule
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.feature.inbox.R as InboxR

// Learned Rules for things of any kind (ClearList V2 A12, UNI-03; iOS `FilingRuleSections`, ViewsFilingRules.swift): where
// things like this usually go, the rules the person wrote or accepted, each removable, and a reset. Kept on this phone only.

internal data class FilingState(
    /** Each learned place with the words it was learned under. */
    val learned: List<Pair<DestinationRule, String>> = emptyList(),
    val rules: List<StoredFilingRule> = emptyList(),
    /** The words each list is known by from what was filed there. */
    val keptUnder: List<InboxStore.KeptUnder> = emptyList(),
    /** What each list was read to be for, while the person has that on. */
    val about: List<AboutWords> = emptyList(),
    val places: List<DestinationContainer> = emptyList(),
    /** The places a new rule may point to. */
    val targets: List<DestinationContainer> = emptyList(),
    val canReset: Boolean = false,
)

internal class FilingActions(
    val accept: (DestinationRule) -> Unit = {},
    val forget: (String) -> Unit = {},
    val remove: (String) -> Unit = {},
    val forgetWords: (List<String>) -> Unit = {},
    val write: (String, Destination) -> Unit = { _, _ -> },
    val reset: () -> Unit = {},
    val changeAbout: ((ListsAbout) -> ListsAbout) -> Unit = {},
    /** Opens the person's own words for a list. */
    val editAbout: (String) -> Unit = {},
)

@Composable
internal fun filingSections(
    state: FilingState,
    actions: FilingActions,
): List<FormSection> {
    fun name(id: String?): String =
        state.places
            .firstOrNull { it.id == id }
            ?.name
            .orEmpty()
    val sections = mutableListOf<FormSection>()
    if (state.learned.isNotEmpty()) {
        sections +=
            FormSection(
                stringResource(InboxR.string.filing_usually),
                state.learned.map { (rule, words) ->
                    { position ->
                        FormRow(position, vertical = 12.dp) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                RuleWords(
                                    words,
                                    name(rule.choice.id),
                                    stringResource(InboxR.string.filing_in_a_row, rule.count.toString()),
                                    "filing-learned-${rule.key}",
                                )
                                RuleButton(
                                    stringResource(InboxR.string.filing_make_rule),
                                    destructive = false,
                                    enabled = true,
                                    tag = "filing-accept-${rule.key}",
                                    onClick = { actions.accept(rule) },
                                )
                                RuleButton(
                                    stringResource(InboxR.string.inbox_learned_forget),
                                    destructive = true,
                                    enabled = true,
                                    tag = "filing-forget-${rule.key}",
                                    spoken = stringResource(InboxR.string.inbox_learned_forget_spoken, words),
                                    onClick = { actions.forget(rule.key) },
                                )
                            }
                        }
                    }
                },
                rowKeys = state.learned.map { "learned:" + it.first.key },
            )
    }
    if (state.keptUnder.isNotEmpty()) {
        sections +=
            FormSection(
                stringResource(InboxR.string.filing_words),
                state.keptUnder.map { kept ->
                    { position ->
                        FormRow(position, vertical = 12.dp) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Column(
                                    Modifier.semantics(mergeDescendants = true) {}.testTag("filing-words-${kept.list}"),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    BasicText(kept.name, style = appText(17f, ClearlistTheme.colors.text, FontWeight.SemiBold))
                                    BasicText(kept.words.joinToString(", "), style = appText(15f, ClearlistTheme.colors.text))
                                }
                                RuleButton(
                                    stringResource(InboxR.string.inbox_learned_forget),
                                    destructive = true,
                                    enabled = true,
                                    tag = "filing-words-forget-${kept.list}",
                                    spoken = stringResource(InboxR.string.filing_words_forget_spoken, kept.name),
                                    onClick = { actions.forgetWords(kept.items) },
                                )
                            }
                        }
                    }
                },
                footer = stringResource(InboxR.string.filing_words_footer),
                rowKeys = state.keptUnder.map { "words:" + it.list },
            )
    }
    listAboutWords(state.about, actions.changeAbout, actions.editAbout)?.let { sections += it }
    val rows: MutableList<@Composable (com.mwbm.clearlist.core.designsystem.component.FormRowPosition) -> Unit> =
        state.rules
            .map<StoredFilingRule, @Composable (com.mwbm.clearlist.core.designsystem.component.FormRowPosition) -> Unit> { rule ->
                { position ->
                    FormRow(position, vertical = 12.dp) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            RuleWords(
                                stringResource(InboxR.string.filing_about, rule.about),
                                name(rule.target),
                                stringResource(
                                    if (rule.origin == "written") InboxR.string.filing_written else InboxR.string.filing_accepted,
                                ),
                                "filing-rule-${rule.id}",
                            )
                            RuleButton(
                                stringResource(InboxR.string.filing_remove),
                                destructive = true,
                                enabled = true,
                                tag = "filing-remove-${rule.id}",
                                spoken = stringResource(InboxR.string.filing_remove_spoken, rule.about),
                                onClick = { actions.remove(rule.id) },
                            )
                        }
                    }
                }
            }.toMutableList()
    rows += { position -> FormRow(position, vertical = 12.dp) { Column(Modifier.weight(1f)) { AddRule(state.targets, actions.write) } } }
    if (state.canReset) {
        rows += { position -> FormRow(position, vertical = 12.dp) { Column(Modifier.weight(1f)) { Reset(actions.reset) } } }
    }
    sections +=
        FormSection(
            stringResource(InboxR.string.filing_your_rules),
            rows,
            footer = stringResource(InboxR.string.filing_footer),
        )
    return sections
}

@Composable
private fun RuleWords(
    title: String,
    place: String,
    note: String,
    tag: String,
) {
    Column(Modifier.semantics(mergeDescendants = true) {}.testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(title, style = appText(17f, ClearlistTheme.colors.text, FontWeight.SemiBold))
        BasicText(place, style = appText(15f, ClearlistTheme.colors.text))
        BasicText(note, style = appText(13f, formSecondaryText()))
    }
}

/** "Add a Rule…": the words, then the list to suggest. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddRule(
    targets: List<DestinationContainer>,
    write: (String, Destination) -> Unit,
) {
    val colors = ClearlistTheme.colors
    var adding by rememberSaveable { mutableStateOf(false) }
    var words by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    if (!adding) {
        RuleButton(
            stringResource(InboxR.string.filing_add),
            destructive = false,
            enabled = true,
            tag = "filing-add",
            onClick = { adding = true },
        )
        return
    }
    val about = stringResource(InboxR.string.filing_things_about)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(about, style = appText(13f, formSecondaryText()))
        BasicTextField(
            words,
            { words = it },
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .background(colors.field, RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius))
                .testTag("filing-words")
                .semantics { contentDescription = about }
                .padding(12.dp),
            textStyle = appText(17f, colors.text),
            cursorBrush = SolidColor(colors.accent),
        )
        BasicText(stringResource(InboxR.string.filing_words_note), style = appText(13f, formSecondaryText()))
        BasicText(stringResource(InboxR.string.filing_suggest_list), style = appText(13f, formSecondaryText()))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            targets.forEach { place ->
                val on = place.id == target
                PillChip(
                    if (on) "✓ ${place.name}" else place.name,
                    { target = place.id },
                    Modifier.heightIn(min = MinTouch).semantics { selected = on },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillChip(stringResource(InboxR.string.filing_save), {
                val place = targets.firstOrNull { it.id == target }
                if (place != null && words.isNotBlank()) {
                    write(words, Destination(false, place.kind, place.id))
                    adding = false
                    words = ""
                    target = null
                }
            }, Modifier.heightIn(min = MinTouch).testTag("filing-save"))
            PillChip(stringResource(InboxR.string.filing_cancel), { adding = false }, Modifier.heightIn(min = MinTouch))
        }
    }
}

/** Reset asks once before it does it. */
@Composable
private fun Reset(reset: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (asking) BasicText(stringResource(InboxR.string.filing_reset_ask), style = appText(15f, ClearlistTheme.colors.text))
        RuleButton(
            stringResource(if (asking) InboxR.string.filing_reset_confirm else InboxR.string.filing_reset),
            destructive = true,
            enabled = true,
            tag = "filing-reset",
            onClick = {
                if (asking) reset()
                asking = !asking
            },
        )
    }
}
