package com.mwbm.clearlist.feature.trip

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BookingChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Locale

/** iOS `BookingImportTests.aDraftWithoutADayReadsNoDate`: a plan row with no day reads "No date" and goes to its stop's Ideas. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB")
class BookingRowTextPortTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun aDraftWithoutADayReadsNoDate() {
        val draft =
            BookingGallery
                .review()
                .drafts
                .first()
                .copy(dayDate = null)
        assertTrue(BookingRowText.detailLine(resources, draft, Locale.UK).startsWith("No date"))
        assertEquals(
            "London · Ideas",
            BookingRowText.targetLine(resources, draft, listOf(BookingChoice(draft.target, "London", "Europe/London", null, null)), "Trip"),
        )
    }
}
