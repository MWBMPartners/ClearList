package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.PaymentLinksRepository
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.PaymentLinks
import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

// Settings ▸ Payments (holiday plan M8, docs/plans/designs/M8-balances.md §9.8, §5.1): the user's own Monzo, PayPal and Revolut
// handles, so the people they share lists with can pay them back. Saved on submit and on leaving the field; clearing a field sends
// null. ClearList never handles the money. iOS: ViewsPaymentLinksSection.swift.

@Immutable
internal data class PaymentLinksState(
    val texts: Map<PaymentProvider, String> = emptyMap(),
    /** The rule a provider's handle broke, shown under its field. */
    val errors: Map<PaymentProvider, String> = emptyMap(),
    val failed: Boolean = false,
    val unavailable: Boolean = false,
)

/** The section's view model over [PaymentLinksRepository] (iOS `PaymentLinksSection`'s `@State`). */
@HiltViewModel
internal class PaymentLinksViewModel
    @Inject
    constructor(
        private val links: PaymentLinksRepository,
    ) : ViewModel() {
        private val mutable = MutableStateFlow(PaymentLinksState())
        val state: StateFlow<PaymentLinksState> = mutable.asStateFlow()

        /** The section appeared: your handles are read, and fill the fields that haven't been typed in. */
        fun load() {
            viewModelScope.launch {
                links.loadMine()
                mutable.update { current ->
                    val texts = current.texts.toMutableMap()
                    for (provider in PaymentProvider.entries) {
                        if (texts[provider] ==
                            null
                        ) {
                            texts[provider] = links.mine.value[provider].orEmpty()
                        }
                    }
                    current.copy(
                        texts = texts,
                        unavailable =
                            links.mineState.value == PaymentLinksRepository.MineState.Unavailable || links.isAvailable.value == false,
                    )
                }
            }
        }

        fun edit(
            provider: PaymentProvider,
            text: String,
        ) {
            mutable.update { it.copy(texts = it.texts + (provider to text), errors = it.errors - provider) }
        }

        /** The field was submitted or left: normalised, then saved when it changed (iOS `commit`, :86-103). */
        fun commit(provider: PaymentProvider) {
            val typed = mutable.value.texts[provider].orEmpty()
            val stored = links.mine.value[provider].orEmpty()
            when (val normalised = PaymentLinks.normalise(provider, typed)) {
                PaymentLinks.Normalised.Invalid -> {
                    mutable.update { it.copy(errors = it.errors + (provider to provider.rule())) }
                    return
                }
                PaymentLinks.Normalised.Cleared ->
                    if (stored.isEmpty()) {
                        mutable.update { it.copy(texts = it.texts + (provider to "")) }
                        return
                    }
                is PaymentLinks.Normalised.Handle -> {
                    mutable.update { it.copy(texts = it.texts + (provider to normalised.handle)) }
                    if (normalised.handle == stored) return
                }
            }
            viewModelScope.launch {
                when (links.set(provider, typed)) {
                    PaymentLinksRepository.SaveResult.Saved ->
                        mutable.update { it.copy(failed = false, texts = it.texts + (provider to links.mine.value[provider].orEmpty())) }
                    PaymentLinksRepository.SaveResult.Invalid ->
                        mutable.update {
                            it.copy(
                                errors = it.errors + (provider to provider.rule()),
                            )
                        }
                    PaymentLinksRepository.SaveResult.Failed -> mutable.update { it.copy(failed = true) }
                    PaymentLinksRepository.SaveResult.Unavailable -> mutable.update { it.copy(failed = false) }
                }
            }
        }
    }

/** The handle rule's words ([R.string.settings_payments_monzo_rule] and its two kin): the same strings the section shows. */
private fun PaymentProvider.rule(): String =
    when (this) {
        PaymentProvider.MONZO -> "Use 2 to 40 letters, numbers or hyphens."
        PaymentProvider.PAYPAL -> "Use up to 20 letters or numbers."
        PaymentProvider.REVOLUT -> "Use 3 to 32 letters or numbers."
    }

/**
 * Settings ▸ Payments for a signed-in user: the section made over its own view model, null when [shown] is false (signed out;
 * iOS `if supabase.isAuthenticated { PaymentLinksSection() }`).
 */
@Composable
internal fun rememberPaymentLinksSection(shown: Boolean): FormSection? {
    if (!shown) return null
    val viewModel = hiltViewModel<PaymentLinksViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }
    return paymentLinksSection(state, viewModel::edit, viewModel::commit)
}

/** The section over [state]. */
@Composable
internal fun paymentLinksSection(
    state: PaymentLinksState,
    onEdit: (PaymentProvider, String) -> Unit,
    onCommit: (PaymentProvider) -> Unit,
): FormSection {
    val colors = ClearlistTheme.colors
    val rows = mutableListOf<@Composable (RowPosition) -> Unit>()
    for (provider in PaymentProvider.entries) {
        rows += { position -> PaymentRow(provider, state, onEdit, onCommit, position) }
    }
    if (state.unavailable) {
        val text = stringResource(R.string.settings_payments_unavailable)
        rows +=
            { position ->
                FormRow(position, Modifier.testTag("payments-unavailable")) {
                    BasicText(text, style = AppFont.app(AppTextStyle.FOOTNOTE).copy(color = colors.textSecondary))
                }
            }
    } else if (state.failed) {
        val text = stringResource(R.string.settings_payments_save_failed)
        rows +=
            { position ->
                FormRow(position, Modifier.testTag("payments-save-failed")) {
                    BasicText(text, style = AppFont.app(AppTextStyle.FOOTNOTE).copy(color = WarningText.color()))
                }
            }
    }
    return FormSection(
        stringResource(R.string.settings_payments),
        rows,
        headerSymbol = "creditcard",
        footer = stringResource(R.string.settings_payments_footer),
    )
}

@Composable
private fun PaymentRow(
    provider: PaymentProvider,
    state: PaymentLinksState,
    onEdit: (PaymentProvider, String) -> Unit,
    onCommit: (PaymentProvider) -> Unit,
    position: RowPosition,
) {
    val colors = ClearlistTheme.colors
    val error = state.errors[provider]
    var focused by remember { mutableStateOf(false) }
    val prompt = stringResource(R.string.settings_payments_username)
    val text = state.texts[provider].orEmpty()
    val enabled = !state.unavailable
    FormRow(position) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(provider.displayName, style = formBody(colors.text))
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(provider.domain + "/", style = formBody(formSecondaryText()))
                val style = formBody(colors.text)
                BasicTextField(
                    text,
                    { onEdit(provider, it) },
                    Modifier
                        .weight(1f)
                        .testTag("payments-${provider.raw}")
                        .onFocusChanged { change ->
                            // Saved on leaving the field (iOS `onChange(of: focus)`).
                            if (focused && !change.isFocused) onCommit(provider)
                            focused = change.isFocused
                        }.semantics {
                            contentDescription = provider.displayName
                            // The rule it broke, read with the field (§9.9).
                            if (error != null) stateDescription = error
                        },
                    enabled = enabled,
                    textStyle = style,
                    singleLine = true,
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            keyboardType = KeyboardType.Ascii,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                    keyboardActions = KeyboardActions(onDone = { onCommit(provider) }),
                    decorationBox = { inner ->
                        if (text.isEmpty()) {
                            BasicText(
                                prompt,
                                Modifier.fillMaxWidth(),
                                style = style.copy(color = ClearlistTheme.tokens.system.placeholder),
                            )
                        }
                        inner()
                    },
                )
            }
            if (error != null) {
                BasicText(
                    error,
                    Modifier.testTag("payments-error-${provider.raw}"),
                    style = AppFont.app(AppTextStyle.FOOTNOTE).copy(color = WarningText.color()),
                )
            }
        }
    }
}
