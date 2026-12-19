package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.RulesPreset

/** One of the five List Rules switches (docs/groups/DESIGN.md D32). */
public enum class RuleToggle {
    ADD,
    TICK,
    APPROVAL,
    CLEAR,
    DELETE_OWN,
    ;

    public fun get(rules: ListRules): Boolean =
        when (this) {
            ADD -> rules.membersAdd
            TICK -> rules.membersTick
            APPROVAL -> rules.tickApproval
            CLEAR -> rules.membersClear
            DELETE_OWN -> rules.membersDeleteOwn
        }

    public fun set(
        rules: ListRules,
        on: Boolean,
    ): ListRules =
        when (this) {
            ADD -> rules.copy(membersAdd = on)
            TICK -> rules.copy(membersTick = on)
            APPROVAL -> rules.copy(tickApproval = on)
            CLEAR -> rules.copy(membersClear = on)
            DELETE_OWN -> rules.copy(membersDeleteOwn = on)
        }
}

/**
 * What List Rules shows (§5.3 7): the rules in force, whether this person may change them (the owner only, D30), and, on a
 * grouped list, whether it follows its group.
 */
public data class ListRulesState(
    val name: String,
    val rules: ListRules,
    /** The owner: switches and presets work; everyone else reads them with "Set by {owner}". */
    val canEdit: Boolean,
    val ownerName: String? = null,
    /** On a grouped list: it follows the group's rules ([followGroup]) or has its own. Null when the list isn't grouped. */
    val followGroup: Boolean? = null,
    val saving: Boolean = false,
    val error: Boolean = false,
)

/**
 * List Rules (§5.3 7): preset chips on top (Everyday, Chores, and Custom only while the switches match neither), the five
 * switches, and on a grouped list a header saying whether it follows the group, with "Customise for this list" or "Reset to
 * group". Read-only with "Set by {owner}" for everyone but the owner.
 */
@Composable
public fun ListRulesPage(
    state: ListRulesState,
    onDone: () -> Unit,
    onPreset: (RulesPreset) -> Unit,
    onToggle: (RuleToggle, Boolean) -> Unit,
    onCustomise: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val preset = state.rules.preset
    GroupsPage(
        title = stringResource(R.string.rules_title),
        modifier = modifier.testTag("list-rules"),
        trailing = { BarButton(stringResource(R.string.groups_done), onDone, bold = true) },
    ) {
        // The header: who set them, or whether the group does.
        val header =
            when {
                !state.canEdit && state.ownerName != null -> stringResource(R.string.rules_set_by, state.ownerName)
                state.followGroup == true -> stringResource(R.string.rules_following_group)
                state.followGroup == false -> stringResource(R.string.rules_customised)
                else -> null
            }
        if (header != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = 16.dp,
                        vertical = 12.dp,
                    ).styledCard()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BasicText(header, Modifier.testTag("rules-header"), style = formBody(colors.text))
                if (state.saving) BasicText(stringResource(R.string.rules_saving), style = formBody(formSecondaryText()))
            }
        }
        SectionLabel(stringResource(R.string.rules_presets_header))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val presets =
                buildList {
                    add(RulesPreset.EVERYDAY)
                    add(RulesPreset.CHORES)
                    if (preset == RulesPreset.CUSTOM) add(RulesPreset.CUSTOM)
                }
            for (option in presets) {
                PillChip(
                    text = presetName(option),
                    onClick = { if (state.canEdit && option != RulesPreset.CUSTOM) onPreset(option) },
                    modifier = Modifier.testTag("preset-${option.key}"),
                    accent = colors.accent,
                    selected = option == preset,
                )
            }
        }
        Footnote(presetDetail(preset))

        SectionLabel(stringResource(R.string.rules_toggles_header))
        val toggles = RuleToggle.entries
        Column {
            toggles.forEachIndexed { index, toggle ->
                FormToggleRow(
                    position = FormRowPosition.of(index, toggles.size),
                    title = toggleTitle(toggle),
                    checked = toggle.get(state.rules),
                    onCheckedChange = { if (state.canEdit) onToggle(toggle, it) },
                    modifier = Modifier.testTag("rule-${toggle.name.lowercase()}"),
                    enabled = state.canEdit,
                )
            }
        }
        Footnote(stringResource(R.string.rules_toggles_footer))
        if (state.error) Footnote(stringResource(R.string.rules_error))

        // On a grouped list the owner can leave the group's rules or set the list's own.
        if (state.canEdit && state.followGroup != null) {
            Column(Modifier.padding(top = 16.dp)) {
                FormActionRow(
                    position = FormRowPosition.ONLY,
                    title = stringResource(if (state.followGroup) R.string.rules_customise else R.string.rules_reset_to_group),
                    onClick = if (state.followGroup) onCustomise else onReset,
                    modifier = Modifier.testTag(if (state.followGroup) "rules-customise" else "rules-reset"),
                )
            }
        }
    }
}

@Composable
private fun presetName(preset: RulesPreset): String =
    stringResource(
        when (preset) {
            RulesPreset.EVERYDAY -> R.string.rules_preset_everyday
            RulesPreset.CHORES -> R.string.rules_preset_chores
            RulesPreset.CUSTOM -> R.string.rules_preset_custom
        },
    )

@Composable
private fun presetDetail(preset: RulesPreset): String =
    stringResource(
        when (preset) {
            RulesPreset.EVERYDAY -> R.string.rules_preset_everyday_detail
            RulesPreset.CHORES -> R.string.rules_preset_chores_detail
            RulesPreset.CUSTOM -> R.string.rules_preset_custom_detail
        },
    )

@Composable
private fun toggleTitle(toggle: RuleToggle): String =
    stringResource(
        when (toggle) {
            RuleToggle.ADD -> R.string.rules_members_add
            RuleToggle.TICK -> R.string.rules_members_tick
            RuleToggle.APPROVAL -> R.string.rules_tick_approval
            RuleToggle.CLEAR -> R.string.rules_members_clear
            RuleToggle.DELETE_OWN -> R.string.rules_members_delete_own
        },
    )
