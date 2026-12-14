package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.NetworkErrorText
import com.mwbm.clearlist.core.network.Nonce
import com.mwbm.clearlist.core.network.SupabaseError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * The sign-in provider this build can use (owner decision D4): Google's web OAuth client ID, which Credential Manager
 * asks Google for an ID token for. Android signs in with Google only (owner decision, 2026-11-06: no Sign in with
 * Apple on Android). It comes from the build's configuration; empty, the button still shows and says it isn't set up.
 */
public data class SignInProviders(
    val googleWebClientId: String = "",
) {
    val hasGoogle: Boolean get() = googleWebClientId.isNotBlank()
}

/** What the sign-in screen shows (iOS `AuthView`'s `isLoading` and `errorMessage`). */
public data class SignInState(
    /** Google's answer is being exchanged for a session: "Signing in…" replaces the button. */
    val isSigningIn: Boolean = false,
    val errorMessage: String? = null,
)

/** What Credential Manager asks Google for: an ID token for [serverClientId] carrying [nonce] (the raw nonce's SHA-256). */
public data class GoogleRequest(
    val serverClientId: String,
    val nonce: String,
)

/** How Credential Manager's Sign in with Google ended. */
public sealed interface GoogleCredentialResult {
    public data class Credential(
        val idToken: String,
        val givenName: String?,
        val familyName: String?,
    ) : GoogleCredentialResult

    /** The person closed Google's sheet: nothing is said, as iOS ignores a cancelled Apple sign-in. */
    public data object Cancelled : GoogleCredentialResult

    /** The device has no Google account to sign in with. */
    public data object NoAccount : GoogleCredentialResult

    /** Anything else, worded by Credential Manager. */
    public data class Failed(
        val message: String,
    ) : GoogleCredentialResult
}

/**
 * Signing in from the sign-in screen and sheet (iOS `AuthView` and `SupabaseManager.signInWithApple`, with Google for
 * Apple), for the whole app, so a sign-in finishes even if the screen goes. It ends in [AuthClient], whose account
 * change runs the app's account transition (M8a): [beginGoogle] makes a nonce and the request for Credential Manager;
 * [finishGoogle] exchanges the ID token with the raw nonce (API_CONTRACT §1.1, §1.7).
 *
 * Errors read as iOS words them: the server's message, Apple's wording for a request that got no reply, nothing for a
 * cancelled sign-in. Confine it to the app's main dispatcher, with [AuthClient].
 */
public class SignInFlow(
    private val auth: AuthClient,
    private val providers: SignInProviders,
    private val settings: AppSettings,
    private val scope: CoroutineScope,
    private val makeNonce: () -> String = Nonce::raw,
) {
    private val mutableState = MutableStateFlow(SignInState())
    public val state: StateFlow<SignInState> get() = mutableState.asStateFlow()

    private var googleNonce: String? = null

    /** The list to open once signed in (iOS `returnToListID`: the share sheet's list). */
    private var returnToList: UUID? = null

    /** The Google request, or null (with the reason shown) when this build has no Google client. */
    public fun beginGoogle(returnToListId: UUID? = null): GoogleRequest? {
        if (mutableState.value.isSigningIn) return null
        if (!providers.hasGoogle) {
            show(GOOGLE_UNAVAILABLE)
            return null
        }
        val nonce = makeNonce()
        googleNonce = nonce
        returnToList = returnToListId
        mutableState.value = SignInState()
        return GoogleRequest(providers.googleWebClientId, Nonce.sha256(nonce))
    }

    public fun finishGoogle(result: GoogleCredentialResult) {
        val nonce = googleNonce
        googleNonce = null
        when (result) {
            GoogleCredentialResult.Cancelled -> Unit
            GoogleCredentialResult.NoAccount -> show(NO_GOOGLE_ACCOUNT)
            is GoogleCredentialResult.Failed -> show(result.message)
            is GoogleCredentialResult.Credential -> {
                if (nonce == null || result.idToken.isBlank()) {
                    show(GOOGLE_INCOMPLETE)
                    return
                }
                // iOS joins Apple's given and family names (ServicesSupabaseManager.swift:993-999).
                val name = listOfNotNull(result.givenName, result.familyName).joinToString(" ").trim()
                exchange { auth.signInWithIdToken(IdTokenProvider.GOOGLE, result.idToken, nonce, name.ifEmpty { null }) }
            }
        }
    }

    /** The error has been read (the screen went away). */
    public fun clearError() {
        if (mutableState.value.errorMessage != null) mutableState.value = mutableState.value.copy(errorMessage = null)
    }

    private fun exchange(signIn: suspend () -> Unit) {
        mutableState.value = SignInState(isSigningIn = true)
        val list = returnToList
        returnToList = null
        scope.launch {
            try {
                signIn()
                mutableState.value = SignInState()
                // The account transition clears the list to open, so it's asked for only now (ViewsAuthView.swift:209-212).
                list?.let { openAfterSignIn(it) }
            } catch (e: CancellationException) {
                mutableState.value = SignInState()
                throw e
            } catch (e: SupabaseError) {
                show(e.message.orEmpty())
            } catch (e: IOException) {
                show(NetworkErrorText.of(e))
            }
        }
    }

    private suspend fun openAfterSignIn(list: UUID) {
        try {
            settings.set(AppSetting.OPEN_LIST_ID, list.toString())
        } catch (_: IOException) {
            // Signed in all the same; the list just doesn't open.
        }
    }

    private fun show(message: String) {
        mutableState.value = SignInState(errorMessage = message)
    }

    public companion object {
        public const val GOOGLE_UNAVAILABLE: String = "Sign in with Google isn't set up in this build of ClearList."
        public const val GOOGLE_INCOMPLETE: String = "Google sign-in returned incomplete credentials."
        public const val NO_GOOGLE_ACCOUNT: String = "There's no Google account on this device. Add one in Settings, then try again."
    }
}
