package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.feature.listdetail.ContextMenu
import com.mwbm.clearlist.feature.listdetail.MenuEntry
import com.mwbm.clearlist.feature.listdetail.longPressMenu

// A claimable line of a bill (holiday plan M7, docs/plans/designs/M7-bills.md §5.5, §5.7): the title and total, who has what, and
// what nobody has. One tap claims one more (up to the next whole unit, then back to none); a long press offers Claim All, Claim
// Part, Share Among, Unclaim and the managers' edits. To TalkBack the row is one element with the same actions by name. iOS:
// ViewsComponentsBillLineRow.swift.

/** What the row says; the screen works these out from the bill (iOS `BillLineRow.Content`, :14-25). */
@Immutable
internal data class BillLineContent(
    val title: String,
    val total: String,
    /** "You 2 · Sam 1", empty when nobody has any. */
    val claimers: String,
    /** "½ unclaimed", null when it is all claimed. */
    val unclaimed: String?,
    /** TalkBack's label and value, and the line's name for the test tag. */
    val accessibilityLabel: String,
    val accessibilityValue: String,
    val tag: String,
)

/** What the row can do; null leaves the action out of the menu (iOS `BillLineRow.Actions`, :28-39). */
@Immutable
internal class BillLineActions(
    val tap: () -> Unit,
    val claimAll: () -> Unit,
    val claimPart: (Long) -> Unit,
    val unclaim: (() -> Unit)? = null,
    val shareAmong: (() -> Unit)? = null,
    val edit: (() -> Unit)? = null,
    val delete: (() -> Unit)? = null,
    /** VoiceOver's adjust up and down: by whole units, never cycling (iOS :62-68); TalkBack gets them as custom actions. */
    val increment: (() -> Unit)? = null,
    val decrement: (() -> Unit)? = null,
)

/** The font scale from which iOS's `isAccessibilitySize` stacks a row's parts. */
internal const val ACCESSIBILITY_FONT_SCALE = 1.5f

@Composable
internal fun BillLineRow(
    content: BillLineContent,
    isInteractive: Boolean,
    highlightsUnclaimed: Boolean,
    actions: BillLineActions,
    modifier: Modifier = Modifier,
    initiallyMenuOpen: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    val orange = ClearlistTheme.tokens.system.orange
    val radius = ClearlistTheme.metrics.cardRadius
    val shape = RoundedCornerShape(radius)
    val stacked = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE
    var menu by remember { mutableStateOf(initiallyMenuOpen) }
    var claimPart by remember { mutableStateOf(false) }
    val claimOneMore = stringResource(R.string.bill_claim_one_more)
    val claimAll = stringResource(R.string.bill_claim_all)
    val unclaim = stringResource(R.string.bill_unclaim)
    val shareAmong = stringResource(R.string.bill_share_among)
    val hint = stringResource(R.string.bill_line_hint)
    val unitMore = stringResource(R.string.bill_claim_unit_more)
    val unitFewer = stringResource(R.string.bill_claim_unit_fewer)

    val semanticsModifier =
        Modifier.semantics(mergeDescendants = true) {
            contentDescription = content.accessibilityLabel
            stateDescription = content.accessibilityValue
            if (isInteractive) {
                onClick(label = hint) { actions.tap().let { true } }
                customActions =
                    buildList {
                        add(CustomAccessibilityAction(claimOneMore) { actions.tap().let { true } })
                        add(CustomAccessibilityAction(claimAll) { actions.claimAll().let { true } })
                        actions.increment?.let { run -> add(CustomAccessibilityAction(unitMore) { run().let { true } }) }
                        actions.decrement?.let { run -> add(CustomAccessibilityAction(unitFewer) { run().let { true } }) }
                        actions.unclaim?.let { run -> add(CustomAccessibilityAction(unclaim) { run().let { true } }) }
                        actions.shareAmong?.let { run -> add(CustomAccessibilityAction(shareAmong) { run().let { true } }) }
                    }
            }
        }
    Box(
        modifier
            .fillMaxWidth()
            .testTag(content.tag)
            .then(semanticsModifier)
            .clip(shape)
            .background(colors.surface, shape)
            .then(if (highlightsUnclaimed) Modifier.background(orange.copy(alpha = 0.12f), shape) else Modifier)
            .then(
                if (isInteractive) {
                    Modifier.clickable(interactionSource = null, indication = ripple(), onClick = actions.tap).longPressMenu(true) {
                        menu =
                            true
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        if (highlightsUnclaimed) {
            // The row's height is the content's, so the bar takes the parent's size and stands at its start (a plain fillMaxHeight in
            // a wrap-content Box has no height to fill and draws nothing).
            Box(
                Modifier
                    .matchParentSize()
                    .padding(vertical = 6.dp)
                    .wrapContentWidth(Alignment.Start)
                    .width(3.dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(orange),
            )
        }
        val parts: @Composable () -> Unit = {
            // The words are in the row's label and value: TalkBack reads them once, not again (iOS `.accessibilityElement(.ignore)`).
            Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(content.title, style = AppFont.app(AppTextStyle.BODY).copy(color = colors.text))
                if (content.claimers.isNotEmpty()) {
                    BasicText(content.claimers, style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.textSecondary))
                }
                content.unclaimed?.let {
                    BasicText(it, style = AppFont.app(AppTextStyle.SUBHEADLINE, FontWeight.SemiBold).copy(color = WarningText.color()))
                }
            }
        }
        val total: @Composable () -> Unit = {
            BasicText(
                content.total,
                Modifier.clearAndSetSemantics {},
                style =
                    AppFont
                        .appNumber(
                            AppFont.size(ClearlistTheme.style, AppTextStyle.BODY),
                            FontWeight.SemiBold,
                        ).copy(color = colors.text),
            )
        }
        if (stacked) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                parts()
                total()
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.weight(1f)) { parts() }
                total()
            }
        }
        if (isInteractive) {
            ContextMenu(
                expanded = menu,
                onDismiss = {
                    menu = false
                    claimPart = false
                },
                entries = menuEntries(actions, claimPart) { claimPart = true },
                closesOnPick = { it.tag != CLAIM_PART_TAG },
            )
        }
    }
}

private const val CLAIM_PART_TAG = "bill-claim-part"

/** The long-press menu (iOS `menu`, :111-130): Claim All, Claim Part ▸ Half / A Third / A Quarter, and the rest. */
@Composable
private fun menuEntries(
    actions: BillLineActions,
    inClaimPart: Boolean,
    openClaimPart: () -> Unit,
): List<MenuEntry> {
    if (inClaimPart) {
        return listOf(
            MenuEntry(stringResource(R.string.bill_part_half), null) { actions.claimPart(2) },
            MenuEntry(stringResource(R.string.bill_part_third), null) { actions.claimPart(3) },
            MenuEntry(stringResource(R.string.bill_part_quarter), null) { actions.claimPart(4) },
        )
    }
    return buildList {
        add(MenuEntry(stringResource(R.string.bill_claim_all), "checkmark.circle") { actions.claimAll() })
        add(MenuEntry(stringResource(R.string.bill_claim_part), "chart.pie", tag = CLAIM_PART_TAG) { openClaimPart() })
        actions.shareAmong?.let { run -> add(MenuEntry(stringResource(R.string.bill_share_among), "person.2") { run() }) }
        actions.unclaim?.let { run -> add(MenuEntry(stringResource(R.string.bill_unclaim), "xmark.circle") { run() }) }
        actions.edit?.let { run -> add(MenuEntry(stringResource(R.string.bill_edit_line), "pencil") { run() }) }
        actions.delete?.let { run -> add(MenuEntry(stringResource(R.string.bill_delete_line), "trash", destructive = true) { run() }) }
    }
}
