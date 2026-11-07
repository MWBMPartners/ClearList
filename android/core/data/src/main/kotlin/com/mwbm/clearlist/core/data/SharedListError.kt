package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.NetworkErrorText
import java.io.IOException

/**
 * Sharing failures, worded for people (iOS `SharedListError`). The sign-in
 * message names no provider: Android signs in with Google or Apple.
 */
public sealed class SharedListError(
    message: String,
) : Exception(message) {
    public class NotAuthenticated : SharedListError("Sign in to use shared lists. Open a list and tap the share button to sign in.")

    public class NotConfigured : SharedListError("Sharing isn't ready yet — try again in a moment.")

    public class JoinFailed(
        message: String,
    ) : SharedListError(message)

    /** Stop Sharing failed before anything changed locally. */
    public class StopSharingFailed :
        SharedListError("Couldn't stop sharing, so the list is still shared. Check your connection and try again.")

    public companion object {
        /**
         * How a sharing step's failure reads (iOS `error.localizedDescription`): a request that got no reply in
         * `NSURLError`'s words ([NetworkErrorText]), anything else in its own.
         */
        public fun describe(error: Exception): String = if (error is IOException) NetworkErrorText.of(error) else error.message.orEmpty()
    }
}
