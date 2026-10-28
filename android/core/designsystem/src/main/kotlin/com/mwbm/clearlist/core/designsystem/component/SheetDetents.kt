package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.runtime.Immutable
import kotlin.math.abs

/**
 * The heights a sheet rests at (SwiftUI `presentationDetents`): the app uses `[.medium]`, `[.medium, .large]`,
 * `[.large]` and New List's `[.fraction(0.68), .large]` (inventory §1.2).
 */
public sealed interface SheetDetent {
    /** About half the screen. */
    public data object Medium : SheetDetent

    /** Up to the status bar. */
    public data object Large : SheetDetent

    /** [fraction] of the large detent's height. */
    @Immutable
    public data class Fraction(
        val fraction: Float,
    ) : SheetDetent {
        init {
            require(fraction > 0f && fraction <= 1f) { "a detent fraction is in (0, 1]: $fraction" }
        }
    }
}

/**
 * Where a sheet's top edge sits for each detent, and where it settles when let go, in pixels from the top of the
 * window. The geometry is the iOS 26 sheet's, measured on the iPhone 16e, 17 Pro and 17 Pro Max simulators
 * (docs/ios-reference/components/event-*.png): a medium sheet's top sits 43.5% of the way from the top safe area to
 * the bottom of the screen (393.7 of 844 pt on the 16e with a 47 pt safe area, 415 of 874 and 451 of 956 with
 * 62 pt), and the large sheet's at the safe area itself. Below large, sheets float 8 pt in from the sides and the
 * bottom; at large they reach the edges.
 *
 * @param height the window's height.
 * @param topInset the status bar's height (the top safe area).
 */
@Immutable
public class SheetGeometry(
    public val height: Float,
    public val topInset: Float,
) {
    /** The large detent's height: from the safe area to the bottom of the window. */
    public val largeHeight: Float get() = height - topInset

    /** The top edge for [detent]. */
    public fun top(detent: SheetDetent): Float =
        when (detent) {
            SheetDetent.Large -> topInset
            SheetDetent.Medium -> topInset + largeHeight * MEDIUM_TOP
            is SheetDetent.Fraction -> height - largeHeight * detent.fraction
        }

    /** Every detent's top edge, highest first. */
    public fun tops(detents: List<SheetDetent>): List<Pair<SheetDetent, Float>> = detents.map { it to top(it) }.sortedBy { it.second }

    /**
     * Where a sheet let go at [top] while moving at [velocity] (pixels per second, positive downwards) comes to
     * rest: the detent nearest to where its momentum would carry it, or null to dismiss when that's nearer the
     * bottom of the window than any detent (and [dismissible]).
     */
    public fun settle(
        top: Float,
        velocity: Float,
        detents: List<SheetDetent>,
        dismissible: Boolean,
    ): SheetDetent? {
        val projected = top + project(velocity)
        val nearest = detents.minBy { abs(top(it) - projected) }
        if (!dismissible) return nearest
        val lowest = detents.maxOf { top(it) }
        // Dismiss once the momentum carries it past halfway from the lowest detent to the bottom.
        return if (projected > lowest + (height - lowest) / 2) null else nearest
    }

    /**
     * How far momentum carries a sheet let go at [velocity]: the projection Apple describes for its gestures
     * (`velocity × rate / (1 − rate)` per millisecond, WWDC 2018 "Designing Fluid Interfaces") at
     * `UIScrollView`'s fast rate. UIKit doesn't publish what its sheets use, so this is chosen, not measured.
     */
    public fun project(velocity: Float): Float = velocity / 1000f * DECELERATION / (1 - DECELERATION)

    public companion object {
        /** Measured: a medium sheet's top as a share of the large detent's height below the safe area. */
        public const val MEDIUM_TOP: Float = 0.435f

        /** `UIScrollView.DecelerationRate.fast`. */
        public const val DECELERATION: Float = 0.99f
    }
}
