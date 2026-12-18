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

        override fun forget(scope: String) {
            scopes -= scope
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
    fun `forgetting the choice brings the notice back, for that account only`() {
        val store = Memory()
        AiScanNotice.accept("A", store)
        AiScanNotice.accept("B", store)
        assertTrue(AiScanNotice.isRemembered("a", store))
        AiScanNotice.forget("A", store)
        assertFalse(AiScanNotice.isRemembered("a", store))
        assertTrue(AiScanNotice.needed("A", store))
        assertTrue(AiScanNotice.isRemembered("B", store))
        assertFalse(AiScanNotice.isRemembered(null, store))
    }

    @Test
    fun `not shown signed out`() {
        assertFalse(AiScanNotice.needed(null, Memory()))
    }
}
