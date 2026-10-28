package com.mwbm.clearlist.core.network

/**
 * The person's own Anthropic API key, used for receipt scans once the free
 * ones run out (iOS `ClaudeReceiptService.apiKey`, Keychain account
 * `anthropicAPIKey`, `ServicesClaudeReceiptService.swift:29-33`). The app
 * backs it with encrypted storage that never leaves the device.
 */
public interface AnthropicKeyStore {
    /** The saved key, or null when there is none. */
    public val apiKey: String?

    /**
     * Saves what was typed, trimmed of spaces and tabs; nothing left removes
     * the key (iOS `saveAPIKey`, `ViewsSettingsView.swift:650-653`).
     */
    public fun save(entered: String)

    public companion object {
        public const val ACCOUNT: String = "anthropicAPIKey"

        /** The key to store for [entered], or null to remove it. Swift `.whitespaces`: tab and the space separators. */
        public fun trimmed(entered: String): String? =
            entered.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }.ifEmpty { null }
    }
}

public class InMemoryAnthropicKeyStore : AnthropicKeyStore {
    override var apiKey: String? = null
        private set

    override fun save(entered: String) {
        apiKey = AnthropicKeyStore.trimmed(entered)
    }
}
