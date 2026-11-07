package com.mwbm.clearlist.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The personal Anthropic key as Settings saves it (iOS `saveAPIKey`, ViewsSettingsView.swift:650-653). */
class AnthropicKeyStoreTest {
    @Test
    fun `a typed key is trimmed of spaces and tabs only, and nothing left removes it`() {
        assertEquals("sk-ant-api03-abc", AnthropicKeyStore.trimmed("  sk-ant-api03-abc\t"))
        // Swift's `.whitespaces` is the space separators and tab: a no-break space goes, a newline stays.
        assertEquals("sk-ant", AnthropicKeyStore.trimmed(" sk-ant "))
        assertEquals("sk-ant\n", AnthropicKeyStore.trimmed("sk-ant\n"))
        assertNull(AnthropicKeyStore.trimmed(""))
        assertNull(AnthropicKeyStore.trimmed(" \t  "))
        // The Keychain account iOS uses (ServicesClaudeReceiptService.swift:29).
        assertEquals("anthropicAPIKey", AnthropicKeyStore.ACCOUNT)

        val store = InMemoryAnthropicKeyStore()
        store.save(" sk-ant ")
        assertEquals("sk-ant", store.apiKey)
        store.save("  ")
        assertNull(store.apiKey)
    }
}
