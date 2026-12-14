package com.mwbm.clearlist.core.designsystem.component

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Shopping Mode's swipe-to-confirm (iOS `SwipeableShoppingRow`, ViewsComponentsSwipeableRow.swift): swipe right to
 * collect an item, left to put a collected one back. Distances are in dp.
 */
public object SwipeToConfirm {
    /** How far a swipe must go to count (`checkThreshold`, `uncheckThreshold`). */
    public const val THRESHOLD: Float = 80f

    /** The finger must move this far before the row follows (`DragGesture(minimumDistance: 20)`). */
    public const val MIN_DISTANCE: Float = 20f

    /** A confirmed row slides this far off before it resets. */
    public const val SLIDE_OUT: Float = 500f

    /** The change is reported this long after the slide starts, and the row resets after [RESET_MILLIS]. */
    public const val CONFIRM_MILLIS: Long = 150
    public const val RESET_MILLIS: Long = 450

    /** What a swipe let go at [offset] does. */
    public enum class Outcome { COLLECT, UNCOLLECT, CANCEL }

    /** The row's offset for a drag of [translation]: only rightwards to collect, only leftwards to put back. */
    public fun offset(
        isChecked: Boolean,
        translation: Float,
    ): Float = if (isChecked) min(0f, translation) else max(0f, translation)

    public fun outcome(
        isChecked: Boolean,
        offset: Float,
    ): Outcome =
        when {
            !isChecked && offset >= THRESHOLD -> Outcome.COLLECT
            isChecked && offset <= -THRESHOLD -> Outcome.UNCOLLECT
            else -> Outcome.CANCEL
        }

    /** Whether the revealed background says "Collect" or "Uncollect" yet: the swipe has gone far enough. */
    public fun showsLabel(
        isChecked: Boolean,
        offset: Float,
    ): Boolean = outcome(isChecked, offset) != Outcome.CANCEL
}

/**
 * Where a row with swipe actions (SwiftUI `.swipeActions`) comes to rest. Offsets are in pixels, positive when the
 * leading actions show. UIKit doesn't publish its thresholds; these are chosen to behave like it: let go past half
 * the buttons' width (allowing for momentum) and they stay open; drag past [FULL_SWIPE_FRACTION] of the row (and well
 * past the buttons) and the first action runs.
 */
public class SwipeActionsGeometry(
    /** The row's width. */
    public val rowWidth: Float,
    /** The leading and trailing buttons' total widths (0 for a side without actions). */
    public val leadingWidth: Float,
    public val trailingWidth: Float,
    /** Past the buttons, a full swipe needs this much more. */
    public val fullSwipeMargin: Float,
    public val allowsFullSwipeLeading: Boolean = true,
    public val allowsFullSwipeTrailing: Boolean = true,
) {
    /** Where the row may be dragged: as far as its width, on sides that have actions. */
    public fun clamp(offset: Float): Float =
        offset.coerceIn(
            if (trailingWidth >
                0f
            ) {
                -rowWidth
            } else {
                0f
            },
            if (leadingWidth > 0f) rowWidth else 0f,
        )

    /** Whether letting go at [offset] runs the first action on that side. */
    public fun isFullSwipe(offset: Float): Boolean =
        when {
            offset > 0f -> allowsFullSwipeLeading && offset >= fullSwipeDistance(leadingWidth)
            offset < 0f -> allowsFullSwipeTrailing && -offset >= fullSwipeDistance(trailingWidth)
            else -> false
        }

    private fun fullSwipeDistance(buttons: Float): Float = max(rowWidth * FULL_SWIPE_FRACTION, buttons + fullSwipeMargin)

    /** Where the row rests when let go at [offset] moving at [velocity] (px/s), unless [isFullSwipe]. */
    public fun restingOffset(
        offset: Float,
        velocity: Float,
    ): Float {
        val projected = offset + velocity * MOMENTUM_SECONDS
        return when {
            offset > 0f && leadingWidth > 0f && projected >= leadingWidth / 2 -> leadingWidth
            offset < 0f && trailingWidth > 0f && -projected >= trailingWidth / 2 -> -trailingWidth
            else -> 0f
        }
    }

    /**
     * Each revealed button's width on one side when the row is at [offset], for [count] buttons of one width: shared
     * out evenly while opening (and stretching), or the first button across the whole gap once a full swipe is armed.
     */
    public fun buttonWidths(
        offset: Float,
        count: Int,
    ): List<Float> = buttonWidths(offset, List(count) { 1f })

    /**
     * Each revealed button's width on one side when the row is at [offset], for buttons [natural] wide when open (a
     * long label makes a wider button): shared out in those proportions while opening (and stretching), or the first
     * button across the whole gap once a full swipe is armed.
     */
    public fun buttonWidths(
        offset: Float,
        natural: List<Float>,
    ): List<Float> {
        if (natural.isEmpty()) return emptyList()
        val revealed = abs(offset)
        if (isFullSwipe(offset)) return listOf(revealed) + List(natural.size - 1) { 0f }
        val total = natural.sum()
        if (total <= 0f) return List(natural.size) { revealed / natural.size }
        return natural.map { revealed * it / total }
    }

    public companion object {
        /** A full swipe needs at least this share of the row. */
        public const val FULL_SWIPE_FRACTION: Float = 0.55f

        /** A flick carries the row this many seconds of its speed further. */
        public const val MOMENTUM_SECONDS: Float = 0.1f
    }
}
