package com.mwbm.clearlist.feature.sharing

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.DisplayNamePrompter
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.network.DisplayNames
import kotlinx.coroutines.launch

/**
 * Shows [prompter]'s prompt whenever it asks (iOS `displayNamePrompt(before:)`): wherever an action can wait for a
 * name, the app for joins and the share sheet for sharing.
 */
@Composable
public fun DisplayNamePromptHost(prompter: DisplayNamePrompter) {
    val prompt by prompter.prompt.collectAsStateWithLifecycle()
    prompt?.let { shown ->
        key(shown.id) {
            DisplayNamePromptSheet(shown, onEdited = prompter::edited, onSave = prompter::save, onDismissed = prompter::dismissed)
        }
    }
}

/**
 * "What should others call you?" (iOS `DisplayNamePromptSheet`, ViewsComponentsDisplayNamePrompt.swift:93-172): a
 * medium sheet with Cancel and Save on glass, the title (22 bold rounded, a heading), the explanation and "Your name"
 * on the field colour, capped at the server's 60 characters as it's typed, with a refusal in red beneath. Save is off
 * while the name is blank and gives way to a spinner while saving, when Cancel and dismissing are off too. Saved or
 * cancelled, the sheet slides away and [onDismissed] lets the waiting action run.
 */
@Composable
internal fun DisplayNamePromptSheet(
    prompt: DisplayNamePrompter.Prompt,
    onEdited: () -> Unit,
    onSave: (String) -> Unit,
    onDismissed: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium), dismissible = !prompt.isSaving)
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismissed)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismissed()
        }
    }
    LaunchedEffect(prompt.isSaved) { if (prompt.isSaved) close() }
    var name by rememberSaveable { mutableStateOf(prompt.prefill) }
    val save = { if (name.isNotBlank()) onSave(name) }
    val background = if (tokens.darkMode) MEDIUM_SHEET_DARK else MEDIUM_SHEET_LIGHT

    LocalSheetWindow.current.Show(sheet, { dismissed() }, showsGrabber = false, containerColor = background) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                title = "",
                height = BAR_HEIGHT,
                centre = BAR_CENTRE,
                leading = {
                    SheetButton(
                        stringResource(R.string.name_prompt_cancel),
                        appText(17f, colors.text, FontWeight.Normal),
                        enabled = !prompt.isSaving,
                        onClick = close,
                    )
                },
                trailing = {
                    if (prompt.isSaving) {
                        Box(Modifier.height(44.dp).padding(horizontal = 15.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = colors.textSecondary, strokeWidth = 2.dp)
                        }
                    } else {
                        SheetButton(
                            stringResource(R.string.name_prompt_save),
                            appText(17f, colors.text, FontWeight.SemiBold),
                            enabled = name.isNotBlank(),
                            onClick = save,
                        )
                    }
                },
            )
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                BasicText(
                    stringResource(R.string.name_prompt_title),
                    Modifier.semantics { heading() },
                    style = appText(22f, colors.text, FontWeight.Bold, FontDesign.ROUNDED),
                )
                BasicText(stringResource(R.string.name_prompt_message), style = appText(15f, colors.textSecondary))
                NameField(name, onChange = { new ->
                    // The server takes 1–60 characters; longer can't be saved.
                    name = ServerBounds.text(new, DisplayNames.MAX_LENGTH)
                    onEdited()
                }, onDone = save)
                prompt.error?.let { BasicText(it, style = appText(13f, WarningText.color())) }
            }
        }
    }
}

/** "Your name" on the field colour, 14 by 12 in, words capitalised, a person's name to autofill, Done saves. */
@Composable
private fun NameField(
    name: String,
    onChange: (String) -> Unit,
    onDone: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(tokens.metrics.controlRadius)
    BasicTextField(
        name,
        onChange,
        Modifier
            .fillMaxWidth()
            .background(colors.field, shape)
            .semantics { contentType = ContentType.PersonFullName }
            .testTag(NAME_FIELD_TAG),
        textStyle = appText(17f, colors.text),
        singleLine = true,
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        decorationBox = { field ->
            Box(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (name.isEmpty()) {
                    BasicText(stringResource(R.string.name_prompt_field), style = appText(17f, tokens.system.placeholder), maxLines = 1)
                }
                field()
            }
        },
    )
}

/** The field, for tests (iOS gives it no identifier). */
internal const val NAME_FIELD_TAG: String = "display-name-field"

/** iOS 26's bar at the medium detent: content 66 below the sheet's top, the buttons 37 down (name-*.png). */
private val BAR_HEIGHT = 66.dp
private val BAR_CENTRE = 37.dp

/** iOS 26's glass sheet at the medium detent over a dimmed screen (as Item Details measures it). */
private val MEDIUM_SHEET_LIGHT =
    androidx.compose.ui.graphics
        .Color(0xFFECECEC)
private val MEDIUM_SHEET_DARK =
    androidx.compose.ui.graphics
        .Color(0xFF1E1E1E)
