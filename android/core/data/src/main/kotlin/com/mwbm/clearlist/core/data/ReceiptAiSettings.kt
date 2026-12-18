package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.ScanBalance
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * What Settings ▸ Receipt AI does (iOS `SettingsView.receiptAISection` and `saveAPIKey`, ViewsSettingsView.swift:
 * 573-660): the month's AI scans as the server last reported them for this account ([ScanAllowance], asked again as
 * Settings opens), and the personal Anthropic key, read from and saved to its encrypted store on [io] (the store's
 * reads and writes wait for the disk). Use [allowance] from one dispatcher, the main one, as iOS keeps it on the main
 * actor.
 */
public class ReceiptAiSettings(
    private val allowance: ScanAllowance,
    private val keys: AnthropicKeyStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val notice: AiScanNoticeStore? = null,
    /** The signed-in account's scope, null signed out. */
    private val accountScope: () -> String? = { null },
) {
    /** Whether this account's "Continue" on the AI notice is remembered (so it can be forgotten). */
    public fun isAiChoiceRemembered(): Boolean = notice?.let { AiScanNotice.isRemembered(accountScope(), it) } ?: false

    /** Withdraws the remembered "Continue": the notice shows again before the next AI scan. OWNER REVIEW. */
    public fun forgetAiChoice() {
        val store = notice ?: return
        accountScope()?.let { AiScanNotice.forget(it, store) }
    }

    /** The signed-in account's allowance, null until reported (always, signed out): iOS shows the row only then. */
    public val balance: Flow<ScanBalance?> get() = allowance.balance

    /** iOS `.task { await scanAllowance.refresh() }`: the server is asked again, signed in, on the app's scope. */
    public fun refreshAllowance(): Unit = allowance.refreshLater()

    /** The saved key (iOS reads the Keychain item as Settings appears), or null when there is none or it can't be read. */
    public suspend fun savedKey(): String? = withContext(io) { keys.apiKey }

    /**
     * Saves [entered], trimmed of spaces and tabs; nothing left removes the key (iOS `saveAPIKey`). Finishes even if
     * Settings closes. False when it couldn't be stored, so Settings never says "Saved" for a key that wasn't.
     */
    public suspend fun saveKey(entered: String): Boolean =
        withContext(io + NonCancellable) {
            try {
                keys.save(entered)
                true
            } catch (_: IOException) {
                false
            }
        }
}
