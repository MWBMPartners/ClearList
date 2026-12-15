package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion

/**
 * iOS `.buttonStyle(.tactile)` (`TactilePressStyle`, UtilitiesTheme.swift:98-106): while [interactionSource] is
 * pressed the content shrinks to 96% and fades to 90% on the snappy spring.
 */
@Composable
public fun Modifier.tactile(interactionSource: InteractionSource): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) ClearlistDurations.TACTILE_PRESS_SCALE else 1f,
        ClearlistMotion.snappy(),
        label = "tactile scale",
    )
    val alpha by animateFloatAsState(
        if (pressed) ClearlistDurations.TACTILE_PRESS_OPACITY else 1f,
        ClearlistMotion.snappy(),
        label = "tactile alpha",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
        this.alpha = alpha
    }
}

/**
 * An icon button in a screen's header (iOS `StyleIconButton`, ViewsComponentsStyleKit.swift:324-337): 44 × 44, the
 * icon at 17 pt in the accent (Native), the text colour (Soft) or textSecondary; Native and Soft sit it on a surface
 * circle. [badge] adds the accentFill dot (Compact's archive). [label] is what TalkBack reads.
 */
@Composable
public fun StyleIconButton(
    symbol: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
) {
    val tokens = ClearlistTheme.tokens
    val button = tokens.metrics.iconButton
    Box(
        modifier
            .size(button.size)
            .clip(CircleShape)
            .then(button.backing?.let { Modifier.background(it, CircleShape) } ?: Modifier)
            .clickable(interactionSource = interactionSource, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(symbol, button.icon.size, button.tint)
        if (badge) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = button.badgeOffsetX, y = button.badgeOffsetY)
                    .size(button.badgeSize)
                    .background(tokens.colors.accentFill, CircleShape),
            )
        }
    }
}

/**
 * The full-width call to action (iOS `accentButton(color:)`, UtilitiesTheme.swift:113-148) in the style's button
 * shape: a capsule, or Compact's rounded rectangle. The style's accent (the default, or [color] equal to the accent
 * or CTA) fills with accentFill and its own text colour; any other colour (a list's, Done Shopping's green) takes
 * white or black text, whichever reads ([Contrast.textOn]). Disabled, it is the secondary text on the field grey
 * (white on a grey fill read at 1.5–1.7:1). Presses are [tactile], with a ripple.
 *
 * @param symbol an SF Symbol before the text ("checkmark.circle.fill" on Done Shopping), or none.
 */
@Composable
public fun AccentButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color? = null,
    symbol: String? = null,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val button = tokens.metrics.accentButton
    val isAccent = color == null || color == colors.accent || color == colors.cta
    val fill =
        when {
            !enabled -> colors.field
            isAccent -> colors.accentFill
            else -> color
        }
    val content =
        when {
            !enabled -> colors.textSecondary
            isAccent -> colors.onAccentFill
            else -> Contrast.textOn(fill)
        }
    val source = interactionSource ?: remember { MutableInteractionSource() }
    Row(
        modifier
            .fillMaxWidth()
            .tactile(source)
            .clip(button.shape)
            .background(fill, button.shape)
            .clickable(source, ripple(color = content), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = button.verticalPadding),
        horizontalArrangement = Arrangement.spacedBy(LABEL_ICON_SPACING, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) Symbol(symbol, button.text.size, content)
        BasicText(text, style = button.text.style(content).copy(textAlign = TextAlign.Center))
    }
}

/** The space SwiftUI's `Label` leaves between its icon and title at body sizes. */
internal val LABEL_ICON_SPACING = 6.dp
