package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The counts and facts a Lists-screen row shows (iOS `HomeListRow`'s `Summary`, ViewsComponentsListCard.swift:228-272).
 * The screen words them from its strings; this decides which words.
 */
public data class HomeRowSummary(
    val list: ClearList,
    val total: Int,
    val checked: Int,
    /** Open items given to the user ("2 yours"). */
    val yours: Int,
    /** The first other member's display name on a shared list, if known (iOS `otherMember`). */
    val otherMember: String?,
) {
    val remaining: Int get() = maxOf(0, total - checked)

    val progress: Double get() = if (total > 0) checked.toDouble() / total else 0.0

    /** iOS also counts a legacy CloudKit share, which Android never had. */
    val isShared: Boolean get() = list.isSharedRemotely

    /** "to get", "to do" or "left", by what the list is for. */
    val verb: Verb get() =
        when (list.listType) {
            ListType.TODO -> Verb.TO_DO
            ListType.GENERAL -> Verb.LEFT
            else -> Verb.TO_GET
        }

    /** What Tint's line says ("1 to get · with Aleesha", "Nothing yet", "All done"). */
    val tintLine: Line get() =
        when {
            total == 0 -> Line.NOTHING_YET
            remaining == 0 -> Line.ALL_DONE
            else -> Line.REMAINING
        }

    /** What Soft's pinned card says ("1 item · shared", "Empty", "All done"). */
    val softLine: Line get() =
        when {
            total == 0 -> Line.EMPTY
            remaining == 0 -> Line.ALL_DONE
            else -> Line.REMAINING
        }

    public enum class Verb { TO_GET, TO_DO, LEFT }

    public enum class Line { NOTHING_YET, EMPTY, ALL_DONE, REMAINING }

    public companion object {
        public fun of(
            list: ClearList,
            stats: ListStats,
            yours: Int,
            otherMember: String?,
        ): HomeRowSummary =
            // Crossed-out items aren't counted (design §7, list cards).
            HomeRowSummary(list, stats.countedCount, stats.checkedCount, yours, otherMember)

        /**
         * The first member of a shared list who isn't the user, by display name (iOS `otherMember`: the first such
         * member's name, nil when that member has none, the rest not looked at). Ids compare ignoring case.
         */
        public fun otherMember(
            members: List<ListMember>,
            myUserId: String?,
        ): String? {
            val me = myUserId.orEmpty().lowercase()
            return members.firstOrNull { it.userId.lowercase() != me }?.displayName
        }
    }
}

/**
 * How long ago a date was, as iOS's `RelativeDateTimeFormatter` (`localizedString(for:relativeTo:)`, used by
 * `Date.relativeFormatted`) chooses it: the calendar difference in the device's zone in years, months, weeks, days,
 * hours, minutes and seconds, of which the largest unit that isn't zero is shown, truncated ("1 hr ago" for 1 h 51 min,
 * "6 days ago" across a clock change that makes 7 × 24 h six days and 23 hours). A date in the future is "in …"; the
 * same moment is "in 0 sec.", as on iOS. The screen words it with ICU's short style, Apple's `.abbreviated`.
 */
public data class RelativeAge(
    val unit: Field,
    /** Negative in the past, as Foundation's date components are. */
    val amount: Long,
) {
    public enum class Field { YEAR, MONTH, WEEK, DAY, HOUR, MINUTE, SECOND }

    public val isPast: Boolean get() = amount < 0

    public companion object {
        public fun of(
            date: Instant,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): RelativeAge {
            var from: ZonedDateTime = now.atZone(zone)
            val to: ZonedDateTime = date.atZone(zone)
            // Foundation's dateComponents(_:from:to:): each unit in turn, the remainder carried to the next.
            val units =
                listOf(
                    Field.YEAR to ChronoUnit.YEARS,
                    Field.MONTH to ChronoUnit.MONTHS,
                    Field.WEEK to ChronoUnit.WEEKS,
                    Field.DAY to ChronoUnit.DAYS,
                    Field.HOUR to ChronoUnit.HOURS,
                    Field.MINUTE to ChronoUnit.MINUTES,
                    Field.SECOND to ChronoUnit.SECONDS,
                )
            for ((field, chrono) in units) {
                val amount = from.until(to, chrono)
                if (amount != 0L) return RelativeAge(field, amount)
                from = from.plus(amount, chrono)
            }
            return RelativeAge(Field.SECOND, 0)
        }
    }
}

/** Soft's time-of-day greeting (iOS `HomeView.heroGreeting`, ViewsHomeView.swift:686-693). */
public enum class Greeting {
    MORNING,
    AFTERNOON,
    EVENING,
    NIGHT,
    ;

    public companion object {
        /** 5–11 morning, 12–16 afternoon, 17–21 evening, else night. */
        public fun at(hour: Int): Greeting =
            when (hour) {
                in 5..11 -> MORNING
                in 12..16 -> AFTERNOON
                in 17..21 -> EVENING
                else -> NIGHT
            }
    }
}

/**
 * The cards above Home's lists (iOS `HomeView`, ViewsHomeView.swift:152-174, 444-556): Buy Again for the newest
 * receipt, and the nudge to archive a list finished half an hour ago. (The trip card shows the first pending trip;
 * the receipt-detected card comes with the photo scan, M11.)
 */
public object HomeTopCards {
    /** Buy Again offers only a receipt from the last 30 days. */
    public const val BUY_AGAIN_DAYS: Long = 30

    /** A finished list is offered for archiving after this long. */
    public val NUDGE_AFTER: Duration = 30.minutes

    /** At most this many nudges show. */
    public const val MAX_NUDGES: Int = 2

    /**
     * The receipt Buy Again offers (iOS `recentReceipt` and the card's conditions): the newest receipt, when it is
     * dated within the last 30 calendar days, isn't the one whose card was dismissed ([dismissedId], compared
     * ignoring case: iOS writes upper-case ids), and there is a list it can add to ([primaryWritable]).
     */
    public fun buyAgain(
        latest: Receipt?,
        dismissedId: String,
        primaryWritable: ClearList?,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Receipt? {
        if (latest == null || primaryWritable == null) return null
        val cutoff = now.atZone(zone).minusDays(BUY_AGAIN_DAYS).toInstant()
        if (latest.receiptDate < cutoff) return null
        return latest.takeUnless { it.id.toString().equals(dismissedId, ignoreCase = true) }
    }

    /**
     * The lists to suggest archiving (iOS `completionNudgeLists`): of the shown lists, in order, those that aren't
     * permanent, have items, all of them collected, and were completed at least [NUDGE_AFTER] ago, less any whose
     * card was dismissed; at most [MAX_NUDGES].
     */
    public fun completionNudges(
        lists: List<ClearList>,
        stats: (ClearList) -> ListStats,
        dismissed: Set<UUID>,
        now: Instant,
    ): List<ClearList> =
        lists
            .filter { list ->
                val completedAt = list.completedAt ?: return@filter false
                val counts = stats(list)
                !list.isPermanent &&
                    // Something that counts: a list of crossed-out items only is never "done" (design §7, completion nudge).
                    counts.countedCount > 0 &&
                    counts.progress >= 1.0 &&
                    java.time.Duration
                        .between(completedAt, now)
                        .toMillis() >= NUDGE_AFTER.inWholeMilliseconds &&
                    list.id !in dismissed
            }.take(MAX_NUDGES)
}
