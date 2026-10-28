package com.mwbm.clearlist.core.designsystem.component

import com.mwbm.clearlist.core.designsystem.iosSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Sheet detents against the iOS 26 sheets measured on the simulators, and where a released sheet settles. */
class SheetGeometryTest {
    /**
     * The Event sheet (`[.medium, .large]`) at its medium detent on three iPhones (points; top safe area, screen
     * height, measured top edge): docs/ios-reference/components/event-native-light.png (17 Pro) and
     * event-native-light-iphone16e.png and -iphone17promax.png, launched as tools/capture_ios_components.sh does.
     */
    @Test
    fun `medium sits where iOS 26 puts it on each iPhone`() {
        val measured =
            listOf(
                Triple(47f, 844f, 393.7f), // iPhone 16e
                Triple(62f, 874f, 415.1f), // iPhone 17 Pro
                Triple(62f, 956f, 451.0f), // iPhone 17 Pro Max
            )
        for ((safeTop, height, top) in measured) {
            assertEquals("$height pt", top, SheetGeometry(height, safeTop).top(SheetDetent.Medium), 1f)
        }
    }

    @Test
    fun `large reaches the safe area and fractions are shares of it`() {
        val geometry = SheetGeometry(height = 874f, topInset = 62f)
        assertEquals(62f, geometry.top(SheetDetent.Large), 0f)
        // New List's .fraction(0.68): 68% of the 812 pt below the safe area.
        assertEquals(874f - 812f * 0.68f, geometry.top(SheetDetent.Fraction(0.68f)), 0.01f)
        assertEquals(62f, geometry.top(SheetDetent.Fraction(1f)), 0.01f)
        assertThrows(IllegalArgumentException::class.java) { SheetDetent.Fraction(0f) }
        assertThrows(IllegalArgumentException::class.java) { SheetDetent.Fraction(1.2f) }
        assertEquals(
            listOf(SheetDetent.Large, SheetDetent.Fraction(0.68f), SheetDetent.Medium),
            geometry.tops(listOf(SheetDetent.Medium, SheetDetent.Large, SheetDetent.Fraction(0.68f))).map { it.first },
        )
    }

    @Test
    fun `a released sheet settles at the detent its momentum reaches`() {
        val geometry = SheetGeometry(height = 1000f, topInset = 0f)
        val detents = listOf(SheetDetent.Medium, SheetDetent.Large)
        val medium = geometry.top(SheetDetent.Medium)
        // Let go still: the nearest detent.
        assertEquals(SheetDetent.Large, geometry.settle(100f, 0f, detents, dismissible = true))
        assertEquals(SheetDetent.Medium, geometry.settle(medium - 50f, 0f, detents, dismissible = true))
        // A flick upwards from just above medium carries it to large: momentum adds 99 ms of its speed.
        assertEquals(-297f, geometry.project(-3000f), 0.5f)
        assertEquals(SheetDetent.Large, geometry.settle(medium - 50f, -3000f, detents, dismissible = true))
        // Dragged down past halfway between medium and the bottom: dismissed.
        val halfway = medium + (1000f - medium) / 2
        assertNull(geometry.settle(halfway + 1f, 0f, detents, dismissible = true))
        assertEquals(SheetDetent.Medium, geometry.settle(halfway - 1f, 0f, detents, dismissible = true))
        // A downward flick from medium dismisses; a sheet that can't be dismissed goes back to medium instead.
        assertNull(geometry.settle(medium, 3000f, detents, dismissible = true))
        assertEquals(SheetDetent.Medium, geometry.settle(medium, 3000f, detents, dismissible = false))
        assertEquals(SheetDetent.Medium, geometry.settle(990f, 0f, detents, dismissible = false))
    }

    /** Every detent the iOS app asks for can be drawn here (inventory §1.2). */
    @Test
    fun `every iOS presentation detent has an Android detent`() {
        val sources = iosSource("Clearlist/").walk().filter { it.extension == "swift" }.toList()
        val used =
            sources
                .flatMap { file -> Regex("""\.presentationDetents\(\[(.*?)]\)""").findAll(file.readText()).map { it.groupValues[1] } }
                .flatMap { it.split(",").map(String::trim) }
                .toSet()
        assertEquals(setOf(".medium", ".large", ".fraction(0.68)"), used)
        for (swift in used) {
            val detent =
                when {
                    swift == ".medium" -> SheetDetent.Medium
                    swift == ".large" -> SheetDetent.Large
                    else -> SheetDetent.Fraction(Regex("""\.fraction\(([\d.]+)\)""").find(swift)!!.groupValues[1].toFloat())
                }
            SheetGeometry(874f, 62f).top(detent)
        }
    }
}
