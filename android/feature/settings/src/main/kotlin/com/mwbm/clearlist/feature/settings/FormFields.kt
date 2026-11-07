package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.formBody

/**
 * SwiftUI's `TextField(prompt, text:)` in a Form row: the style's body text, and [prompt] in the placeholder grey until
 * something is typed. [textAlign] `End` is iOS's `.multilineTextAlignment(.trailing)`. TalkBack names the field
 * [label] (iOS reads the prompt). The keyboard's action closes it, as the Form's keyboard Done button does on iOS.
 */
@Composable
internal fun FormTextField(
    value: String,
    onValueChange: (String) -> Unit,
    prompt: String,
    modifier: Modifier = Modifier,
    label: String = prompt,
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences,
    textAlign: TextAlign = TextAlign.Start,
) {
    val tokens = ClearlistTheme.tokens
    val style = formBody(tokens.colors.text).copy(textAlign = textAlign)
    Box(modifier, contentAlignment = if (textAlign == TextAlign.End) Alignment.CenterEnd else Alignment.CenterStart) {
        if (value.isEmpty()) BasicText(prompt, Modifier.fillMaxWidth(), style = style.copy(color = tokens.system.placeholder), maxLines = 1)
        BasicTextField(
            value,
            onValueChange,
            Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = style,
            singleLine = true,
            cursorBrush = SolidColor(tokens.colors.accent),
            keyboardOptions = KeyboardOptions(capitalization = capitalization, keyboardType = keyboardType, imeAction = ImeAction.Done),
        )
    }
}
