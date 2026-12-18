package com.mwbm.clearlist.feature.receipts

import com.mwbm.clearlist.core.data.AiScanNoticeStore

/** The accounts past the AI notice, in memory. */
internal class MemoryAiScanNoticeStore : AiScanNoticeStore {
    private val scopes = mutableSetOf<String>()

    override fun isAccepted(scope: String): Boolean = scope in scopes

    override fun accept(scope: String) {
        scopes += scope
    }

    override fun forget(scope: String) {
        scopes -= scope
    }

    fun clear() {
        scopes.clear()
    }
}
