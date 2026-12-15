package com.mwbm.clearlist.feature.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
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
import com.mwbm.clearlist.core.network.ErrorText
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the sign-in screen asks the platform for: Google's ID token from Credential Manager (Android signs in with
 * Google only). Tests provide their own through [LocalSignInLaunchers].
 */
public interface SignInLaunchers {
    /** Sign in with Google's sheet from [context]'s Activity, for [request]. */
    public suspend fun google(
        context: Context,
        request: GoogleRequest,
    ): GoogleCredentialResult
}

/** The launchers the sign-in screen uses: the platform's, unless a test provides others. */
public val LocalSignInLaunchers: ProvidableCompositionLocal<SignInLaunchers> = staticCompositionLocalOf { PlatformSignInLaunchers }

/**
 * Credential Manager with Google's "Sign in with Google" option (the button flow, which can also add an account), from
 * the Activity so its screens stack in the app's task.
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
            // Credential Manager's own text is the system's, not written for people (iOS `ErrorText`, ViewsAuthView.swift).
            GoogleCredentialResult.Failed(ErrorText.message(e))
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
