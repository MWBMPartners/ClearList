package com.mwbm.clearlist.core.featureslogic

/**
 * Settings ▸ Learned Shopping Routes' rows (iOS `SettingsView.learnedLayoutsSection`, ViewsSettingsView.swift:465-536):
 * each route learned on this device by its store, capitalised as Foundation's `capitalized` writes it ("sainsbury's"
 * is "Sainsbury's"), with its trips and a badge of its confidence, in the order given (most recently updated first).
 */
public object LearnedRoutes {
    /** The confidence badge's colour (iOS `confidenceBadge`): green from 80%, orange from 60%, else red. */
    public enum class Badge {
        GREEN,
        ORANGE,
        RED,
    }

    public data class Row(
        /** As stored, trimmed and lower-cased: what Reset forgets. */
        val storeName: String,
        /** The store as the row and the Reset alert name it. */
        val title: String,
        val tripCount: Int,
        val percent: Int,
        val badge: Badge,
    )

    public fun rows(layouts: List<LearnedStoreLayout>): List<Row> =
        layouts.map { layout ->
            Row(
                storeName = layout.storeName,
                title = AnalyticsText.capitalized(layout.storeName),
                tripCount = layout.tripCount,
                percent = confidencePercent(layout.confidence),
                badge = badge(layout.confidence),
            )
        }

    /**
     * A synced confidence as a whole percentage (iOS `SettingsView.confidencePercent`): NaN and infinity read 0,
     * anything else is held to 0–100% and rounded half away from zero, as Swift's `rounded()` (never negative here, so
     * `Math.round`'s half up is the same).
     */
    public fun confidencePercent(confidence: Double): Int {
        if (!confidence.isFinite()) return 0
        return Math.round(confidence.coerceIn(0.0, 1.0) * 100).toInt()
    }

    /** iOS compares the stored value, not the percentage: NaN is red, infinity green. */
    public fun badge(confidence: Double): Badge =
        when {
            confidence >= GREEN_FROM -> Badge.GREEN
            confidence >= ORANGE_FROM -> Badge.ORANGE
            else -> Badge.RED
        }

    private const val GREEN_FROM = 0.8
    private const val ORANGE_FROM = 0.6
}
