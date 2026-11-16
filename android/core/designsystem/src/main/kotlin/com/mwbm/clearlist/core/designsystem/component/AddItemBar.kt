package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont

/**
 * The field at the foot of a list (iOS `AddItemBar`, ViewsListDetailView.swift:2974-3107) in the style: Native's
 * grey capsule, Ledger's ruled line, Tint's and Soft's capsules with a filled mic, Compact's bordered box. A plus in
 * the list's colour leads (the typed item's remembered [liveEmoji] instead, once there's text), then the field
 * (`add-item`), camera and barcode buttons and the mic, which turns red and pulses while [isRecording]. It keeps no
 * text of its own: the list screen owns [text], adds on [onSubmit] and keeps the keyboard up. While [isBusy] (a link
 * waits up to 3 s for its page title) the field waits and a spinner takes the camera's and barcode's place (iOS
 * `isBusy`, ViewsListDetailView.swift:2981, :3011, :3019-3027).
 */
@Composable
public fun AddItemBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSubmit: () -> Unit,
    listColorHex: String,
    modifier: Modifier = Modifier,
    liveEmoji: String = "",
    isRecording: Boolean = false,
    isBusy: Boolean = false,
    onMicTap: () -> Unit = {},
    onCameraTap: () -> Unit = {},
    onBarcodeTap: () -> Unit = {},
    focusRequester: FocusRequester? = null,
    onFocusChange: (Boolean) -> Unit = {},
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val bar = tokens.metrics.addBar
    val ledger = tokens.style == ClearlistStyle.LEDGER
    val listColors = tokens.listColors(listColorHex)
    var focused by remember { mutableStateOf(false) }
    EndEditingWithTheKeyboard(focused)
    Row(
        modifier
            .fillMaxWidth()
            .padding(
                start = bar.outerHorizontalPadding,
                end = bar.outerHorizontalPadding,
                top = bar.outerTopPadding,
                bottom = bar.outerBottomPadding,
            ).height(bar.height)
            .then(bar.fill?.let { Modifier.background(it, bar.shape) } ?: Modifier)
            .then(bar.border?.let { Modifier.border(1.dp, it, bar.shape) } ?: Modifier)
            .then(
                bar.topRule?.let { rule -> Modifier.drawBehind { drawRect(rule, Offset.Zero, Size(size.width, 1.dp.toPx())) } } ?: Modifier,
            ).padding(start = bar.innerLeadingPadding, end = bar.innerTrailingPadding),
        horizontalArrangement = Arrangement.spacedBy(BAR_SPACING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The typed item's remembered emoji (decorative), else a plus.
        Crossfade(
            text.isEmpty() || liveEmoji.isEmpty(),
            Modifier.width(28.dp).clearAndSetSemantics {},
            animationSpec = tween(ClearlistDurations.ADD_BAR_EMOJI, easing = ClearlistEasing.EaseInOut),
            label = "add bar emoji",
        ) { plus ->
            Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
                if (plus) {
                    Symbol("plus", bar.plus.size, if (ledger) colors.textSecondary else listColors.base)
                } else {
                    BasicText(liveEmoji, style = AppFont.app(20f))
                }
            }
        }
        BasicTextField(
            text,
            onTextChange,
            Modifier
                .weight(1f)
                .padding(start = 6.dp)
                .testTag("add-item")
                .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
                .onFocusChanged {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                },
            enabled = !isBusy,
            textStyle = bar.text.style(colors.text),
            singleLine = true,
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
                        val placeholder =
                            if (tokens.style ==
                                ClearlistStyle.TINT
                            ) {
                                R.string.add_bar_placeholder_tint
                            } else {
                                R.string.add_bar_placeholder
                            }
                        BasicText(
                            stringResource(placeholder),
                            style = bar.text.style(tokens.system.placeholder),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    field()
                }
            },
        )
        if (isBusy) {
            val adding = stringResource(R.string.add_bar_adding_link)
            Box(
                Modifier
                    .size(bar.iconButtonWidth * 2, bar.iconButtonHeight)
                    .testTag("add-item-link-progress")
                    .semantics { contentDescription = adding },
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(Modifier.size(20.dp), color = colors.textSecondary, strokeWidth = 2.dp)
            }
        } else {
            BarIconButton("camera", stringResource(R.string.add_bar_camera), onCameraTap)
            BarIconButton("barcode.viewfinder", stringResource(R.string.add_bar_barcode), onBarcodeTap)
        }
        MicButton(isRecording, listColors.base, listColors.onTile, enabled = !isBusy, onMicTap)
    }
}

@Composable
private fun BarIconButton(
    symbol: String,
    label: String,
    onClick: () -> Unit,
) {
    val bar = ClearlistTheme.metrics.addBar
    Box(
        Modifier
            .size(bar.iconButtonWidth, bar.iconButtonHeight)
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = 20.dp),
                role = Role.Button,
                onClick = onClick,
            ).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, 17f, ClearlistTheme.colors.textSecondary) }
}

/** Tint fills the mic with the list's colour, Soft and Compact with the accent; Native and Ledger leave it plain. */
@Composable
private fun MicButton(
    isRecording: Boolean,
    listBase: Color,
    onListBase: Color,
    // Dictation would fill the disabled field, then the link's add clears it (ViewsListDetailView.swift:3093).
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val bar = tokens.metrics.addBar
    val red = tokens.system.red
    val fill =
        if (isRecording) {
            red
        } else if (bar.micFillIsListColor) {
            listBase
        } else {
            colors.accentFill
        }
    val glyph =
        if (isRecording) {
            Color.White
        } else if (bar.micFillIsListColor) {
            onListBase
        } else {
            colors.onAccentFill
        }
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(isRecording) {
        if (isRecording) {
            pulse.animateTo(
                1.2f,
                infiniteRepeatable(tween(ClearlistDurations.MIC_PULSE, easing = ClearlistEasing.EaseInOut), RepeatMode.Reverse),
            )
        } else {
            pulse.animateTo(1f, ClearlistMotion.iosSpring(0.3, 0.6))
        }
    }
    val label = stringResource(if (isRecording) R.string.add_bar_stop_voice else R.string.add_bar_voice)
    Box(
        Modifier
            // Compact's 40 dp mic reaches 4 dp to its side for Android's 48 to touch: past the bar's 2 dp gap (M14a).
            .padding(start = ((MINIMUM_TOUCH - bar.micSize) / 2 - BAR_SPACING).coerceAtLeast(0.dp))
            .size(bar.micSize)
            .clip(bar.micShape)
            .then(if (bar.micFilled) Modifier.background(fill, bar.micShape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(
            if (isRecording) "mic.fill" else "mic",
            17f,
            if (bar.micFilled) {
                glyph
            } else if (isRecording) {
                red
            } else {
                colors.textSecondary
            },
            Modifier.graphicsLayer {
                scaleX = pulse.value
                scaleY = pulse.value
            },
            scales = false,
        )
    }
}

/**
 * Ends editing once the keyboard that came up for the focused field goes away, as iOS ends editing with its keyboard.
 * Android's Back and the keyboard's own hide key close the keyboard but leave the field focused, which kept the Quick
 * Add chips (shown while the bar isn't focused) away for the rest of the visit. Focus with no keyboard (a hardware
 * one, or before it has come up) stays.
 */
@Composable
private fun EndEditingWithTheKeyboard(focused: Boolean) {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val keyboardUp by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val focusManager = LocalFocusManager.current
    var keyboardSeen by remember { mutableStateOf(false) }
    LaunchedEffect(focused, keyboardUp) {
        when {
            !focused -> keyboardSeen = false
            keyboardUp -> keyboardSeen = true
            keyboardSeen -> {
                keyboardSeen = false
                focusManager.clearFocus()
            }
        }
    }
}

/** The add bar's gap between its parts. */
private val BAR_SPACING = 2.dp

/** Android's minimum touch target (iOS's is 44 pt): docs/ACCESSIBILITY.md. */
private val MINIMUM_TOUCH = 48.dp
