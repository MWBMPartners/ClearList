package com.mwbm.clearlist.feature.auth

import androidx.lifecycle.ViewModel
import com.mwbm.clearlist.core.data.GoogleCredentialResult
import com.mwbm.clearlist.core.data.GoogleRequest
import com.mwbm.clearlist.core.data.SignInFlow
import com.mwbm.clearlist.core.data.SignInState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import javax.inject.Inject

/**
 * The sign-in screen's and sheet's state and actions (iOS `AuthView`), over the app's [SignInFlow], which outlives
 * them so a sign-in finishes even if the screen goes (the browser's callback can arrive in a new process).
 */
@HiltViewModel
public class SignInViewModel
    @Inject
    constructor(
        private val flow: SignInFlow,
    ) : ViewModel() {
        public val state: StateFlow<SignInState> get() = flow.state

        public fun beginGoogle(returnToListId: UUID?): GoogleRequest? = flow.beginGoogle(returnToListId)

        public fun finishGoogle(result: GoogleCredentialResult): Unit = flow.finishGoogle(result)

        public fun beginApple(returnToListId: UUID?): String? = flow.beginApple(returnToListId)

        public fun browserUnavailable(): Unit = flow.browserUnavailable()

        /** The screen is in front again: back from the browser without signing in, if it was there. */
        public fun resumed(): Unit = flow.browserClosed()

        /** An error belongs to the screen that showed it (iOS keeps it in the view's state). */
        override fun onCleared() {
            flow.clearError()
        }
    }
