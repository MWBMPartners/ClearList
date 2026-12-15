package com.mwbm.clearlist.feature.listdetail

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.platform.MicrophoneAccess

/**
 * "Tip: Tap [mic] to add multiple items at once" under the add bar (iOS ViewsListDetailView.swift:1546-1557): 12 pt in
 * the tertiary text colour, centred, the mic in the line in system orange, as iOS draws that `Image` in its `Text`
 * (measured on the simulator: #FF8D28 light, #FF9230 dark), fading as it comes and goes. [visible] the first five times
 * a list with items opens, while the bar isn't focused, until the mic is first used.
 */
@Composable
internal fun MicTip(visible: Boolean) {
    AnimatedVisibility(
        visible,
        enter = fadeIn(tween(TIP_FADE_MILLIS, easing = ClearlistEasing.EaseInOut)),
        exit = fadeOut(tween(TIP_FADE_MILLIS, easing = ClearlistEasing.EaseInOut)),
    ) {
        val colors = ClearlistTheme.colors
        val words = stringResource(R.string.mic_tip, MIC)
        val before = words.substringBefore(MIC)
        val after = words.substringAfter(MIC)
        val symbol = stringResource(R.string.mic_tip_symbol)
        val text =
            buildAnnotatedString {
                append(before)
                appendInlineContent(MIC, symbol)
                append(after)
            }
        val mic =
            mapOf(
                MIC to
                    InlineTextContent(Placeholder(1.0.em, 1.05.em, PlaceholderVerticalAlign.TextCenter)) {
                        Symbol("mic", 12f, ClearlistTheme.tokens.system.orange)
                    },
            )
        BasicText(
            text,
            // One stop with its mic: a text with an icon in its line isn't a leaf, so Compose leaves it out of
            // TalkBack's order, and TalkBack found it anyway, out of place (between a row and its checkbox).
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp).semantics(mergeDescendants = true) {},
            style = appText(12f, colors.textTertiary).copy(textAlign = TextAlign.Center),
            inlineContent = mic,
        )
    }
}

/**
 * "Added 3 items" just above the add bar for 2 s after dictated items are added (iOS ViewsListDetailView.swift:
 * 1209-1222): a green `checkmark.circle.fill` and the count, 14 pt medium, at the leading edge.
 */
@Composable
internal fun VoiceAddedBanner(count: Int) {
    val tokens = ClearlistTheme.tokens
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("checkmark.circle.fill", 15f, tokens.system.green)
        BasicText(pluralStringResource(R.plurals.voice_added, count, count), style = appText(14f, tokens.colors.text, FontWeight.Medium))
    }
}

/**
 * "Microphone Access Required" (iOS ViewsListDetailView.swift:665-676), when the microphone is refused: Open Settings
 * opens the app's page in Android's settings, where it can be allowed; Cancel.
 */
@Composable
internal fun MicAccessAlert(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mic_access_title)) },
        text = { Text(stringResource(R.string.mic_access_message)) },
        confirmButton = {
            TextButton({
                onDismiss()
                context.startActivity(MicrophoneAccess.settingsIntent(context))
            }) { Text(stringResource(R.string.mic_access_open_settings)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Where the mic sits in the tip's words. */
private const val MIC = "￼"

/** The tip's `.transition(.opacity)` under the bar's 0.2 s easeInOut. */
private const val TIP_FADE_MILLIS = 200
