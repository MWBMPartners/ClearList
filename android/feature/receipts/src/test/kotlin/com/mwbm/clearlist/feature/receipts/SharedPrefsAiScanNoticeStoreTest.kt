package com.mwbm.clearlist.feature.receipts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AiScanNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** The preferences store: a v2 record, a legacy boolean that re-prompts without crashing, and a clean forget. */
@RunWith(AndroidJUnit4::class)
class SharedPrefsAiScanNoticeStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val clock = Clock.fixed(Instant.ofEpochMilli(1_798_000_000_000L), ZoneOffset.UTC)
    private lateinit var store: SharedPrefsAiScanNoticeStore

    @Before
    fun setUp() {
        context
            .getSharedPreferences(SharedPrefsAiScanNoticeStore.FILE, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        store = SharedPrefsAiScanNoticeStore(context, clock)
    }

    @Test
    fun acceptWritesAcceptedTimestampAndNoticeVersion() {
        store.accept("sam")
        val record = store.record("sam")
        assertNotNull(record)
        assertTrue(record!!.accepted)
        assertEquals(1_798_000_000_000L, record.timestampMillis)
        assertEquals(AiScanNotice.NOTICE_VERSION, record.noticeVersion)
        assertTrue(store.isAccepted("sam"))
    }

    @Test
    fun legacyBooleanDoesNotCrashAndIsNotCurrent() {
        context
            .getSharedPreferences(SharedPrefsAiScanNoticeStore.FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(SharedPrefsAiScanNoticeStore.KEY_PREFIX + "sam", true)
            .commit()
        assertNull(store.record("sam"))
        assertFalse(store.isAccepted("sam"))
        store.forget("sam")
        assertNull(store.record("sam"))
    }

    @Test
    fun forgetClearsTheRecord() {
        store.accept("sam")
        store.forget("sam")
        assertNull(store.record("sam"))
        assertFalse(store.isAccepted("sam"))
    }

    @Test
    fun corruptStringsWrongTypesAndOldVersionsAreNotCurrent() {
        val prefs = context.getSharedPreferences(SharedPrefsAiScanNoticeStore.FILE, Context.MODE_PRIVATE)
        prefs.edit().putString(SharedPrefsAiScanNoticeStore.KEY_PREFIX + "sam", "{not json").commit()
        assertNull(store.record("sam"))
        prefs.edit().putInt(SharedPrefsAiScanNoticeStore.KEY_PREFIX + "sam", 2).commit()
        assertNull(store.record("sam"))
        prefs
            .edit()
            .putString(
                SharedPrefsAiScanNoticeStore.KEY_PREFIX + "sam",
                """{"accepted":true,"timestamp":1798000000000,"noticeVersion":1}""",
            ).commit()
        assertNotNull(store.record("sam"))
        assertFalse(store.isAccepted("sam"))
        prefs
            .edit()
            .putString(
                SharedPrefsAiScanNoticeStore.KEY_PREFIX + "sam",
                """{"accepted":true,"timestamp":123.45,"noticeVersion":2}""",
            ).commit()
        assertNull(store.record("sam"))
        prefs
            .edit()
            .putString(
                SharedPrefsAiScanNoticeStore.KEY_PREFIX + "sam",
                """{"accepted":true,"timestamp":1798000000000,"noticeVersion":2""",
            ).commit()
        assertNull(store.record("sam"))
    }

    @Test
    fun accountsAreIsolated() {
        store.accept("a")
        store.accept("b")
        store.forget("a")
        assertNull(store.record("a"))
        assertTrue(store.isAccepted("b"))
    }
}
