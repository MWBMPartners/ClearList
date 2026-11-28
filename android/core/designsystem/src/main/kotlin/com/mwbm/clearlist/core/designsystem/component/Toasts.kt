package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle

/**
 * The bar that offers Undo after a list is deleted (iOS `UndoDeleteBar`, ViewsComponentsListDeletionUndo.swift:130-155):
 * a bin, the message ("Deleted “Weekly shop”") and Undo in the accent, on a floating surface card with a soft
 * shadow. TalkBack announces it as iOS VoiceOver does ("… Undo available."); Undo is `undo-delete`.
 */
@Composable
public fun UndoBar(
    message: String,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(16.dp)
    val subheadline = AppFont.app(tokens.style, AppTextStyle.SUBHEADLINE, FontWeight.Medium)
    val announcement = stringResource(R.string.undo_available, message)
    Row(
        modifier
            .fillMaxWidth()
            .dropShadow(shape, Shadow(radius = 12.dp, color = Color.Black.copy(alpha = 0.15f), offset = DpOffset(0.dp, 4.dp)))
            .background(colors.surface, shape)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The bin takes the screen's body size (appStyled sets `.font(.app(.body))`).
        Symbol("trash", AppFont.size(tokens.style, AppTextStyle.BODY), colors.textSecondary)
        BasicText(
            message,
            Modifier
                .weight(1f)
                .semantics {
                    contentDescription = announcement
                    liveRegion = LiveRegionMode.Polite
                },
            style = subheadline.copy(color = colors.text),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // SwiftUI's Spacer(minLength: 8) before the button, inside HStack(spacing: 12).
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onUndo)
                .testTag("undo-delete"),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                stringResource(R.string.undo),
                style = AppFont.app(tokens.style, AppTextStyle.SUBHEADLINE, FontWeight.Bold).copy(color = tokens.brand),
            )
        }
    }
}

/**
 * The toast after an item is swiped away (iOS `UndoToast`, ViewsListDetailView.swift:3254-3276): "{item} deleted"
 * and a blue Undo on the surface, just above the add bar.
 */
@Composable
public fun UndoToast(
    itemName: String,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Row(
        modifier
            .padding(bottom = 4.dp)
            .fillMaxWidth()
            .background(colors.surface, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            stringResource(R.string.item_deleted, itemName),
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = appText(14f, colors.textSecondary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // HStack's spacing either side of its Spacer.
        Spacer(Modifier.width(16.dp))
        BasicText(
            stringResource(R.string.undo),
            Modifier.clickable(interactionSource = null, indication = ripple(bounded = false), role = Role.Button, onClick = onUndo),
            style = appText(14f, tokens.system.blue, FontWeight.SemiBold),
        )
    }
}

/**
 * A short confirmation above the add bar (iOS's template toast, ViewsListDetailView.swift:1584-1594): a tick and
 * the message ("Saved Groceries as a template") on the field colour. The screen hides it after
 * [MESSAGE_TOAST_MILLIS], a newer one restarting the wait, and plays the success haptic.
 */
@Composable
public fun MessageToast(
    message: String,
    modifier: Modifier = Modifier,
    symbol: String = "checkmark.circle.fill",
) {
    val colors = ClearlistTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .background(colors.field, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(LABEL_ICON_SPACING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(symbol, 14f, colors.text)
        BasicText(message, style = appText(14f, colors.text, FontWeight.Medium))
    }
}

/**
 * Shows [content] sliding up from the bottom and fading, as iOS's toasts and Undo bar arrive and leave
 * (`.move(edge: .bottom).combined(with: .opacity)`); [listDeletion] uses the Undo bar's spring (0.35, 0.85), else
 * the list screen's easeInOut 0.2 s.
 */
@Composable
public fun ToastVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    listDeletion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val offset: FiniteAnimationSpec<IntOffset> =
        if (listDeletion) ClearlistMotion.iosSpring(0.35, 0.85) else tween(TOAST_MOVE, easing = ClearlistEasing.EaseInOut)
    val fade: FiniteAnimationSpec<Float> =
        if (listDeletion) ClearlistMotion.iosSpring(0.35, 0.85) else tween(TOAST_MOVE, easing = ClearlistEasing.EaseInOut)
    AnimatedVisibility(
        visible,
        modifier,
        enter = slideInVertically(offset) { it } + fadeIn(fade),
        exit = slideOutVertically(offset) { it } + fadeOut(fade),
    ) { content() }
}

/** How long a list's deleted state waits for Undo (iOS `ListDeleter.undoWindow`). */
public const val LIST_UNDO_WINDOW_MILLIS: Long = 6_000

/** How long a deleted item waits for Undo (ViewsListDetailView.swift:2016). */
public const val ITEM_UNDO_WINDOW_MILLIS: Long = 4_000

/** How long a [MessageToast] stays (ViewsListDetailView.swift:1417). */
public const val MESSAGE_TOAST_MILLIS: Long = 2_500

private const val TOAST_MOVE = 200
