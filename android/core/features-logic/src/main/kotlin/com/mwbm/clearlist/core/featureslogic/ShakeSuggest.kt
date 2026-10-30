package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import java.time.Instant
import java.time.ZoneId
import kotlin.math.sqrt

/**
 * A shake, from Android's accelerometer (iOS's `motionShake` event, which UIKit raises for the app,
 * UtilitiesExtensions.swift:179-197; Android has no such event). Each [reading] is the whole acceleration, gravity
 * included: when it passes [THRESHOLD_G] (≈2.7 g) it's a swing, and two swings starting within [SWINGS_WITHIN_MILLIS]
 * are a shake, as a phone shaken to and fro swings past it twice a stroke; one jolt (the phone set down hard) isn't.
 * After a shake, swings in the next [SLOP_MILLIS] don't count, so a shake kept up counts again only every half second.
 * Use from one thread.
 */
public class ShakeDetector {
    public companion object {
        /** How hard a swing must be, in g (the common Android shake detector's 2.7). */
        public const val THRESHOLD_G: Double = 2.7

        /** Two swings starting this close together are a shake. */
        public const val SWINGS_WITHIN_MILLIS: Long = 1_000

        /** After a shake, swings this soon after it don't count. */
        public const val SLOP_MILLIS: Long = 500

        /** Android's `SensorManager.STANDARD_GRAVITY`, m/s². */
        public const val STANDARD_GRAVITY: Double = 9.80665
    }

    /** The last reading was past the threshold: a swing lasts until the acceleration drops back under it. */
    private var swinging = false
    private var lastSwing: Long? = null
    private var lastShake: Long? = null

    /** One accelerometer reading at [millis] ([x], [y], [z] in m/s², gravity included); true when it makes a shake. */
    public fun reading(
        millis: Long,
        x: Float,
        y: Float,
        z: Float,
    ): Boolean {
        val g = sqrt(x.toDouble() * x + y.toDouble() * y + z.toDouble() * z) / STANDARD_GRAVITY
        val wasSwinging = swinging
        swinging = g > THRESHOLD_G
        if (!swinging || wasSwinging) return false
        // A swing starts now.
        if (lastShake?.let { millis - it < SLOP_MILLIS } == true) return false
        val previous = lastSwing
        if (previous != null && millis - previous <= SWINGS_WITHIN_MILLIS) {
            lastShake = millis
            lastSwing = null
            return true
        }
        lastSwing = millis
        return false
    }
}

/**
 * "Forgotten something? 🤔" after a shake on a grocery list (iOS `ListDetailView.handleShake`, the sheet's `onDismiss`,
 * ViewsListDetailView.swift:550-571, :1614-1652, and `ShakeSuggestion`, ViewsShakeSuggestSheet.swift).
 */
public object ShakeSuggest {
    /** A chip: its name, the emoji and aisle it's added with, and whether it has been added from this sheet. */
    public data class Suggestion(
        val name: String,
        val emoji: String,
        val category: AisleCategory,
        val isAdded: Boolean = false,
    )

    /** The sheet: its chips, and whether they come from the person's purchases ("Based on your past purchases"). */
    public data class Sheet(
        val suggestions: List<Suggestion>,
        val isPersonalized: Boolean,
    ) {
        /** What the button counts ("Done · 2 added"). */
        val addedCount: Int get() = suggestions.count { it.isAdded }

        /**
         * The chip at [index] marked added, with the sheet as it is then (iOS `ShakeSuggestion.markAdded`); null when
         * there's no such chip or it was added already, so a second tap adds nothing.
         */
        public fun markingAdded(index: Int): Pair<Sheet, Suggestion>? {
            val chip = suggestions.getOrNull(index)?.takeIf { !it.isAdded } ?: return null
            val added = chip.copy(isAdded = true)
            return copy(suggestions = suggestions.toMutableList().also { it[index] = added }) to added
        }
    }

    /** Seconds before another shake counts. */
    public const val COOLDOWN_SECONDS: Double = 10.0

    /** ... once [DISMISSALS_FOR_LONG_COOLDOWN] sheets in a row were dismissed without adding anything. */
    public const val LONG_COOLDOWN_SECONDS: Double = 60.0
    public const val DISMISSALS_FOR_LONG_COOLDOWN: Int = 3

    /**
     * Whether a shake at [now] is too soon after the last one that counted ([lastTrigger]; both in seconds since 1970,
     * as iOS stores `clearlist.shakeLastTrigger`): 10 s, or 60 s after three dismissals without adding.
     */
    public fun isCoolingDown(
        now: Double,
        lastTrigger: Double,
        dismissedWithoutAdding: Int,
    ): Boolean {
        val cooldown = if (dismissedWithoutAdding >= DISMISSALS_FOR_LONG_COOLDOWN) LONG_COOLDOWN_SECONDS else COOLDOWN_SECONDS
        return now - lastTrigger < cooldown
    }

    /**
     * What to suggest for a list holding [listItemNames] (ticked ones too): the person's usual buys not on it
     * ([PurchaseHistory.suggestedItems]: twice or more in eight weeks, at most five), capitalised, each with the emoji
     * and aisle it would be added with; without any, the commonly forgotten not on it (by lowercased name, as iOS
     * compares them). Null when there's nothing to suggest: no sheet.
     */
    public fun sheet(
        listItemNames: List<String>,
        records: List<PurchaseRecord>,
        remembered: Map<String, String>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Sheet? {
        val onList = listItemNames.map { it.lowercase() }.toSet()
        val usual = PurchaseHistory.suggestedItems(onList, records, now, zone)
        if (usual.isNotEmpty()) {
            return Sheet(
                usual.map { name ->
                    val (emoji, category) = EmojiMemory.listItemStyle(name, remembered, null)
                    Suggestion(PurchaseHistory.displayName(name), emoji, category)
                },
                isPersonalized = true,
            )
        }
        val forgotten =
            PurchaseHistory.commonlyForgotten
                .filter { (name) -> name.lowercase() !in onList }
                .map { (name, emoji, category) -> Suggestion(name, emoji, category) }
        return forgotten.takeIf { it.isNotEmpty() }?.let { Sheet(it, isPersonalized = false) }
    }

    /** The sheet's dismissal: none added counts one more dismissal without adding; anything added starts again. */
    public fun dismissedWithoutAdding(
        added: Int,
        before: Int,
    ): Int = if (added == 0) before + 1 else 0
}
