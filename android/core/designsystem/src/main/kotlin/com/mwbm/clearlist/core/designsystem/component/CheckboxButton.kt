package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import kotlinx.coroutines.delay

/**
 * The tick box in the style's shape (iOS `CheckboxButton`, ViewsComponentsItemRow.swift:317-391): a circle (Native,
 * Tint, Soft), a square (Ledger, in its ink) or a rounded square (Compact), filled with the list's [color] and a
 * tick once collected. A tap bounces it to 1.2× for 0.14 s, plays a medium haptic (light when unticking) and, when
 * ticking, a burst of [Confetti]. The whole 32 × 44 frame takes the tap.
 *
 * TalkBack reads it as iOS VoiceOver does: the item's name, "Collected" or "Not collected", and "Double-tap to mark
 * collected" (a checkbox role, so it also says whether it's ticked).
 */
@Composable
public fun CheckboxButton(
    itemName: String,
    isChecked: Boolean,
    color: Color,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
    isPending: Boolean = false,
) {
    val tokens = ClearlistTheme.tokens
    val box = tokens.metrics.checkbox
    val haptics = rememberClearlistHaptics()
    var bouncing by remember { mutableStateOf(false) }
    // Each tick that collects plays its own burst, removed after 0.45 s (ViewsComponentsItemRow.swift:342-347).
    var confettiRun by remember { mutableIntStateOf(0) }
    var showConfetti by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (bouncing) ClearlistDurations.CHECKBOX_BOUNCE_SCALE else 1f,
        ClearlistMotion.checkboxBounce(),
        label = "checkbox bounce",
    )
    LaunchedEffect(bouncing) {
        if (bouncing) {
            delay(ClearlistDurations.CHECKBOX_BOUNCE.toLong())
            bouncing = false
        }
    }
    LaunchedEffect(confettiRun) {
        if (confettiRun > 0) {
            showConfetti = true
            delay(ClearlistDurations.CONFETTI_REMOVE.toLong())
            showConfetti = false
        }
    }
    val unchecked = tokens.colors.textTertiary.copy(alpha = box.uncheckedStrokeAlpha)
    val stroke by animateColorAsState(if (isChecked) color else unchecked, ClearlistMotion.checkboxFill(), label = "checkbox stroke")
    val shape = box.cornerRadius?.let { RoundedCornerShape(it) } ?: CircleShape
    val value =
        stringResource(
            when {
                isChecked -> R.string.checkbox_collected
                isPending -> R.string.checkbox_pending
                else -> R.string.checkbox_not_collected
            },
        )
    val hint = stringResource(if (isChecked) R.string.checkbox_action_uncollect else R.string.checkbox_action_collect)

    Box(
        modifier
            .size(box.hitWidth, box.hitHeight)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = false, radius = box.hitWidth / 2 + 4.dp),
                role = Role.Checkbox,
                onClickLabel = hint,
            ) {
                bouncing = true
                haptics(if (isChecked) ClearlistHaptic.LIGHT else ClearlistHaptic.MEDIUM)
                if (!isChecked) confettiRun++
                onToggle()
            }.semantics {
                contentDescription = itemName
                stateDescription = value
                toggleableState = ToggleableState(isChecked)
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(box.size)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.then(
                    if (isPending) {
                        // A tick waiting for an admin (docs/groups/DESIGN.md D33): a dashed ring with a clock, not a tick.
                        Modifier.drawBehind {
                            val width = box.strokeWidth.toPx()
                            val dashes = PathEffect.dashPathEffect(floatArrayOf(width * 2.5f, width * 2f))
                            val line = Stroke(width = width, pathEffect = dashes)
                            val inset = width / 2
                            val inner = Size(size.width - width, size.height - width)
                            val corner = box.cornerRadius
                            if (corner != null) {
                                drawRoundRect(color, Offset(inset, inset), inner, CornerRadius(corner.toPx()), style = line)
                            } else {
                                drawOval(color, Offset(inset, inset), inner, style = line)
                            }
                        }
                    } else {
                        Modifier.border(box.strokeWidth, stroke, shape)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isPending) Symbol("clock", box.size.value * 0.5f, color, scales = false)
            AnimatedVisibility(
                visible = isChecked,
                enter = scaleIn(ClearlistMotion.checkboxFill()) + fadeIn(ClearlistMotion.checkboxFill()),
                exit = scaleOut(ClearlistMotion.checkboxFill()) + fadeOut(ClearlistMotion.checkboxFill()),
            ) {
                Box(Modifier.size(box.size).background(color, shape), contentAlignment = Alignment.Center) {
                    // Half the box's size, bold on iOS; a fixed frame, so it doesn't follow the font scale.
                    Symbol("checkmark", box.size.value * 0.5f, box.checkmark, scales = false)
                }
            }
            if (showConfetti) key(confettiRun) { AnimatedConfetti(color) }
        }
    }
}
