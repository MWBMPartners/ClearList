package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.sync.PreferenceStore

/**
 * When to ask for a display name before a sharing action (iOS
 * `DisplayNamePrompt`): only a signed-in user without a usable name, and only
 * once per account. The flag lives under the per-account prefix that account
 * deletion sweeps.
 */
public object DisplayNamePrompt {
    public fun isNeeded(
        signedIn: Boolean,
        displayName: String?,
        alreadyAsked: Boolean,
    ): Boolean = signedIn && !alreadyAsked && displayName.isNullOrBlank()

    public fun key(userId: String): String = "clearlist.sharedSync.${userId.lowercase()}.displayNamePrompted"

    public fun wasAsked(
        prefs: PreferenceStore,
        userId: String,
    ): Boolean = prefs.getString(key(userId)) == "true"

    public fun markAsked(
        prefs: PreferenceStore,
        userId: String,
    ) {
        prefs.putString(key(userId), "true")
    }
}
