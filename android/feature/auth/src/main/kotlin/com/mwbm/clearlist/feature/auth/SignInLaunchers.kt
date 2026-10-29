package com.mwbm.clearlist.feature.auth

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.net.toUri
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.mwbm.clearlist.core.data.GoogleCredentialResult
import com.mwbm.clearlist.core.data.GoogleRequest
import com.mwbm.clearlist.core.data.SignInFlow
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the sign-in screen asks the platform for: Google's ID token from Credential Manager, and a browser for Supabase's
 * Sign in with Apple page. Tests provide their own through [LocalSignInLaunchers].
 */
public interface SignInLaunchers {
    /** Sign in with Google's sheet from [context]'s Activity, for [request]. */
    public suspend fun google(
        context: Context,
        request: GoogleRequest,
    ): GoogleCredentialResult

    /** Opens [url] in a Custom Tab over [context]'s Activity, coloured for [darkMode]; false when no browser can. */
    public fun browser(
        context: Context,
        url: String,
        darkMode: Boolean,
    ): Boolean
}

/** The launchers the sign-in screen uses: the platform's, unless a test provides others. */
public val LocalSignInLaunchers: ProvidableCompositionLocal<SignInLaunchers> = staticCompositionLocalOf { PlatformSignInLaunchers }

/**
 * Credential Manager with Google's "Sign in with Google" option (the button flow, which can also add an account), and
 * AndroidX Browser's Custom Tabs, both from the Activity so their screens stack in the app's task.
 */
public object PlatformSignInLaunchers : SignInLaunchers {
    override suspend fun google(
        context: Context,
        request: GoogleRequest,
    ): GoogleCredentialResult {
        val activity = context.activity() ?: return GoogleCredentialResult.Failed(SignInFlow.GOOGLE_INCOMPLETE)
        val option = GetSignInWithGoogleOption.Builder(request.serverClientId).setNonce(request.nonce).build()
        val credentialRequest = GetCredentialRequest.Builder().addCredentialOption(option).build()
        return try {
            val credential = CredentialManager.create(activity).getCredential(activity, credentialRequest).credential
            if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val google = GoogleIdTokenCredential.createFrom(credential.data)
                GoogleCredentialResult.Credential(google.idToken, google.givenName, google.familyName)
            } else {
                GoogleCredentialResult.Failed(SignInFlow.GOOGLE_INCOMPLETE)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: GetCredentialCancellationException) {
            GoogleCredentialResult.Cancelled
        } catch (_: NoCredentialException) {
            GoogleCredentialResult.NoAccount
        } catch (_: GoogleIdTokenParsingException) {
            GoogleCredentialResult.Failed(SignInFlow.GOOGLE_INCOMPLETE)
        } catch (e: GetCredentialException) {
            GoogleCredentialResult.Failed(e.errorMessage?.toString()?.takeIf { it.isNotBlank() } ?: SignInFlow.GOOGLE_INCOMPLETE)
        }
    }

    override fun browser(
        context: Context,
        url: String,
        darkMode: Boolean,
    ): Boolean {
        val activity = context.activity() ?: return false
        val tab =
            CustomTabsIntent
                .Builder()
                .setShowTitle(true)
                .setColorScheme(if (darkMode) CustomTabsIntent.COLOR_SCHEME_DARK else CustomTabsIntent.COLOR_SCHEME_LIGHT)
                .build()
        return try {
            tab.launchUrl(activity, url.toUri())
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

/** The Activity behind [this] (a sheet's dialog wraps it in a themed context). */
internal fun Context.activity(): Activity? {
    var context: Context? = this
    while (context != null) {
        if (context is Activity) return context
        context = (context as? ContextWrapper)?.baseContext
    }
    return null
}
