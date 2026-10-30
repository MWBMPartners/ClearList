package com.mwbm.clearlist.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AccountDeletion
import com.mwbm.clearlist.core.data.AppleAccountDeletion
import com.mwbm.clearlist.core.data.DeletionMethod
import com.mwbm.clearlist.core.data.DeletionOutcome
import com.mwbm.clearlist.core.data.GoogleCredentialResult
import com.mwbm.clearlist.core.data.GoogleDeletionRequest
import com.mwbm.clearlist.core.data.GoogleDeletionStart
import com.mwbm.clearlist.core.data.SignInFlow
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.feature.auth.GoogleProviderButton
import com.mwbm.clearlist.feature.auth.LocalSignInLaunchers
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Delete Account's Continue with Google (Android's `confirm-account-deletion-apple`). */
public const val CONFIRM_DELETION_GOOGLE_TAG: String = "confirm-account-deletion-google"

/**
 * What Delete Account shows (iOS `DeleteAccountView`'s state, ViewsDeleteAccountView.swift:7-10): how this account
 * confirms, whether a deletion is pending, a request under way, the last error, and whether it has gone.
 */
@Immutable
public data class DeleteAccountState(
    val method: DeletionMethod = DeletionMethod.Google,
    /** A deletion the server hasn't confirmed: Retry Account Deletion in the button's place. */
    val pending: Boolean = false,
    /** "Deleting account…" in the button's place; Cancel and swiping down are off (iOS `interactiveDismissDisabled`). */
    val isDeleting: Boolean = false,
    val errorMessage: String? = null,
    /** Deleted: the sheet closes (iOS `dismiss()`); the app has signed out and rebuilds for nobody. */
    val finished: Boolean = false,
)

/** What the sheet's buttons do. */
@Immutable
public class DeleteAccountActions(
    public val continueWithGoogle: () -> Unit = {},
    public val retry: () -> Unit = {},
    /** The stopgap's support page (AppleAccountDeletion.NotYet). */
    public val openSupport: (String) -> Unit = {},
)

/**
 * Delete Account's view model, one per showing of the sheet: the deletion runs on the app's scope ([AccountDeletion]),
 * so it finishes even if the sheet goes; this only waits for its outcome while the sheet shows. Every step is for the
 * account the sheet opened for (iOS `lease`).
 */
@HiltViewModel
public class DeleteAccountViewModel
    @Inject
    constructor(
        private val deletion: AccountDeletion,
    ) : ViewModel() {
        private val lease = deletion.lease
        private val mutableState = MutableStateFlow(DeleteAccountState(method = deletion.method, pending = deletion.pending.value))
        public val state: StateFlow<DeleteAccountState> = mutableState.asStateFlow()

        init {
            viewModelScope.launch { deletion.pending.collect { pending -> mutableState.update { it.copy(pending = pending) } } }
        }

        /**
         * Continue with Google: the Credential Manager request for a fresh nonce, or null with why it can't be asked
         * shown (this build has no Google client); nothing while a request is under way.
         */
        public suspend fun beginGoogle(): GoogleDeletionRequest? {
            if (state.value.isDeleting) return null
            return when (val start = deletion.googleRequest(lease)) {
                is GoogleDeletionStart.Ask -> start.request
                is GoogleDeletionStart.Failed -> {
                    mutableState.update { it.copy(errorMessage = start.message) }
                    null
                }
                GoogleDeletionStart.Stopped -> null
            }
        }

        /**
         * Google's answer (iOS `complete(_:)`): closing Google's sheet says nothing, as iOS ignores a cancelled
         * authorisation; a token is sent at once; anything else is shown as it's worded.
         */
        public fun finishGoogle(
            request: GoogleDeletionRequest,
            result: GoogleCredentialResult,
        ) {
            when (result) {
                GoogleCredentialResult.Cancelled -> Unit
                GoogleCredentialResult.NoAccount -> mutableState.update { it.copy(errorMessage = SignInFlow.NO_GOOGLE_ACCOUNT) }
                is GoogleCredentialResult.Failed -> mutableState.update { it.copy(errorMessage = result.message) }
                is GoogleCredentialResult.Credential ->
                    if (result.idToken.isBlank()) {
                        // iOS throws `SupabaseError.encodingFailed` for credentials without a token.
                        mutableState.update { it.copy(errorMessage = SupabaseError.EncodingFailed().message) }
                    } else {
                        await(deletion.deleteWithGoogle(lease, request, result.idToken))
                    }
            }
        }

        /** Retry Account Deletion: the stored request again. */
        public fun retry() {
            if (state.value.isDeleting) return
            await(deletion.retry(lease))
        }

        private fun await(request: Deferred<DeletionOutcome>) {
            mutableState.update { it.copy(isDeleting = true, errorMessage = null) }
            viewModelScope.launch {
                val outcome = request.await()
                mutableState.update {
                    when (outcome) {
                        DeletionOutcome.Deleted -> it.copy(isDeleting = false, finished = true)
                        is DeletionOutcome.Failed -> it.copy(isDeleting = false, errorMessage = outcome.message)
                        DeletionOutcome.Stopped -> it.copy(isDeleting = false)
                    }
                }
            }
        }
    }

/** Delete Account over Settings, on its own view model; Google's sheet from [LocalSignInLaunchers], the browser for support. */
@Composable
internal fun DeleteAccountRoute(onDismiss: () -> Unit) {
    val viewModel = pageViewModel<DeleteAccountViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val launchers = LocalSignInLaunchers.current
    val scope = rememberCoroutineScope()
    val actions =
        remember(viewModel, context, launchers) {
            DeleteAccountActions(
                continueWithGoogle = {
                    scope.launch {
                        val request = viewModel.beginGoogle() ?: return@launch
                        viewModel.finishGoogle(request, launchers.google(context, request.request))
                    }
                },
                retry = viewModel::retry,
                openSupport = context::openLink,
            )
        }
    DeleteAccountSheet(state, actions, onDismiss)
}

/**
 * Delete Account (iOS `DeleteAccountView`, ViewsDeleteAccountView.swift), a large sheet over Settings: Cancel (off while
 * deleting), "Delete Account" as a large title, then, centred in what's left (scrolling when it's taller), the red
 * `person.crop.circle.badge.minus`, how the account confirms, what deletion removes, and then "Deleting account…" while
 * a request is under way, Retry Account Deletion and its note while one is pending, or the way to confirm: Continue
 * with Google, or for an Apple account the stopgap's note and support page (AppleAccountDeletion). Errors in red below.
 * Not dismissible while deleting. Closes itself once the account has been deleted.
 */
@Composable
internal fun DeleteAccountSheet(
    state: DeleteAccountState,
    actions: DeleteAccountActions,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberClearlistSheetState(listOf(SheetDetent.Large), dismissible = !state.isDeleting)
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheetState.hide()
            dismissed()
        }
    }
    LaunchedEffect(state.finished) { if (state.finished) close() }
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.delete_account_title)
    ClearlistBottomSheet(onDismissRequest = { dismissed() }, state = sheetState, containerColor = systemSheetBackground()) {
        Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            SheetBar(
                "",
                leading = { SheetButton(stringResource(R.string.settings_cancel), enabled = !state.isDeleting, onClick = close) },
            )
            BasicText(
                title,
                Modifier.padding(start = 16.dp, end = 16.dp, top = LARGE_TITLE_TOP).semantics { heading() },
                style = appText(34f, colors.text, FontWeight.Bold),
                maxLines = 1,
            )
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(bottom = footInset())) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .heightIn(min = maxHeight)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { DeleteAccountContent(state, actions) }
            }
        }
    }
}

@Composable
private fun DeleteAccountContent(
    state: DeleteAccountState,
    actions: DeleteAccountActions,
) {
    val tokens = ClearlistTheme.tokens
    val google = state.method == DeletionMethod.Google
    Symbol("person.crop.circle.badge.minus", 48f, tokens.system.red)
    BasicText(
        stringResource(if (google) R.string.delete_account_heading_google else R.string.delete_account_heading_apple),
        Modifier.semantics { heading() },
        style = textStyle(AppTextStyle.TITLE2, tokens.colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
    )
    BasicText(
        stringResource(if (google) R.string.delete_account_body_google else R.string.delete_account_body_apple),
        style = centred(AppTextStyle.BODY),
    )
    when {
        state.isDeleting -> Deleting()
        state.pending -> {
            ProminentButton(stringResource(R.string.delete_account_retry), actions.retry)
            BasicText(stringResource(R.string.delete_account_retry_note), style = centred(AppTextStyle.CALLOUT))
        }
        else ->
            when (val method = state.method) {
                DeletionMethod.Google ->
                    GoogleProviderButton(
                        stringResource(R.string.delete_account_continue_google),
                        actions.continueWithGoogle,
                        Modifier.tagged(CONFIRM_DELETION_GOOGLE_TAG),
                        height = PROVIDER_BUTTON_HEIGHT,
                    )
                is DeletionMethod.Apple ->
                    when (val how = method.how) {
                        // The owner/backend decision (AppleAccountDeletion): until then, why not, and where to ask.
                        is AppleAccountDeletion.NotYet -> {
                            BasicText(stringResource(R.string.delete_account_apple_unavailable), style = centred(AppTextStyle.CALLOUT))
                            ProminentButton(stringResource(R.string.delete_account_support)) { actions.openSupport(how.supportUrl) }
                        }
                    }
            }
    }
    state.errorMessage?.let { message ->
        BasicText(message, style = textStyle(AppTextStyle.CALLOUT, tokens.system.red).copy(textAlign = TextAlign.Center))
    }
}

/** iOS's `ProgressView("Deleting account…")`: the spinner over its label, in the text colour (settings-delete-deleting-*). */
@Composable
private fun Deleting() {
    val colors = ClearlistTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(Modifier.size(20.dp), color = secondaryText(), strokeWidth = 2.dp)
        BasicText(
            stringResource(R.string.delete_account_deleting),
            style = textStyle(AppTextStyle.BODY, colors.text).copy(textAlign = TextAlign.Center),
        )
    }
}

/**
 * iOS 26's `.borderedProminent` button as the sheet draws it: an accent capsule, its label in the style's text colour
 * (the app's foreground style; settings-delete-pending-*: black on indigo in light, white in dark), 17 regular. Ledger's
 * and Tint's accent is their text colour, so iOS draws that label black on black (white on white in dark), unreadable;
 * where the two can't be told apart, Android draws it in the fill's own ink.
 */
@Composable
private fun ProminentButton(
    text: String,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val shape = StyleMetrics.Capsule
    val ink = if (contrast(colors.text, colors.accent) < MIN_LABEL_CONTRAST) colors.onAccentFill else colors.text
    Box(
        Modifier
            .heightIn(min = PROMINENT_HEIGHT)
            .clip(shape)
            .background(colors.accent, shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(text, style = textStyle(AppTextStyle.BODY, ink), maxLines = 1) }
}

/** WCAG's contrast ratio between two colours (1 for the same colour, 21 for black on white). */
private fun contrast(
    a: Color,
    b: Color,
): Float {
    val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
    return (light + 0.05f) / (dark + 0.05f)
}

/** Below this the label can't be read on its capsule (iOS's Native, Soft and Compact labels are 2.8–4 against theirs). */
private const val MIN_LABEL_CONTRAST = 1.5f

/** Secondary text centred, as the sheet's `.multilineTextAlignment(.center)` sets it. */
@Composable
private fun centred(style: AppTextStyle) = textStyle(style, secondaryText()).copy(textAlign = TextAlign.Center)

/** Opens [url] in another app, or nothing without one. */
internal fun Context.openLink(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        // As iOS's `Link` when nothing can open it.
    }
}

/** iOS's Continue button is 50 tall (ViewsDeleteAccountView.swift:55). */
private val PROVIDER_BUTTON_HEIGHT = 50.dp

/** A regular `.borderedProminent` capsule's height (settings-delete-pending-*: 34). */
private val PROMINENT_HEIGHT = 34.dp

/** The large title's top below the bar, as Archive's (settings-delete-*: its centre 92 below the sheet's top). */
private val LARGE_TITLE_TOP = 10.dp
