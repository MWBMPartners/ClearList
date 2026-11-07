package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

// iOS alerts with a text field (`.alert(_:isPresented:) { TextField … }`), drawn as Material alert dialogs in the
// style's colours, as Home's prompts are (`:feature:home` HomeDialogs.kt).

/** The tag on a prompt's surface. */
public const val PROMPT_TAG: String = "prompt"

/**
 * Where prompts are shown: a dialog window in the app. Tests draw them in place instead ([InPlacePrompts]), as
 * Robolectric never lets a text field in a dialog window settle.
 */
public fun interface PromptWindow {
    @Composable
    public fun Show(
        onDismiss: () -> Unit,
        content: @Composable () -> Unit,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
public val DialogPromptWindow: PromptWindow =
    PromptWindow { onDismiss, content -> BasicAlertDialog(onDismissRequest = onDismiss) { content() } }

/** A prompt drawn where it's composed, for tests. */
public val InPlacePrompts: PromptWindow = PromptWindow { _, content -> content() }

public val LocalPromptWindow: ProvidableCompositionLocal<PromptWindow> = staticCompositionLocalOf { DialogPromptWindow }

/**
 * A Material alert: [title], then [body], then [buttons] at the trailing edge (they wrap when they don't fit), on the
 * dialog surface with its 28 dp corners.
 */
@Composable
public fun Prompt(
    title: String,
    onDismiss: () -> Unit,
    buttons: @Composable () -> Unit,
    body: @Composable () -> Unit,
) {
    LocalPromptWindow.current.Show(onDismiss) {
        Surface(
            Modifier.widthIn(min = 280.dp, max = 560.dp).testTag(PROMPT_TAG).semantics { paneTitle = title },
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(24.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = ClearlistTheme.colors.text)
                Column(Modifier.padding(top = 16.dp, bottom = 24.dp)) { body() }
                FlowRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { buttons() }
            }
        }
    }
}

/** A prompt's message, in the secondary text colour. */
@Composable
public fun PromptMessage(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = ClearlistTheme.colors.textSecondary)
}

/** A prompt's button in the accent (or [color]); [bold] for the one iOS draws bold (its cancel or preferred action). */
@Composable
public fun PromptButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color? = null,
    bold: Boolean = false,
) {
    TextButton(onClick = onClick, modifier = modifier, enabled = enabled) {
        Text(
            text,
            color = (color ?: ClearlistTheme.colors.accent).let { if (enabled) it else it.copy(alpha = 0.38f) },
            fontWeight = if (bold) FontWeight.SemiBold else null,
        )
    }
}

/** A prompt's one-line text field with [placeholder], sentences capitalised as a SwiftUI `TextField`; Done runs [onDone]. */
@Composable
public fun PromptTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        placeholder = { Text(placeholder) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier.fillMaxWidth(),
    )
}
