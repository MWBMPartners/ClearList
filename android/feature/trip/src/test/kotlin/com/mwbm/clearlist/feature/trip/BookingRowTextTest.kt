package com.mwbm.clearlist.feature.trip

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Locale

/** The words of a plan row in Review Booking: ports of iOS BookingImportTests' row tests (M9b T8 finding 3). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB")
class BookingRowTextTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    /** Port of iOS `theRowReadsItsBadgesAloud`: both badges are only drawn, so TalkBack must hear them in the label. */
    @Test
    fun theRowReadsItsBadgesAloud() {
        val draft = BookingGallery.review().drafts.first()
        val target = "London · Day 1"
        val label = BookingRowText.label(resources, draft, target, Locale.UK)
        assertEquals(label, BookingRowText.spokenLabel(resources, draft, target, Locale.UK))
        val duplicate = draft.copy(flags = draft.flags.copy(duplicate = true))
        assertEquals("$label, already in the trip", BookingRowText.spokenLabel(resources, duplicate, target, Locale.UK))
        val both = duplicate.copy(flags = duplicate.flags.copy(zoneGuessed = true))
        assertEquals(
            "$label, already in the trip, check the time: the time zone was guessed",
            BookingRowText.spokenLabel(resources, both, target, Locale.UK),
        )
        val guessed = both.copy(flags = both.flags.copy(duplicate = false))
        assertEquals("$label, check the time: the time zone was guessed", BookingRowText.spokenLabel(resources, guessed, target, Locale.UK))
    }

    /**
     * The row half of iOS `anImportedHotelNearAnotherStopIsPointedOutAndMovesInOneTap` (F8 §2; the rule's half is
     * `TripStayTest` in core/features-logic): a hotel near another stop than its dates says so aloud, after the badges.
     */
    @Test
    fun anImportedHotelNearAnotherStopIsPointedOutAloud() {
        val draft = BookingGallery.review().drafts.first()
        val target = "Johannesburg · Day 3"
        val label = BookingRowText.label(resources, draft, target, Locale.UK)
        assertEquals(
            "$label, near Cape Town: check the stop",
            BookingRowText.spokenLabel(resources, draft, target, Locale.UK, nearStop = "Cape Town"),
        )
        val guessed = draft.copy(flags = draft.flags.copy(duplicate = true, zoneGuessed = true))
        assertEquals(
            "$label, already in the trip, check the time: the time zone was guessed, near Cape Town: check the stop",
            BookingRowText.spokenLabel(resources, guessed, target, Locale.UK, nearStop = "Cape Town"),
        )
        assertEquals(label, BookingRowText.spokenLabel(resources, draft, target, Locale.UK, nearStop = null))
    }
}
