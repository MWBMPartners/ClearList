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
}
