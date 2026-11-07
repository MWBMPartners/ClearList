package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** Settings ▸ Learned Shopping Routes' rows (iOS `SettingsView`, ViewsSettingsView.swift:465-536). */
class LearnedRoutesTest {
    private fun layout(
        store: String,
        confidence: Double,
        trips: Int = 3,
    ) = LearnedStoreLayout(store, listOf("produce", "dairy"), confidence, trips, Instant.parse("2026-10-28T09:00:00Z"))

    /** iOS Round2AppShellTests `learnedRouteConfidenceNeverTrapsOnSyncedValues`. */
    @Test
    fun `learned route confidence never traps on synced values`() {
        assertEquals(0, LearnedRoutes.confidencePercent(Double.NaN))
        assertEquals(0, LearnedRoutes.confidencePercent(Double.POSITIVE_INFINITY))
        assertEquals(0, LearnedRoutes.confidencePercent(-3.0))
        assertEquals(100, LearnedRoutes.confidencePercent(7.0))
        assertEquals(56, LearnedRoutes.confidencePercent(0.555))
    }

    @Test
    fun `a half percent rounds away from zero, as Swift's rounded() does`() {
        assertEquals(13, LearnedRoutes.confidencePercent(0.125))
        assertEquals(1, LearnedRoutes.confidencePercent(0.005))
        assertEquals(0, LearnedRoutes.confidencePercent(0.004))
        assertEquals(67, LearnedRoutes.confidencePercent(2.0 / 3))
        assertEquals(0, LearnedRoutes.confidencePercent(Double.NEGATIVE_INFINITY))
    }

    @Test
    fun `the badge is green from 80 percent, orange from 60, else red, on the stored value`() {
        assertEquals(LearnedRoutes.Badge.GREEN, LearnedRoutes.badge(0.8))
        assertEquals(LearnedRoutes.Badge.ORANGE, LearnedRoutes.badge(0.7999))
        assertEquals(LearnedRoutes.Badge.ORANGE, LearnedRoutes.badge(0.6))
        assertEquals(LearnedRoutes.Badge.RED, LearnedRoutes.badge(0.5999))
        // 0.795 shows "80%" but stays orange, as iOS compares the confidence itself.
        assertEquals(80, LearnedRoutes.confidencePercent(0.795))
        assertEquals(LearnedRoutes.Badge.ORANGE, LearnedRoutes.badge(0.795))
        assertEquals(LearnedRoutes.Badge.RED, LearnedRoutes.badge(Double.NaN))
        assertEquals(LearnedRoutes.Badge.GREEN, LearnedRoutes.badge(Double.POSITIVE_INFINITY))
    }

    /** Foundation's answers, from `swift -e 'print("sainsbury's".capitalized)'` and so on (macOS 26). */
    @Test
    fun `rows keep their order and name the store as Foundation capitalises it`() {
        val rows =
            LearnedRoutes.rows(
                listOf(
                    layout("tesco extra", 0.92, trips = 8),
                    layout("sainsbury's", 0.67, trips = 4),
                    layout("m&s", 0.45),
                    layout("co-op", 0.3),
                ),
            )
        assertEquals(listOf("Tesco Extra", "Sainsbury's", "M&S", "Co-Op"), rows.map { it.title })
        assertEquals(listOf("tesco extra", "sainsbury's", "m&s", "co-op"), rows.map { it.storeName })
        assertEquals(listOf(8, 4, 3, 3), rows.map { it.tripCount })
        assertEquals(listOf(92, 67, 45, 30), rows.map { it.percent })
        assertEquals(
            listOf(LearnedRoutes.Badge.GREEN, LearnedRoutes.Badge.ORANGE, LearnedRoutes.Badge.RED, LearnedRoutes.Badge.RED),
            rows.map { it.badge },
        )
    }
}
