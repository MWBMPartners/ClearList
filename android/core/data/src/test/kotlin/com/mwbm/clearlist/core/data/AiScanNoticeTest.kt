package com.mwbm.clearlist.core.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The one-time AI notice's memory (iOS `AIScanNoticeTests`): per account, never for a signed-out scan. */
class AiScanNoticeTest {
    private class Memory : AiScanNoticeStore {
        val records = mutableMapOf<String, AiScanConsent>()
        var nowMillis: Long = 1_798_000_000_000L

        override fun record(scope: String) = records[scope]

        override fun accept(scope: String) {
            records[scope] = AiScanConsent(accepted = true, timestampMillis = nowMillis, noticeVersion = AiScanNotice.NOTICE_VERSION)
        }

        override fun forget(scope: String) {
            records -= scope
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
    fun `continue records accepted, a Long timestamp and the notice version`() {
        val store = Memory()
        AiScanNotice.accept("A", store)
        val record = store.record("a")
        assertNotNull(record)
        assertTrue(record.accepted)
        assertEquals(1_798_000_000_000L, record.timestampMillis)
        assertEquals(AiScanNotice.NOTICE_VERSION, record.noticeVersion)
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
        assertNull(store.record("a"))
        assertTrue(AiScanNotice.isRemembered("B", store))
        assertFalse(AiScanNotice.isRemembered(null, store))
    }

    @Test
    fun `not shown signed out`() {
        assertFalse(AiScanNotice.needed(null, Memory()))
    }

    @Test
    fun `an older notice version is not current, so the notice shows again`() {
        val store = Memory()
        store.records["a"] = AiScanConsent(accepted = true, timestampMillis = 1L, noticeVersion = 1)
        assertTrue(AiScanNotice.needed("A", store))
        assertFalse(store.isAccepted("a"))
    }

    @Test
    fun `encode and decode keep a Long timestamp and reject a broken string`() {
        val consent = AiScanConsent(accepted = true, timestampMillis = 1_798_000_000_123L, noticeVersion = 2)
        val encoded = AiScanNotice.encode(consent)
        assertEquals(consent, AiScanNotice.decode(encoded))
        assertNull(AiScanNotice.decode("true"))
        assertNull(AiScanNotice.decode("{"))
        assertNull(AiScanNotice.decode(""))
        assertNull(AiScanNotice.decode("""{"accepted":true,"timestamp":1798000000123,"noticeVersion":2"""))
        assertNull(AiScanNotice.decode("""{"accepted":true,"timestamp":1798000000123,"noticeVersion":2} trailing"""))
        assertNull(AiScanNotice.decode("""{"accepted":true,"timestamp":123.45,"noticeVersion":2}"""))
        assertNull(AiScanNotice.decode("""{"accepted":"true","timestamp":1798000000123,"noticeVersion":2}"""))
    }
}
