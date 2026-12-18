package com.mwbm.clearlist.core.data

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The one-time AI notice's memory (iOS `AIScanNoticeTests`): per account, never for a signed-out scan. */
class AiScanNoticeTest {
    private class Memory : AiScanNoticeStore {
        val scopes = mutableSetOf<String>()

        override fun isAccepted(scope: String) = scope in scopes

        override fun accept(scope: String) {
            scopes += scope
        }
    }

    @Test
    fun `needed until accepted, per account`() {
        val store = Memory()
        assertTrue(AiScanNotice.needed("A", store))
        AiScanNotice.accept("A", store)
        assertFalse(AiScanNotice.needed("a", store))
        assertTrue(AiScanNotice.needed("B", store))
    }

    @Test
    fun `not shown signed out`() {
        assertFalse(AiScanNotice.needed(null, Memory()))
    }
}
