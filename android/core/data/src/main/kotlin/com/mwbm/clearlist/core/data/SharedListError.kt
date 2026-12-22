package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.network.ErrorText

/**
 * Sharing failures, worded for people (iOS `SharedListError`). The sign-in
 * message names no provider: Android signs in with Google or Apple.
 */
public sealed class SharedListError(
    message: String,
) : Exception(message),
    LocalizedError {
    public class NotAuthenticated : SharedListError("Sign in to use shared lists. Open a list and tap the share button to sign in.")

    /** "Kept for later" is the person's own private place (ARCHITECTURE A12; iOS `keptIsPrivate`). */
    public class KeptIsPrivate : SharedListError("This list is private, so it can't be shared. Move the item to another list first.")

    public class NotConfigured : SharedListError("Sharing isn't ready yet — try again in a moment.")

    public class JoinFailed(
        message: String,
    ) : SharedListError(message)

    /** Stop Sharing failed before anything changed locally. */
    public class StopSharingFailed :
        SharedListError("Couldn't stop sharing, so the list is still shared. Check your connection and try again.")

    /**
     * A stop that holds bills stays in its trip (HTTP 400 `23514 clearlist_tree:`, hint `has_bills`; migration 20261107160100,
     * seams review S3): its bills, claims and settlements belong to the trip's people. Move Out of Trip changed nothing. The
     * trip's screen says so through `trip_move_out_has_bills` (iOS `SharedListError.stopHasBills`,
     * ServicesSharedListSyncEngine.swift:65-66).
     */
    public class StopHasBills : SharedListError("This stop has bills, so it can't move out of the trip.")

    public companion object {
        /**
         * How a sharing step's failure reads (iOS `ErrorText.message(for:)`): the app's own errors in their own words,
         * anything else (a request that got no reply among them) as [ErrorText.CONNECTION].
         */
        public fun describe(error: Exception): String = ErrorText.message(error)
    }
}
