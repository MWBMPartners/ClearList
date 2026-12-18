package com.mwbm.clearlist.feature.inbox

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.data.inbox.InboxFinding
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText

/*
 * The "Heads Up" group of the Smart Inbox sheet (S2-05; iOS ViewsInboxHeadsUp.swift and `headsUpSection` of ViewsInboxSheet.swift):
 * the proactive checks run on this device's own trips, receipts, recipes and shopping lists. A heads-up is a suggestion with a link to
 * the thing it is about; it never books, pays, messages or invites, and a person can dismiss one (kept on this device by the finding's
 * id, `InboxHeadsUpDismissals`). It doesn't count toward the toolbar badge.
 *
 * Identifiers (iOS): `inbox-headsup-<finding id>` (row), `inbox-headsup-open-<finding id>` and `inbox-headsup-dismiss-<finding id>`.
 *
 * Android draws a visible Dismiss button where iOS has a trailing swipe action, and the symbols Android has for iOS's
 * `calendar.badge.exclamationmark`, `moon.stars`, `arrow.triangle.swap` and `receipt` (none is in the design system's table).
 */

public const val INBOX_HEADSUP_HEADER_TAG: String = "inbox-headsup-header"
public const val INBOX_HEADSUP_FOOTER_TAG: String = "inbox-headsup-footer"

public fun inboxHeadsUpTag(id: String): String = "inbox-headsup-$id"

public fun inboxHeadsUpOpenTag(id: String): String = "inbox-headsup-open-$id"

public fun inboxHeadsUpDismissTag(id: String): String = "inbox-headsup-dismiss-$id"

/** What a heads-up shows besides its message (iOS `InboxHeadsUp`). */
public object InboxHeadsUp {
    /** The icon: the Android symbol for the check's iOS one. */
    public fun symbol(finding: InboxFinding): String =
        when (finding.check) {
            "overlap" -> "calendar.badge.clock"
            "arrival_gap" -> "moon.stars.fill"
            "missing_segment" -> "arrow.left.arrow.right"
            "duplicate_receipt", "receipt_total" -> "doc.text"
            else -> "fork.knife"
        }

    @StringRes
    public fun openTitle(finding: InboxFinding): Int =
        when (finding.link.kind) {
            "receipt" -> R.string.inbox_headsup_open_receipt
            "recipe" -> R.string.inbox_headsup_open_recipe
            else -> R.string.inbox_headsup_open_trip
        }
}

/**
 * The group: header, one row per finding, footer; nothing when there are none. [canOpen] is false for a finding with nowhere to go
 * (a recipe that isn't in a list).
 */
@Composable
public fun InboxHeadsUpGroup(
    findings: List<InboxFinding>,
    canOpen: (InboxFinding) -> Boolean,
    onOpen: (InboxFinding) -> Unit,
    onDismiss: (InboxFinding) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (findings.isEmpty()) return
    Column(modifier.fillMaxWidth()) {
        InboxHeadsUpHeader()
        for (finding in findings) InboxHeadsUpRow(finding, canOpen(finding), { onOpen(finding) }, { onDismiss(finding) })
        InboxHeadsUpFooter()
    }
}

/** The same group as items of the sheet's list: add it where the groups are laid out. */
public fun LazyListScope.inboxHeadsUpItems(
    findings: List<InboxFinding>,
    canOpen: (InboxFinding) -> Boolean,
    onOpen: (InboxFinding) -> Unit,
    onDismiss: (InboxFinding) -> Unit,
) {
    if (findings.isEmpty()) return
    item(key = "header-headsup") { InboxHeadsUpHeader() }
    items(findings.size, key = { "headsup-${findings[it].id}" }) { index ->
        val finding = findings[index]
        InboxHeadsUpRow(finding, canOpen(finding), { onOpen(finding) }, { onDismiss(finding) })
    }
    item(key = "footer-headsup") { InboxHeadsUpFooter() }
}

@Composable
private fun InboxHeadsUpHeader() {
    BasicText(
        stringResource(R.string.inbox_headsup_title).uppercase(),
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 17.dp, bottom = 8.dp)
            .testTag(INBOX_HEADSUP_HEADER_TAG)
            .semantics { heading() },
        style = appText(12f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold).copy(letterSpacing = 0.5.sp),
        maxLines = 1,
    )
}

@Composable
private fun InboxHeadsUpFooter() {
    BasicText(
        stringResource(R.string.inbox_headsup_footer),
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp).testTag(INBOX_HEADSUP_FOOTER_TAG),
        style = appText(13f, ClearlistTheme.colors.textSecondary),
    )
}

/** One heads-up (iOS `InboxHeadsUpRow`): the check's icon (warm when urgent), the message, and Open and Dismiss. */
@Composable
public fun InboxHeadsUpRow(
    finding: InboxFinding,
    canOpen: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .background(colors.surface, shape)
            .padding(12.dp)
            .testTag(inboxHeadsUpTag(finding.id)),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Symbol(
            InboxHeadsUp.symbol(finding),
            16f,
            if (finding.isUrgent) WarningText.color() else colors.textSecondary,
            Modifier.width(24.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BasicText(finding.message, style = appText(15f, colors.text))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                if (canOpen) {
                    TextAction(stringResource(InboxHeadsUp.openTitle(finding)), colors.accent, inboxHeadsUpOpenTag(finding.id), onOpen)
                }
                TextAction(
                    stringResource(R.string.inbox_headsup_dismiss),
                    colors.textSecondary,
                    inboxHeadsUpDismissTag(finding.id),
                    onDismiss,
                )
            }
        }
    }
}

@Composable
private fun TextAction(
    text: String,
    color: androidx.compose.ui.graphics.Color,
    tag: String,
    onClick: () -> Unit,
) {
    BasicText(
        text,
        Modifier
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, indication = ripple(), interactionSource = null, onClick = onClick)
            .testTag(tag)
            .padding(top = 12.dp),
        style = appText(14f, color, FontWeight.Medium),
    )
}
