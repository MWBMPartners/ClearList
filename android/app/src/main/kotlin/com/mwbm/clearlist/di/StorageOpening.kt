package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The stores the first screen can't do without, read together on [scope] (the storage threads) from the moment the
 * first of them is asked for (M14c). The preferences (sync state), the settings (style, Light & Dark: the first frame's
 * theme) and the sealed secrets (the session `AuthClient` restores) were read one after another on the main thread as
 * Hilt made each in `ClearlistApp.onCreate`; now the main thread waits for the slowest of them, not their sum, and
 * the secrets' Keystore decryption runs meanwhile. Like iOS reading UserDefaults at launch, the stores are still
 * ready before anything reads them: [preferences] and [settings] return a store that has its files read.
 */
class StorageOpening(
    scope: CoroutineScope,
    openPreferences: suspend () -> PreferenceStore,
    openSettings: suspend () -> AppSettings,
    /** Reads the secrets file into its store's memory, so the session's first read doesn't wait for disk and Keystore. */
    warmSecrets: suspend () -> Unit,
) {
    private val preferencesOpening: Deferred<PreferenceStore> = scope.async { openPreferences() }
    private val settingsOpening: Deferred<AppSettings> = scope.async { openSettings() }

    init {
        scope.launch {
            try {
                warmSecrets()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Only a head start: the session's own read meets the same failure and handles it.
            }
        }
    }

    /** The preference store, read; waits only for what isn't read yet. A failed read throws, as opening it did. */
    fun preferences(): PreferenceStore = preferencesOpening.awaitHere()

    /** The settings, read; waits only for what isn't read yet. */
    fun settings(): AppSettings = settingsOpening.awaitHere()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> Deferred<T>.awaitHere(): T = if (isCompleted) getCompleted() else runBlocking { await() }
}
