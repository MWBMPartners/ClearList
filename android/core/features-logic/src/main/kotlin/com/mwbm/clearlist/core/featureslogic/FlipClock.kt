package com.mwbm.clearlist.core.featureslogic

import java.time.Duration
import java.time.Instant

/** One unit the clock can show (iOS `FlipClockUnit`, UtilitiesFlipClock.swift:16-28). */
public enum class FlipClockUnit(
    public val raw: String,
) {
    DAYS("days"),
    HOURS("hours"),
    MINUTES("minutes"),
    SECONDS("seconds"),
}

/** One digit card: [id] is stable across ticks ("hours.0" is the ones digit of hours) (iOS `FlipClockCard`, :32-35). */
public data class FlipClockCard(
    val id: String,
    val digit: Int,
)

/**
 * What the clock shows at one moment (iOS `FlipClockFace`, UtilitiesFlipClock.swift:37-91):
 * - a day or more out: days, hours, minutes (it updates each minute, so no seconds);
 * - the final day: hours, minutes and seconds ("HH:MM:SS"), days hidden. Android always shows the seconds: iOS drops
 *   them on an always-on display (`showsSeconds: false`), which a composable can't be told, so there is no such mode;
 * - at zero and after: no face ([of] returns null) and the celebration takes over.
 */
public data class FlipClockFace(
    val groups: List<Group>,
) {
    public data class Group(
        val unit: FlipClockUnit,
        /** Most significant first; at least two digits ("05"), more for 100+ days. */
        val digits: List<Int>,
        /** The number the digits spell. */
        val value: Int,
    )

    /** Every card, left to right. */
    public val cards: List<FlipClockCard>
        get() =
            groups.flatMap { group ->
                group.digits.mapIndexed { index, digit -> FlipClockCard("${group.unit.raw}.${group.digits.size - 1 - index}", digit) }
            }

    /** The same moment as text: "03:02:30" for 3 days 2 h 30 min, "07:00:05" in the final day. */
    public val text: String get() = groups.joinToString(":") { group -> group.digits.joinToString("") }

    /**
     * The cards that flip going from [previous] to this face: those on both faces whose digit changed. A card that is
     * new (the seconds appearing, a longer day count) or gone (days hiding) doesn't flip. No previous face: none flip.
     */
    public fun flippingCards(previous: FlipClockFace?): Set<String> {
        if (previous == null) return emptySet()
        val before = previous.cards.associate { it.id to it.digit }
        return cards.filter { card -> before[card.id]?.let { it != card.digit } ?: false }.mapTo(LinkedHashSet()) { it.id }
    }

    public companion object {
        public fun of(
            date: Instant,
            now: Instant = Instant.now(),
        ): FlipClockFace? {
            // floor(seconds), as iOS's `rounded(.down)`.
            val remaining = Math.floorDiv(Duration.between(now, date).toMillis(), 1_000L)
            if (remaining <= 0) return null
            val days = (remaining / 86_400).toInt()
            val hours = (remaining % 86_400 / 3_600).toInt()
            val minutes = (remaining % 3_600 / 60).toInt()
            val seconds = (remaining % 60).toInt()
            return FlipClockFace(
                if (days >= 1) {
                    listOf(group(FlipClockUnit.DAYS, days), group(FlipClockUnit.HOURS, hours), group(FlipClockUnit.MINUTES, minutes))
                } else {
                    listOf(group(FlipClockUnit.HOURS, hours), group(FlipClockUnit.MINUTES, minutes), group(FlipClockUnit.SECONDS, seconds))
                },
            )
        }

        private fun group(
            unit: FlipClockUnit,
            value: Int,
        ): Group {
            val digits = value.toString().map { it - '0' }
            return Group(unit, if (digits.size < 2) listOf(0) + digits else digits, value)
        }
    }
}

/** How the digits change, and the pulse through the last seconds (iOS `FlipClockMotion`, :93-113). */
public enum class FlipClockMotion {
    FLIP,
    CROSS_FADE,
    ;

    public companion object {
        /** The flip: the top half falls over the middle in this long, ease-in. */
        public const val FLIP_DURATION_MILLIS: Int = 350

        /** Reduce Motion ("Remove animations"): the old digit fades into the new in this long, ease in and out. */
        public const val CROSS_FADE_DURATION_MILLIS: Int = 250

        /** The pulse: up to [PULSE_SCALE] in this long, then back to 1 in [PULSE_DOWN_MILLIS], once a second. */
        public const val PULSE_UP_MILLIS: Int = 120
        public const val PULSE_DOWN_MILLIS: Int = 300

        /** Seconds left from which the clock pulses once a second. */
        public const val PULSE_WINDOW_SECONDS: Double = 10.0

        /** The pulse: the seconds cards swell to this scale and settle back. */
        public const val PULSE_SCALE: Float = 1.06f

        public fun resolve(reduceMotion: Boolean): FlipClockMotion = if (reduceMotion) CROSS_FADE else FLIP

        /** A light pulse through the final 10 seconds (never with Reduce Motion). */
        public fun pulses(
            secondsLeft: Double,
            reduceMotion: Boolean,
        ): Boolean = !reduceMotion && secondsLeft > 0 && secondsLeft <= PULSE_WINDOW_SECONDS
    }
}

/**
 * When the event's final-hour notification runs (iOS `EventCountdownWindow`, UtilitiesFlipClock.swift:131-148, its Live
 * Activity): the hour before the event, until the moment arrives. Platform difference: iOS's window is 8 hours
 * (ActivityKit's limit, `length = 8 * 3_600`, since c754a111); a notification that early would only be noise, so
 * Android keeps the final hour.
 */
public object EventCountdownWindow {
    public val length: Duration = Duration.ofSeconds(3_600)

    public fun isOpen(
        eventDate: Instant,
        now: Instant = Instant.now(),
    ): Boolean {
        val remaining = Duration.between(now, eventDate)
        return !remaining.isNegative && !remaining.isZero && remaining <= length
    }

    /** The one event to show: the soonest inside its final hour. */
    public fun <Id> soonest(
        events: List<Pair<Id, Instant>>,
        now: Instant = Instant.now(),
    ): Pair<Id, Instant>? = events.filter { isOpen(it.second, now) }.minByOrNull { it.second }
}
