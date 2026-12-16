package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Fresh look 2 (trips): what iOS did and where Android does the same, so a change on iOS fails here until Android follows.
 * FL2-T4 (the day map's number and tick read on the list's colour), FL2-T11 (an idea chip's name gets two lines), FL2-T10
 * (the include circle is one named switch).
 */
class FreshLook2TripSourcesTest {
    private fun kotlin(name: String) = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/$name").readText()

    @Test
    fun `a day map pin's number and tick use the ink that reads on its colour`() {
        val ios = IosSources.swift("ViewsDayMapSheet.swift")
        assertTrue("let ink = accent.textOnFill(in: environment)" in ios)
        assertTrue(".foregroundStyle(ink)" in ios)
        val android = kotlin("DayMapSheet.kt")
        assertTrue("val ink = Contrast.textOn(accent)" in android)
        assertTrue("Symbol(\"checkmark\", 13f, ink, scales = false)" in android)
    }

    @Test
    fun `an idea chip's name has two lines`() {
        assertTrue("Text(idea.name).lineLimit(2)" in IosSources.swift("ViewsStopAgendaView.swift"))
        assertTrue("maxLines = 2" in kotlin("StopAgendaScreen.kt").substringAfter("idea.name,").substringBefore("overflow"))
    }

    @Test
    fun `the booking review's include circle has one name and its state as the value`() {
        val ios = IosSources.swift("ViewsBookingReviewView.swift")
        assertTrue(".accessibilityLabel(\"Include in Trip\")" in ios)
        assertTrue(".accessibilityValue(draft.included ? \"On\" : \"Off\")" in ios)
        assertTrue(".accessibilityAddTraits(.isToggle)" in ios)
        val android = kotlin("BookingReviewScreen.kt")
        assertTrue("toggleableState = if (draft.included) ToggleableState.On else ToggleableState.Off" in android)
        assertTrue("role = Role.Switch" in android)
    }
}
