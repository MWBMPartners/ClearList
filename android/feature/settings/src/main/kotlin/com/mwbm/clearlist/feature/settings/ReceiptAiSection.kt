package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.ScanBalanceText
import java.util.Locale

// Settings ▸ Receipt AI (ViewsSettingsView.swift:586-673).

/** The month's AI scans (iOS `receipt-scans`, inventory §6). */
public const val RECEIPT_SCANS_TAG: String = "receipt-scans"

/** Forget AI Scan Choice, for tests (new on Android and iOS; OWNER REVIEW). */
public const val FORGET_AI_CHOICE_TAG: String = "forget-ai-choice"

/** The personal key's field, for tests (iOS gives it no identifier). */
internal const val ANTHROPIC_KEY_TAG: String = "anthropic-key"

/**
 * Receipt AI: the account's AI scans this month, once the server has reported them (signed in only), then the
 * personal Anthropic key: its title with the green "Active" while receipts can be read with AI, the masked field with
 * its clear button, and Save Key ("Saved" with a green tick for two seconds after). The footer in Android's words.
 */
@Composable
internal fun receiptAiSection(
    state: SettingsState,
    actions: SettingsActions,
): FormSection {
    val rows = state.receiptAi
    val locale = LocalLocale.current.platformLocale
    val active = state.isReceiptAiActive
    return FormSection(
        stringResource(R.string.settings_receipt_ai),
        listOfNotNull(
            rows.balance?.let { balance -> { position: RowPosition -> ScansRow(position, balance, locale) } },
            { position: RowPosition -> KeyRow(position, rows, active, actions) },
            // OWNER REVIEW: withdraws "Continue" on the AI scan notice; shown only while that choice is remembered.
            rows.aiChoiceRemembered.takeIf { it }?.let {
                { position: RowPosition ->
                    ActionRow(
                        position,
                        stringResource(R.string.settings_forget_ai_choice),
                        actions.forgetAiChoice,
                        symbol = "sparkles",
                        modifier = Modifier.testTag(FORGET_AI_CHOICE_TAG),
                    )
                }
            },
        ),
        footer = stringResource(R.string.settings_receipt_ai_footer, ScanBalance.DEFAULT_PER_MONTH),
    )
}

/**
 * iOS `LabeledContent { Text(resets) } label: { Label("AI Scans", systemImage: "sparkles"); Text(summary) }`: the
 * sparkles beside "AI Scans" over "3 of 4 left this month", and "Resets 1 Nov" (the UTC date) at the trailing edge.
 */
@Composable
private fun ScansRow(
    position: RowPosition,
    balance: ScanBalance,
    locale: Locale,
) {
    val text = ClearlistTheme.colors.text
    FormRow(position, Modifier.testTag(RECEIPT_SCANS_TAG).semantics(mergeDescendants = true) {}, vertical = SCANS_ROW_PADDING) {
        Box(Modifier.width(FormMetrics.LabelIconWidth), contentAlignment = Alignment.CenterStart) { Symbol("sparkles", 20f, text) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(stringResource(R.string.settings_ai_scans), style = formBody(text))
            BasicText(ScanBalanceText.summary(balance), style = formBody(text))
        }
        Spacer(Modifier.width(8.dp))
        BasicText(ScanBalanceText.resets(balance, locale = locale), style = formBody(text), maxLines = 1)
    }
}

/** The key's block (:587-641): title and "Active", the field, and Save Key at the trailing edge. */
@Composable
private fun KeyRow(
    position: RowPosition,
    rows: ReceiptAiRows,
    active: Boolean,
    actions: SettingsActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val title = stringResource(R.string.settings_anthropic_key)
    FormRow(position, vertical = KEY_ROW_PADDING) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Symbol("sparkles", 14f, tokens.brand)
                BasicText(title, Modifier.weight(1f), style = appText(15f, colors.text))
                if (active) {
                    // A green tick beside the word (iOS): white on green didn't pass contrast.
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Symbol("checkmark.circle.fill", 12f, tokens.system.green)
                        BasicText(
                            stringResource(R.string.settings_key_active),
                            style = appText(12f, formSecondaryText(), FontWeight.SemiBold),
                        )
                    }
                }
            }
            KeyField(rows, title, actions)
            Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                val label = stringResource(if (rows.keySaved) R.string.settings_key_saved else R.string.settings_save_key)
                val color = if (rows.keySaved) formSecondaryText() else tokens.brand
                Row(
                    Modifier.clickable(enabled = rows.canSaveKey, role = Role.Button, onClick = actions.saveKey),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Saved: a green tick beside the word, as iOS (green text didn't pass contrast).
                    if (rows.keySaved) Symbol("checkmark.circle.fill", 14f, tokens.system.green)
                    BasicText(
                        label,
                        // Off, it dims as iOS dims a disabled button (settings-2's "Save Key").
                        style = appText(14f, if (rows.canSaveKey) color else color.copy(alpha = 0.5f), FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

/**
 * iOS `SecureField("sk-ant-api03-…")` in monospaced 14 on the style's field colour, rounded 10: every character a dot,
 * no autocorrection or capitals, Android's password keyboard; the clear button empties it and removes the saved key.
 */
@Composable
private fun KeyField(
    rows: ReceiptAiRows,
    title: String,
    actions: SettingsActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val mono = appText(14f, colors.text, design = FontDesign.MONOSPACED)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = FIELD_HEIGHT)
            .background(colors.field, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (rows.keyDraft.isEmpty()) {
                BasicText(
                    stringResource(R.string.settings_key_placeholder),
                    style = mono.copy(color = tokens.system.placeholder),
                )
            }
            BasicTextField(
                rows.keyDraft,
                actions.editKey,
                Modifier
                    .fillMaxWidth()
                    .testTag(ANTHROPIC_KEY_TAG)
                    .semantics {
                        contentDescription = title
                        password()
                    },
                textStyle = mono,
                singleLine = true,
                cursorBrush = SolidColor(colors.accent),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions =
                    KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                // Done saves the key as Save Key does, never an empty field, and closes the keyboard (iOS's Return,
                // ViewsSettingsView.swift:658-659).
                keyboardActions =
                    KeyboardActions(onDone = {
                        if (rows.canSaveKey) actions.saveKey()
                        defaultKeyboardAction(ImeAction.Done)
                    }),
            )
        }
        if (rows.canClearKey) {
            val clear = stringResource(R.string.settings_clear_key)
            Box(
                Modifier
                    .padding(start = 4.dp)
                    .size(CLEAR_SIZE)
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = actions.clearKey)
                    .semantics { contentDescription = clear },
                contentAlignment = Alignment.Center,
            ) { Symbol("xmark.circle.fill", 17f, formSecondaryText()) }
        }
    }
}

// Measured on settings-receiptai-native-light: the scans row 72.5 tall, the key's block 134.5 (its field 37).
private val SCANS_ROW_PADDING = 13.dp
private val KEY_ROW_PADDING = 19.dp
private val FIELD_HEIGHT = 37.dp
private val CLEAR_SIZE = 30.dp
