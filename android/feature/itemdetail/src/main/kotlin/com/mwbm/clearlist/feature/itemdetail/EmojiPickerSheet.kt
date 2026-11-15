package com.mwbm.clearlist.feature.itemdetail

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.emoji2.emojipicker.EmojiPickerView
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import kotlinx.coroutines.launch

/**
 * "Emoji" (iOS `EmojiPickerSheet`, ViewsComponentsEmojiPicker.swift): the chosen emoji in a 96 tile (or a smiling
 * face), what the choice does, "Remove Emoji" when there is one, and every emoji to pick from. iOS opens the system
 * emoji keyboard on a hidden field; Android has no way to ask for the emoji keyboard, so the Jetpack emoji picker
 * sits where the keyboard would (inventory §2.7). A pick, or Remove Emoji, closes the sheet.
 */
@Composable
internal fun EmojiPickerSheet(
    selected: String,
    onPick: (String) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val labels = systemLabels()
    // iOS asks for the medium detent, but the keyboard raises the sheet to the top: it's drawn there.
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = true, containerColor = sheetColor(SheetDetent.Large, tokens.darkMode)) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.emoji_title),
                EMOJI_BAR_HEIGHT,
                EMOJI_BAR_CENTRE,
                leading = {
                    SheetButton(
                        stringResource(R.string.item_cancel),
                        appText(17f, labels.primary, FontWeight.Normal),
                        onClick = close,
                    )
                },
            )
            Column(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier
                        .size(96.dp)
                        .background(tokens.colors.field, RoundedCornerShape(24.dp))
                        .clearAndSetSemantics {},
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected.isEmpty()) {
                        Symbol("face.smiling", 40f, tokens.colors.textTertiary)
                    } else {
                        BasicText(selected, style = appText(60f, tokens.colors.text))
                    }
                }
                BasicText(
                    stringResource(R.string.emoji_message),
                    Modifier.padding(horizontal = 32.dp),
                    style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = labels.secondary, textAlign = TextAlign.Center),
                )
                if (selected.isNotEmpty()) {
                    BasicText(
                        stringResource(R.string.emoji_remove),
                        Modifier
                            .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                onRemove()
                                close()
                            }.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = AppFont.app(AppTextStyle.SUBHEADLINE, FontWeight.SemiBold).copy(color = tokens.system.red),
                    )
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                LocalEmojiPicker.current.Show(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = PICKER_HEIGHT)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                        .background(if (tokens.darkMode) KEYBOARD_DARK else KEYBOARD_LIGHT)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) { emoji ->
                    onPick(emoji)
                    close()
                }
            }
        }
    }
}

/** What the person picks emoji from: the Jetpack picker in the app; tests put a stand-in of their own. */
internal fun interface EmojiPicker {
    @Composable
    fun Show(
        modifier: Modifier,
        onPick: (String) -> Unit,
    )
}

/**
 * `androidx.emoji2`'s [EmojiPickerView] (categories, recently used, skin tones), in the iOS emoji keyboard's greys
 * whatever the window's theme ([R.style.ClearlistEmojiPicker]). It has no search, as the iOS keyboard has.
 */
internal val SystemEmojiPicker: EmojiPicker =
    EmojiPicker { modifier, onPick ->
        val dark = ClearlistTheme.tokens.darkMode
        val pick by rememberUpdatedState(onPick)
        key(dark) {
            AndroidView(
                factory = { context ->
                    EmojiPickerView(themed(context, dark)).apply { setOnEmojiPickedListener { pick(it.emoji) } }
                },
                modifier = modifier,
            )
        }
    }

private fun themed(
    context: Context,
    dark: Boolean,
): Context = ContextThemeWrapper(context, if (dark) R.style.ClearlistEmojiPicker_Dark else R.style.ClearlistEmojiPicker)

internal val LocalEmojiPicker: ProvidableCompositionLocal<EmojiPicker> = staticCompositionLocalOf { SystemEmojiPicker }

/** The iOS 26 emoji keyboard's background (docs/ios-reference/components/emoji-native-*.png). */
private val KEYBOARD_LIGHT = Color(0xFFE2E4E7)
private val KEYBOARD_DARK = Color(0xFF1B1B1D)

/** iOS 26's bar at the large detent: content 70 below the sheet's top, the title and Cancel 38 down (emoji-*.png). */
private val EMOJI_BAR_HEIGHT = 70.dp
private val EMOJI_BAR_CENTRE = 38.dp

/** About the height of the iOS emoji keyboard without its bottom row. */
private val PICKER_HEIGHT = 340.dp
