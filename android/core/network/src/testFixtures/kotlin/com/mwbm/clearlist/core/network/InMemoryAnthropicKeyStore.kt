package com.mwbm.clearlist.core.network

public class InMemoryAnthropicKeyStore : AnthropicKeyStore {
    override var apiKey: String? = null
        private set

    override fun save(entered: String) {
        apiKey = AnthropicKeyStore.trimmed(entered)
    }
}
