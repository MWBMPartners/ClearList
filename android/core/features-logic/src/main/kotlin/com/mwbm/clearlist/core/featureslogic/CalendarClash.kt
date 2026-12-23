package com.mwbm.clearlist.core.featureslogic

import java.text.Normalizer
import java.util.Locale

// What the calendar already holds at the time of a thing to be added (ARCHITECTURE A9), on
// ios/ClearlistTests/CalendarClashVectors.json for both phones. Times are seconds since 1970; an end is the first moment
// after the event. An all-day day is counted in UTC, as Android keeps one (CalendarDraft.androidBegin).

/** The thing to be added. */
public data class ClashDraft(
    val title: String,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
)

/** An event the calendar holds. */
public data class ClashEvent(
    val id: String,
    val title: String,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
    /** False when it is shown as free. */
    val busy: Boolean = true,
    val declined: Boolean = false,
    val cancelled: Boolean = false,
)

public data class ClashFinding(
    /** The event that is this very thing, if it is there. */
    val already: ClashEvent? = null,
    /** At most [CalendarClash.MOST], the earliest first. */
    val clashes: List<ClashEvent> = emptyList(),
) {
    val isEmpty: Boolean get() = already == null && clashes.isEmpty()
}

public object CalendarClash {
    public const val MOST: Int = 3
    private const val DAY = 86_400L

    public fun check(
        draft: ClashDraft,
        events: List<ClashEvent>,
    ): ClashFinding {
        val live = events.filter { !it.cancelled && !it.declined }
        val name = name(draft.title)
        val same = if (name.isEmpty()) emptyList() else live.filter { sameStart(draft, it) && name(it.title) == name }
        val clashes =
            if (draft.allDay) {
                emptyList()
            } else {
                (live - same.toSet())
                    .filter { !it.allDay && it.busy && it.end - it.start < DAY && overlaps(draft, it) }
                    .sortedWith(compareBy<ClashEvent> { it.start }.thenBy { name(it.title) }.thenBy { it.id })
                    .take(MOST)
            }
        return ClashFinding(same.minByOrNull { it.id }, clashes)
    }

    private fun sameStart(
        draft: ClashDraft,
        event: ClashEvent,
    ): Boolean =
        event.allDay == draft.allDay &&
            if (draft.allDay) Math.floorDiv(event.start, DAY) == Math.floorDiv(draft.start, DAY) else event.start == draft.start

    private fun overlaps(
        draft: ClashDraft,
        event: ClashEvent,
    ): Boolean =
        if (event.end <= event.start) {
            event.start >= draft.start && event.start < draft.end
        } else {
            event.start < draft.end && event.end > draft.start
        }

    /**
     * A name with its spaces, punctuation, accents and capitals aside. Only the accents of Latin, Greek and Cyrillic are
     * dropped: elsewhere a mark is often a vowel.
     */
    private fun name(title: String): String {
        val text = Normalizer.normalize(title, Normalizer.Form.NFKD).lowercase(Locale.ROOT)
        val kept = StringBuilder()
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            index += Character.charCount(point)
            val type = Character.getType(point).toByte()
            val vowel =
                (type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK) && point !in 0x0300..0x036F
            if (Character.isLetterOrDigit(point) || vowel) kept.appendCodePoint(point)
        }
        return kept.toString()
    }
}
