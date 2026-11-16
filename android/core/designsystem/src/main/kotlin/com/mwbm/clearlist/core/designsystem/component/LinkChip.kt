package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.StyleMetrics

/**
 * An item's link as its row shows it: the page's [host], [icon] (the cached favicon, else a link glyph) and what
 * tapping it does. Rows never touch the network for the icon (iOS `LinkChip`, ViewsComponentsItemRow.swift:246-293).
 */
@Immutable
public class ItemLinkChip(
    public val host: String,
    public val icon: ImageBitmap?,
    public val onOpen: () -> Unit,
)

/**
 * The link as a capsule (iOS `LinkChip`, ViewsComponentsItemRow.swift:246-293): the favicon at 14 dp (radius 3) or a
 * link glyph, then the host, 12 medium on one line, truncated in the middle, secondary on the field colour; at most 140
 * wide. A button nested in the row's, like the checkbox, dimmed to 45% once collected. The capsule is drawn at its own
 * size inside a 48 dp touch target (iOS's frame is 44 pt; Android's minimum is 48 dp, docs/ACCESSIBILITY.md).
 * TalkBack reads "Open {host}"; the tag is `item-link-{item name}`.
 */
@Composable
public fun LinkChip(
    itemName: String,
    chip: ItemLinkChip,
    isChecked: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val label = stringResource(R.string.item_link_open_host, chip.host)
    Box(
        modifier
            .testTag("item-link-$itemName")
            .widthIn(max = MAX_WIDTH)
            .heightIn(min = TOUCH_TARGET)
            .alpha(if (isChecked) CHECKED_ALPHA else 1f)
            .clickable(role = Role.Button, onClick = chip.onOpen)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier
                .clearAndSetSemantics {}
                .background(colors.field, StyleMetrics.Capsule)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = chip.icon
            if (icon != null) {
                Image(icon, contentDescription = null, modifier = Modifier.size(14.dp).clip(RoundedCornerShape(3.dp)))
            } else {
                Symbol("link", 10f, colors.textSecondary)
            }
            BasicText(
                chip.host,
                Modifier.weight(1f, fill = false),
                style = appText(12f, colors.textSecondary, FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
    }
}

private val MAX_WIDTH = 140.dp
private val TOUCH_TARGET = 48.dp
private const val CHECKED_ALPHA = 0.45f
