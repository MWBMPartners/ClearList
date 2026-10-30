package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LibraryPhoto
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryAccess
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Find Receipts in Photos (iOS `ReceiptPhotoDetector`, ServicesReceiptPhotoDetector.swift) over a scripted photo
 * library: which photos it reads, when it looks again, what Dismiss and Scan remember, the setting, and the asking.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptPhotoDetectionTest {
    private val now = Instant.parse("2026-10-29T21:00:00Z")
    private val london = ZoneId.of("Europe/London")
    private val settings = InMemoryAppSettings()
    private val preferences = InMemoryPreferenceStore()

    private val receiptText = listOf("TESCO", "MILK £1.45", "SUBTOTAL 10.75", "VAT 0.00", "TOTAL £10.75", "CARD")
    private val holidayText = listOf("Beach", "Sunset")

    /** The library: what it allows, its photos newest first, each one's text (null: it won't load). */
    private inner class FakeLibrary : ReceiptPhotoLibrary {
        var granted: PhotoLibraryAccess? = PhotoLibraryAccess.AUTHORIZED
        val photos = mutableListOf<LibraryPhoto>()
        val text = mutableMapOf<String, List<String>?>()
        val read = mutableListOf<String>()
        var asks = mutableListOf<Boolean>()
        var since: Instant? = null
        var limit: Int? = null
        var hold: CompletableDeferred<Unit>? = null

        override fun access(asked: Boolean): PhotoLibraryAccess {
            asks += asked
            return granted ?: if (asked) PhotoLibraryAccess.DENIED else PhotoLibraryAccess.NOT_DETERMINED
        }

        override suspend fun recentPhotos(
            since: Instant,
            limit: Int,
        ): List<LibraryPhoto> {
            this.since = since
            this.limit = limit
            return photos.take(limit)
        }

        override suspend fun recognisedText(photo: LibraryPhoto): List<String>? {
            hold?.await()
            read += photo.id
            return text[photo.id]
        }

        fun add(
            id: String,
            lines: List<String>?,
        ) {
            photos += LibraryPhoto(id, "content://media/external/images/media/$id", now.minusSeconds(60L * photos.size))
            text[id] = lines
        }
    }

    private val library = FakeLibrary()

    private fun TestScope.detection(at: Instant = now) =
        ReceiptPhotoDetection(settings, library, preferences, Clock.fixed(at, ZoneOffset.UTC), backgroundScope, { london }, { Locale.UK })

    private suspend fun on() = settings.set(AppSetting.AUTO_DETECT_RECEIPTS, true)

    @Test
    fun `it reads the last week's photos, skips what isn't a receipt, and offers the first that is`() =
        runTest {
            on()
            library.add("holiday", holidayText)
            library.add("broken", null)
            library.add("receipt", receiptText)
            library.add("older-receipt", receiptText)
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            assertEquals(listOf("holiday", "broken", "receipt"), library.read)
            assertEquals(
                "receipt",
                detector.state.value.detected
                    ?.id,
            )
            assertTrue(detector.state.value.showBanner)
            // Seven days back in London's calendar (21:00 GMT now, 21:00 BST then), twenty at most.
            assertEquals(Instant.parse("2026-10-22T20:00:00Z"), library.since)
            assertEquals(20, library.limit)
            assertEquals(now, settings[AppSetting.LAST_RECEIPT_DETECTION_DATE])
        }

    @Test
    fun `a week back across the clocks changing is the same time of day`() =
        runTest {
            on()
            // Clocks went back on 25 Oct: 29 Oct 12:00 GMT, a week back is 22 Oct 12:00 BST.
            detection(Instant.parse("2026-10-29T12:00:00Z")).scanRecentPhotosIfNeeded()
            runCurrent()
            assertEquals(Instant.parse("2026-10-22T11:00:00Z"), library.since)
        }

    @Test
    fun `a receipt needs three of its words and the currency`() =
        runTest {
            on()
            library.add("two-words", listOf("TOTAL £5", "CARD"))
            library.add("no-currency", listOf("TOTAL 5.00", "SUBTOTAL", "VAT", "CASH"))
            library.add("euros", listOf("TOTAL 5,00 €", "SUBTOTAL", "VAT"))
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            assertNull(detector.state.value.detected)
            // In euros the euro sign counts (and pounds still do).
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            detector.preferenceDidChange(true)
            runCurrent()
            assertEquals(
                "euros",
                detector.state.value.detected
                    ?.id,
            )
        }

    @Test
    fun `photos offered before are skipped`() =
        runTest {
            on()
            settings.set(AppSetting.DISMISSED_RECEIPT_PHOTOS, listOf("receipt"))
            library.add("receipt", receiptText)
            library.add("second", receiptText)
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            assertEquals(listOf("second"), library.read)
            assertEquals(
                "second",
                detector.state.value.detected
                    ?.id,
            )
        }

    @Test
    fun `it looks once per Home, a day after a find, a week after five dismissals`() =
        runTest {
            on()
            library.add("receipt", receiptText)
            settings.set(AppSetting.LAST_RECEIPT_DETECTION_DATE, now.minusSeconds(23 * 3_600))
            val early = detection()
            early.scanRecentPhotosIfNeeded()
            runCurrent()
            assertTrue(library.read.isEmpty())
            // Once per Home, even when it would now be time.
            early.scanRecentPhotosIfNeeded()
            runCurrent()
            assertTrue(library.read.isEmpty())
            settings.set(AppSetting.LAST_RECEIPT_DETECTION_DATE, now.minusSeconds(24 * 3_600))
            detection().scanRecentPhotosIfNeeded()
            runCurrent()
            assertEquals(listOf("receipt"), library.read)

            settings.set(AppSetting.RECEIPT_DISMISSAL_COUNT, 5)
            settings.set(AppSetting.LAST_RECEIPT_DETECTION_DATE, now.minusSeconds(6 * 86_400))
            detection().scanRecentPhotosIfNeeded()
            runCurrent()
            assertEquals(1, library.read.size)
            settings.set(AppSetting.LAST_RECEIPT_DETECTION_DATE, now.minusSeconds(7 * 86_400))
            detection().scanRecentPhotosIfNeeded()
            runCurrent()
            assertEquals(2, library.read.size)
        }

    @Test
    fun `with the setting off it never looks, and turning it on looks at once whatever the wait`() =
        runTest {
            library.add("receipt", receiptText)
            settings.set(AppSetting.LAST_RECEIPT_DETECTION_DATE, now.minusSeconds(60))
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            assertTrue(library.asks.isEmpty())
            on()
            detector.preferenceDidChange(true)
            runCurrent()
            assertEquals(
                "receipt",
                detector.state.value.detected
                    ?.id,
            )
        }

    @Test
    fun `turning it off clears the card and stops a scan under way`() =
        runTest {
            on()
            library.add("receipt", receiptText)
            library.add("second", receiptText)
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            assertTrue(detector.state.value.showBanner)
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, false)
            detector.preferenceDidChange(false)
            assertEquals(ReceiptPhotoState(), detector.state.value)

            // Mid-scan: the read under way is the last one.
            library.hold = CompletableDeferred()
            settings.set(AppSetting.DISMISSED_RECEIPT_PHOTOS, emptyList())
            on()
            detector.preferenceDidChange(true)
            runCurrent()
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, false)
            library.hold?.complete(Unit)
            runCurrent()
            assertNull(detector.state.value.detected)
        }

    @Test
    fun `Dismiss remembers the photo and counts, Scan remembers it and resets the count`() =
        runTest {
            on()
            settings.set(AppSetting.RECEIPT_DISMISSAL_COUNT, 2)
            library.add("receipt", receiptText)
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            detector.dismissDetected()
            runCurrent()
            assertEquals(ReceiptPhotoState(), detector.state.value)
            assertEquals(listOf("receipt"), settings[AppSetting.DISMISSED_RECEIPT_PHOTOS])
            assertEquals(3, settings[AppSetting.RECEIPT_DISMISSAL_COUNT])
            // Nothing to dismiss: nothing counted.
            detector.dismissDetected()
            runCurrent()
            assertEquals(3, settings[AppSetting.RECEIPT_DISMISSAL_COUNT])

            library.add("next", receiptText)
            val again = detection()
            again.preferenceDidChange(true)
            runCurrent()
            val scanned = again.acceptDetected()
            runCurrent()
            assertEquals("next", scanned?.id)
            // The card goes; the photo stays for the scanner, as iOS's `detectedImage` does.
            assertFalse(again.state.value.showBanner)
            assertEquals(
                "next",
                again.state.value.detected
                    ?.id,
            )
            assertEquals(listOf("receipt", "next"), settings[AppSetting.DISMISSED_RECEIPT_PHOTOS])
            assertEquals(0, settings[AppSetting.RECEIPT_DISMISSAL_COUNT])
        }

    @Test
    fun `the remembered photos are the 300 newest, a photo offered again moving to the end`() =
        runTest {
            on()
            settings.set(AppSetting.DISMISSED_RECEIPT_PHOTOS, (1..300).map { "p$it" })
            library.add("p1-new", receiptText)
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            detector.dismissDetected()
            runCurrent()
            val kept = settings[AppSetting.DISMISSED_RECEIPT_PHOTOS]
            assertEquals(300, kept.size)
            assertEquals("p2", kept.first())
            assertEquals("p1-new", kept.last())
        }

    @Test
    fun `never asked, it asks first and goes on once the prompt closes with access`() =
        runTest {
            on()
            library.granted = null
            library.add("receipt", receiptText)
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            val request = detector.state.value.accessRequest
            assertEquals(1, request)
            assertEquals("true", preferences.getString(ReceiptPhotoDetection.ACCESS_ASKED_KEY))
            assertTrue(library.read.isEmpty())
            // Another request's answer is nothing.
            detector.accessAnswered(99)
            runCurrent()
            assertEquals(1, detector.state.value.accessRequest)
            library.granted = PhotoLibraryAccess.LIMITED
            detector.accessAnswered(1)
            runCurrent()
            assertNull(detector.state.value.accessRequest)
            assertEquals(
                "receipt",
                detector.state.value.detected
                    ?.id,
            )
        }

    @Test
    fun `refused, it stops, and after asking once it never asks again`() =
        runTest {
            on()
            library.granted = null
            library.add("receipt", receiptText)
            val first = detection()
            first.scanRecentPhotosIfNeeded()
            runCurrent()
            first.accessAnswered(first.state.value.accessRequest!!)
            runCurrent()
            assertTrue(library.read.isEmpty())
            assertNull(first.state.value.accessRequest)
            // The next Home: denied (the app asked before), so no prompt.
            val next = detection()
            next.scanRecentPhotosIfNeeded()
            runCurrent()
            assertNull(next.state.value.accessRequest)
            assertEquals(listOf(false, true, true), library.asks)
            assertTrue(library.read.isEmpty())
        }

    @Test
    fun `turning it off while the prompt is up withdraws the request`() =
        runTest {
            on()
            library.granted = null
            library.add("receipt", receiptText)
            val detector = detection()
            detector.scanRecentPhotosIfNeeded()
            runCurrent()
            assertEquals(1, detector.state.value.accessRequest)
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, false)
            detector.preferenceDidChange(false)
            runCurrent()
            assertNull(detector.state.value.accessRequest)
            library.granted = PhotoLibraryAccess.AUTHORIZED
            detector.accessAnswered(1)
            runCurrent()
            assertTrue(library.read.isEmpty())
        }
}
