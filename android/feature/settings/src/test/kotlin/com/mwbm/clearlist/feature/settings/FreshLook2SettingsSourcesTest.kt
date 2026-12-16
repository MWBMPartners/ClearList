package com.mwbm.clearlist.feature.settings

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Fresh look 2 (settings): FL2-T4's selected ticks read on their colour, FL2-X1's calendar refusal says what to do, and
 * FL2-X11's points figure follows the reader's locale.
 */
class FreshLook2SettingsSourcesTest {
    private fun kotlin(name: String) = File("src/main/kotlin/com/mwbm/clearlist/feature/settings/$name").readText()

    @Test
    fun `a selected colour's tick reads on the colour`() {
        assertTrue("Color(hex: item.hex).textOnFill(in: environment)" in IosSources.swift("ViewsHouseholdView.swift"))
        assertTrue("Color(hex: hex).textOnFill(in: environment)" in IosSources.swift("ViewsSettingsView.swift"))
        assertTrue("Contrast.textOn(fill)" in kotlin("Household.kt"))
        assertTrue("Contrast.textOn(fill)" in kotlin("Controls.kt"))
    }

    @Test
    fun `Calendar Scanning without calendar access says so and offers Settings`() {
        val ios = IosSources.swift("ViewsSettingsView.swift")
        assertTrue("calendarRefused = travelDetectionEnabled && !travelService.hasCalendarAccess()" in ios)
        assertTrue("Text(\"Turn on Calendars for ClearList in Settings to scan.\")" in ios)
        assertTrue("Button(\"Open Settings\")" in ios)
        val android = kotlin("SettingsSections.kt")
        assertTrue("state.isOn(AppSetting.TRAVEL_DETECTION_ENABLED) && !calendarAccess" in android)
        assertTrue("R.string.settings_calendar_off" in android && "R.string.settings_calendar_open_settings" in android)
    }

    @Test
    fun `the points figure is formatted for the reader`() {
        val ios = IosSources.swift("ViewsLoyaltyCardsView.swift")
        assertTrue("card.pointsPerPound.formatted(.number.precision(.fractionLength(1)))" in ios)
    }
}
