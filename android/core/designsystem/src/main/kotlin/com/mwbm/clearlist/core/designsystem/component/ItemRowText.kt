package com.mwbm.clearlist.core.designsystem.component

import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import java.text.BreakIterator
import java.time.Duration
import java.time.Instant

/**
 * What an item's row says under its name (iOS `ItemRow.secondLine`, ViewsComponentsItemRow.swift:156-203): at most
 * one line, chosen in this order.
 */
public sealed interface ItemSecondLine {
    /** Whose it is: their avatar and name ("Yours" for the user's own), then "· Due …" if it has a date. */
    public data class Assignee(
        val person: AssignablePerson,
        val dueText: String?,
        val isOverdue: Boolean,
    ) : ItemSecondLine

    /** A due date (with a clock) and/or "💬 note". */
    public data class DueAndNote(
        val dueText: String?,
        val isOverdue: Boolean,
        val note: String,
    ) : ItemSecondLine

    /** The recipe it came from, with a fork and knife. */
    public data class Recipe(
        val name: String,
    ) : ItemSecondLine

    /** "Collected by {name}". */
    public data class CollectedBy(
        val name: String,
    ) : ItemSecondLine

    /** On a shared list outside Compact: "Added 5 min ago by Sam" (iOS `ItemAttribution.addedText`). */
    public data class Added(
        val text: String,
    ) : ItemSecondLine

    public companion object {
        /**
         * The line for an item, or null when there's nothing to say. [dueText] is `DueText.text(due)` and
         * [isOverdue] whether the date has passed; [addedText] is `ItemAttribution.addedText(…)`.
         */
        public fun of(
            style: ClearlistStyle,
            isChecked: Boolean,
            assignee: AssignablePerson? = null,
            dueText: String? = null,
            isOverdue: Boolean = false,
            notes: String? = null,
            recipeSource: String? = null,
            checkedBy: String? = null,
            isShared: Boolean = false,
            addedText: String? = null,
        ): ItemSecondLine? {
            val note = notes?.let(SwiftText::trimmed).orEmpty()
            return when {
                assignee != null && !isChecked -> Assignee(assignee, dueText, isOverdue)
                !isChecked && (dueText != null || note.isNotEmpty()) -> DueAndNote(dueText, isOverdue, note)
                !isChecked && recipeSource != null -> Recipe(recipeSource)
                isChecked && checkedBy != null -> CollectedBy(checkedBy)
                isShared && !isChecked && style != ClearlistStyle.COMPACT && addedText != null -> Added(addedText)
                else -> null
            }
        }
    }
}

/** The short texts an item row sets (iOS `ItemRow`, ViewsComponentsItemRow.swift:136-152). */
public object ItemRowText {
    /** "51m", "3h", "2d", "5w": whole minutes, hours, days or weeks since [date]; at least "1m". */
    public fun shortAge(
        date: Instant,
        now: Instant = Instant.now(),
    ): String {
        // Swift's Int(seconds / 60) truncates toward zero; a date in the future counts as now.
        val minutes = maxOf(0L, Duration.between(date, now).toMillis() / 60_000L)
        return when {
            minutes < 60 -> "${maxOf(1L, minutes)}m"
            minutes < 60 * 24 -> "${minutes / 60}h"
            minutes < 60 * 24 * 7 -> "${minutes / (60 * 24)}d"
            else -> "${minutes / (60 * 24 * 7)}w"
        }
    }

    /**
     * Compact's trailing meta on a shared list: who added it and how long ago ("S · 51m"), or just the age; null
     * on a personal list or once collected.
     */
    public fun compactMeta(
        isShared: Boolean,
        isChecked: Boolean,
        addedBy: String?,
        createdAt: Instant,
        now: Instant = Instant.now(),
    ): String? {
        if (!isShared || isChecked) return null
        val who =
            addedBy
                ?.trim()
                ?.let(::firstGrapheme)
                ?.let { "$it · " }
                .orEmpty()
        return who + shortAge(createdAt, now)
    }

    private fun firstGrapheme(text: String): String? {
        if (text.isEmpty()) return null
        val boundaries = BreakIterator.getCharacterInstance().apply { setText(text) }
        return text.substring(0, boundaries.next())
    }
}
