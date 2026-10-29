package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.NetworkErrorText
import com.mwbm.clearlist.core.network.Nonce
import com.mwbm.clearlist.core.network.OAuthCallback
import com.mwbm.clearlist.core.network.Pkce
import com.mwbm.clearlist.core.network.PkceVerifierStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseOAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * The sign-in providers this build can use (owner decision D4): Google's web OAuth client ID, which Credential
 * Manager asks Google for an ID token for, and the Apple Services ID Supabase's Apple provider signs in with on the
 * web. They come from the build's configuration; empty, the buttons still show and say the provider isn't set up.
 */
public data class SignInProviders(
    val googleWebClientId: String = "",
    val appleServicesId: String = "",
) {
    val hasGoogle: Boolean get() = googleWebClientId.isNotBlank()
    val hasApple: Boolean get() = appleServicesId.isNotBlank()
}

/** What the sign-in screen shows (iOS `AuthView`'s `isLoading` and `errorMessage`). */
public data class SignInState(
    /** The provider's answer is being exchanged for a session: "Signing in…" replaces the buttons. */
    val isSigningIn: Boolean = false,
    /** The browser is open for Sign in with Apple. */
    val isInBrowser: Boolean = false,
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
 * Signing in from the sign-in screen and sheet (iOS `AuthView` and `SupabaseManager.signInWithApple`), for the whole
 * app, so a sign-in finishes even if the screen goes. Both providers end in [AuthClient], whose account change runs
 * the app's account transition (M8a).
 *
 * - **Google**: [beginGoogle] makes a nonce and the request for Credential Manager; [finishGoogle] exchanges the ID
 *   token with the raw nonce (API_CONTRACT §1.1, §1.7).
 * - **Apple**: there's no Apple SDK on Android, so [beginApple] gives Supabase's sign-in page for the browser, bound by
 *   PKCE to a verifier kept here and in [verifiers]; [handleCallback] takes the code the page returns to
 *   `clearlist://auth/callback`, once, only while that sign-in is under way, and exchanges it with the verifier;
 *   [browserClosed] is the person leaving the browser without signing in.
 *
 * Errors read as iOS words them: the server's message, Apple's wording for a request that got no reply, nothing for a
 * cancelled sign-in. Confine it to the app's main dispatcher, with [AuthClient].
 */
public class SignInFlow(
    private val auth: AuthClient,
    private val providers: SignInProviders,
    private val supabase: SupabaseConfig,
    private val verifiers: PkceVerifierStore,
    private val settings: AppSettings,
    private val scope: CoroutineScope,
    private val makeNonce: () -> String = Nonce::raw,
    private val makeVerifier: () -> String = Pkce::verifier,
) {
    private val mutableState = MutableStateFlow(SignInState())
    public val state: StateFlow<SignInState> get() = mutableState.asStateFlow()

    private var googleNonce: String? = null
    private var appleVerifier: String? = null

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
                // iOS joins Apple's given and family names (ServicesSupabaseManager.swift:683-689).
                val name = listOfNotNull(result.givenName, result.familyName).joinToString(" ").trim()
                exchange { auth.signInWithIdToken(IdTokenProvider.GOOGLE, result.idToken, nonce, name.ifEmpty { null }) }
            }
        }
    }

    /**
     * Supabase's Sign in with Apple page for the browser, or null (with the reason shown) when this build has no
     * Services ID. A sign-in already in the browser is replaced: its code would no longer exchange.
     */
    public fun beginApple(returnToListId: UUID? = null): String? {
        if (mutableState.value.isSigningIn) return null
        if (!providers.hasApple) {
            show(APPLE_UNAVAILABLE)
            return null
        }
        val verifier = makeVerifier()
        check(Pkce.isVerifier(verifier)) { "not a PKCE verifier" }
        keepVerifier(verifier)
        returnToList = returnToListId
        mutableState.value = SignInState(isInBrowser = true)
        return SupabaseOAuth.authorizeUrl(supabase, IdTokenProvider.APPLE, Pkce.challenge(verifier))
    }

    /** No browser could open the page. */
    public fun browserUnavailable() {
        keepVerifier(null)
        show(NO_BROWSER)
    }

    /** The person came back from the browser without the callback: like a cancelled Apple sign-in, nothing is said. */
    public fun browserClosed() {
        if (!mutableState.value.isInBrowser) return
        keepVerifier(null)
        mutableState.value = SignInState()
    }

    /**
     * True when [link] is the sign-in callback, which is then handled: its code is exchanged with the verifier of the
     * sign-in under way, which is used once. A callback while no sign-in is under way (another app sending one, or
     * one already used) changes nothing.
     */
    public fun handleCallback(link: String): Boolean {
        val callback = SupabaseOAuth.callback(link) ?: return false
        val verifier = appleVerifier ?: verifiers.load()
        if (verifier == null || mutableState.value.isSigningIn) return true
        keepVerifier(null)
        when (callback) {
            is OAuthCallback.Code -> exchange { auth.signInWithPkce(callback.code, verifier) }
            is OAuthCallback.Failure ->
                if (callback.error in CANCELLED) mutableState.value = SignInState() else show(callback.description ?: APPLE_INCOMPLETE)
            OAuthCallback.Incomplete -> show(APPLE_INCOMPLETE)
        }
        return true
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

    private fun keepVerifier(verifier: String?) {
        appleVerifier = verifier
        try {
            verifiers.save(verifier)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Kept in memory: only a sign-in the app is stopped during is lost.
        }
    }

    private fun show(message: String) {
        mutableState.value = SignInState(errorMessage = message)
    }

    public companion object {
        public const val GOOGLE_UNAVAILABLE: String = "Sign in with Google isn't set up in this build of Clearlist."
        public const val APPLE_UNAVAILABLE: String = "Sign in with Apple isn't set up in this build of Clearlist."

        /** iOS's wording for Apple credentials without a token (ViewsAuthView.swift:186). */
        public const val APPLE_INCOMPLETE: String = "Apple sign-in returned incomplete credentials."
        public const val GOOGLE_INCOMPLETE: String = "Google sign-in returned incomplete credentials."
        public const val NO_GOOGLE_ACCOUNT: String = "There's no Google account on this device. Add one in Settings, then try again."
        public const val NO_BROWSER: String = "Couldn't open the sign-in page. Install or turn on a web browser, then try again."

        /** OAuth errors for a person who chose not to sign in (Apple's own, and Supabase's for a refusal). */
        private val CANCELLED = setOf("access_denied", "user_cancelled_authorize")
    }
}
