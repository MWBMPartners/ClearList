package com.mwbm.clearlist.feature.trip

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BookingKind
import com.mwbm.clearlist.core.featureslogic.BookingTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Locale

/** iOS BookingImportTests `rowSymbols` and `rowWordsNameTheTargetTheTimeAndTheEndpointsClock`, over the gallery's "Spring tour" review. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB")
class BookingRowWordsPortTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun `row symbols`() {
        assertEquals(
            listOf(
                "airplane",
                "tram.fill",
                "bus.fill",
                "ferry.fill",
                "bed.double.fill",
                "car.fill",
                "ticket.fill",
                "fork.knife",
                "calendar",
            ),
            BookingKind.entries.map(::kindSymbol),
        )
    }

    @Test
    fun `row words name the target the time and the endpoints clock`() {
        val review = BookingGallery.review()
        val choices = review.choices
        val tripName = choices.firstOrNull()?.name ?: "Trip"
        assertTrue(review.drafts.isNotEmpty())
        for (draft in review.drafts) {
            val target = BookingRowText.targetLine(resources, draft, choices, tripName)
            if (draft.dayDate == null) {
                assertTrue(target, target.endsWith(" · Ideas") || target.endsWith("not in a stop"))
            } else if (draft.target != BookingTarget.NotInStop) {
                assertTrue(target, target.contains(" · Day "))
            }
            val label = BookingRowText.label(resources, draft, target, Locale.UK)
            assertTrue(label, label.startsWith(draft.name) && label.endsWith("goes to $target"))
        }
    }
}
