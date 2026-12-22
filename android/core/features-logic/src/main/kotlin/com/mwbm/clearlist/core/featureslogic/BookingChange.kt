package com.mwbm.clearlist.core.featureslogic

import java.text.Normalizer
import java.time.ZoneId

// A booking already on a trip and a newly captured confirmation (V2 brief §2.8): the same booking, an amendment, a
// cancellation, a repeat, or nothing to do with it. iOS UtilitiesBookingChange.swift, with the same answers on
// ios/ClearlistTests/BookingChangeVectors.json. Pure: it reads only the structured fields it is given, applies nothing
// and never deletes. A change to a value the person edited, or may have, is to be asked about; a message older than the
// one already filed only fills blanks.

/**
 * The last moment to cancel, only as the source states it: "2027-03-05 18:00 Europe/London", or without the time when
 * none is printed. Stored as that one string.
 */
@ConsistentCopyVisibility
public data class CancelBy private constructor(
    val date: String,
    val time: String?,
    val zone: String,
) {
    /** [daysLeft] from today in the deadline's zone; [level] passed, today, soon (1 or 2 days), coming (3 to 7) or later. */
    public data class Mention(
        val daysLeft: Int,
        val level: String,
    )

    val text: String get() = listOfNotNull(date, time, zone).joinToString(" ")

    public fun mention(now: Long): Mention {
        val id = ZoneId.of(zone)
        // A wrong clock can't overflow the arithmetic.
        val at = now.coerceIn(-100_000_000_000L, 100_000_000_000L)
        val daysLeft = daysBetween(TripTime.localDate(at, id), date)
        val deadline = time?.let(::minute)?.let { TripTime.instant(date, it, id) }
        val passed = if (deadline != null) at >= deadline.epochSecond else daysLeft < 0
        val level =
            when {
                passed -> "passed"
                daysLeft == 0 -> "today"
                daysLeft <= SOON_DAYS -> "soon"
                daysLeft <= MENTION_DAYS -> "coming"
                else -> "later"
            }
        return Mention(daysLeft, level)
    }

    /** Whether it is worth saying: not passed, and within a week. */
    public fun isDue(now: Long): Boolean = mention(now).level !in listOf("passed", "later")

    public companion object {
        public const val SOON_DAYS: Int = 2
        public const val MENTION_DAYS: Int = 7

        /** Null unless the date is real, the time (if any) is HH:MM and the zone is a named one. */
        public fun parse(text: String?): CancelBy? {
            val parts = text.orEmpty().split(" ").filter { it.isNotEmpty() }
            if (parts.size !in 2..3 || TripTime.parseDay(parts[0]) == null) return null
            val zone = parts.last()
            if (BookingShape.zone(zone) == null) return null
            if (parts.size == 3 && minute(parts[1]) == null) return null
            return CancelBy(parts[0], parts[1].takeIf { parts.size == 3 }, zone)
        }

        internal fun minute(time: String): Int? =
            TIME.matchEntire(time)?.destructured?.let { (hour, minute) -> hour.toInt() * 60 + minute.toInt() }

        private fun daysBetween(
            from: String,
            to: String,
        ): Int {
            val a = TripTime.parseDay(from) ?: return 0
            val b = TripTime.parseDay(to) ?: return 0
            return (b.toEpochDay() - a.toEpochDay()).toInt()
        }

        private val TIME = Regex("([01][0-9]|2[0-3]):([0-5][0-9])")
    }
}

/** A booking as structured fields; every one may be missing. Dates are "yyyy-MM-dd", times "HH:MM" as printed. */
public data class BookingFacts(
    val type: String? = null,
    val provider: String? = null,
    val reference: String? = null,
    val number: String? = null,
    val title: String? = null,
    val startDate: String? = null,
    val startTime: String? = null,
    val startZone: String? = null,
    val endDate: String? = null,
    val endTime: String? = null,
    val endZone: String? = null,
    val place: String? = null,
    val costMinor: Long? = null,
    val currency: String? = null,
    /** [CancelBy.text], only when the source states one. */
    val cancelBy: String? = null,
)

public data class BookingChangeInput(
    /** The plan as it reads now. */
    val existing: BookingFacts,
    val captured: BookingFacts,
    /** What the last confirmation filed on it said; null when that wasn't kept. */
    val lastSaid: BookingFacts? = null,
    /** When that confirmation was sent (seconds since 1970). */
    val existingAt: Long? = null,
    val capturedAt: Long? = null,
    /** The plan is already crossed out. */
    val cancelled: Boolean = false,
    /** The source says the booking is cancelled. */
    val cancels: Boolean = false,
)

public data class BookingFieldChange(
    /** number, start, end, place, cost or cancelBy. */
    val field: String,
    val old: String?,
    val new: String,
    /** yes, no or unknown: whether the person edited the value being replaced. */
    val byHand: String,
)

public data class BookingChangeResult(
    /** sameBooking, amendment, cancellation, duplicate or unrelated. */
    val verdict: String,
    val reasons: List<String>,
    val changes: List<BookingFieldChange> = emptyList(),
    /** Ask before applying anything. */
    val ask: Boolean = false,
)

public object BookingChange {
    public const val MIN_REFERENCE: Int = 5

    /** The fields a change can name, in the order they are compared. */
    internal val FIELDS = listOf("number", "start", "end", "place", "cost", "cancelBy")

    /** What [facts] holds for [field], written as a change's `old` is. */
    internal fun value(
        field: String,
        facts: BookingFacts,
    ): String? =
        when (field) {
            "number" -> facts.number
            "start" -> start(facts).text
            "end" -> end(facts).text
            "place" -> facts.place
            "cost" -> cost(facts)
            "cancelBy" -> CancelBy.parse(facts.cancelBy)?.text
            else -> null
        }

    public fun compare(input: BookingChangeInput): BookingChangeResult {
        val old = input.existing
        val new = input.captured
        val (matched, why) = match(old, new)
        if (!matched) return BookingChangeResult("unrelated", listOf(why))
        val reasons = mutableListOf(why)
        val sent = input.capturedAt
        val filed = input.existingAt
        val stale = sent != null && filed != null && sent < filed
        if (stale) reasons += "olderMessage"

        if (input.cancels) {
            if (stale) return BookingChangeResult("sameBooking", reasons)
            if (input.cancelled) return BookingChangeResult("duplicate", reasons + "alreadyCancelled")
            return BookingChangeResult("cancellation", reasons, ask = true)
        }

        if (new.cancelBy != null && CancelBy.parse(new.cancelBy) == null) reasons += "cancelByIgnored"
        val changes = differences(old, new, input.lastSaid).filter { !stale || it.old == null }
        val revived = input.cancelled && !stale
        if (revived) reasons += "cancelledBefore"
        val ask = revived || (why == "uncorroborated" && changes.isNotEmpty()) || changes.any { it.byHand != "no" }
        val verdict =
            when {
                changes.any { it.old != null } -> "amendment"
                changes.isEmpty() && !stale && !input.cancelled -> return BookingChangeResult("duplicate", reasons)
                else -> "sameBooking"
            }
        return BookingChangeResult(verdict, reasons, changes, ask)
    }

    /**
     * Letters and digits, upper case: "wt-71204" and "WT 71204" read the same. A letter keeps its marks, which tell
     * "का" from "कि".
     */
    internal fun key(text: String?): String? =
        WORDS
            .findAll(Normalizer.normalize(text.orEmpty().uppercase(), Normalizer.Form.NFC))
            .joinToString("") { it.value }
            .ifEmpty { null }

    private val WORDS = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M}]*")

    private fun match(
        old: BookingFacts,
        new: BookingFacts,
    ): Pair<Boolean, String> {
        if (old.type != null && new.type != null && old.type != new.type && old.type != "other" && new.type != "other") {
            return false to "kindConflict"
        }
        val providers = both(key(old.provider), key(new.provider))
        if (providers != null && providers.first !in providers.second && providers.second !in providers.first) {
            return false to "providerConflict"
        }
        val numbers = both(key(old.number), key(new.number))
        val sameNumber = numbers != null && numbers.first == numbers.second
        val days = both(filled(old.startDate), filled(new.startDate))
        val sameDay = days != null && days.first == days.second
        val refs = both(reference(old), reference(new))
        if (refs != null) {
            if (refs.first != refs.second) return false to "differentReference"
            // One reference covers both legs of a return: another number on another day is the other leg.
            if (numbers != null && !sameNumber && days != null && !sameDay) return false to "otherLeg"
            val samePlace = key(old.place) != null && key(old.place) == key(new.place)
            return true to if (providers != null || sameNumber || sameDay || samePlace) "sameReference" else "uncorroborated"
        }
        if (sameNumber && sameDay) return true to "sameNumberAndDay"
        if (key(old.title) != null && key(old.title) == key(new.title) && sameDay && filled(old.startTime) == filled(new.startTime)) {
            return true to "sameNameAndStart"
        }
        return false to "noReference"
    }

    private fun reference(facts: BookingFacts): String? = key(facts.reference)?.takeIf { it.codePointCount(0, it.length) >= MIN_REFERENCE }

    private fun both(
        a: String?,
        b: String?,
    ): Pair<String, String>? = if (a != null && b != null) a to b else null

    /** An empty field says nothing. */
    private fun filled(text: String?): String? = text?.takeIf { it.isNotEmpty() }

    private data class Moment(
        val date: String?,
        val time: String?,
        val zone: String?,
    ) {
        val text: String? get() = listOfNotNull(date, time, zone.takeIf { time != null }).joinToString(" ").ifEmpty { null }

        fun reads(other: Moment) = date == other.date && time == other.time && (zone == null || other.zone == null || zone == other.zone)
    }

    private fun start(f: BookingFacts) = Moment(filled(f.startDate), filled(f.startTime), filled(f.startZone))

    private fun end(f: BookingFacts) = Moment(filled(f.endDate), filled(f.endTime), filled(f.endZone))

    private fun cost(f: BookingFacts): String? =
        f.costMinor?.let { minor -> f.currency?.takeIf { it.isNotEmpty() }?.let { "$minor $it" } ?: "$minor" }

    private fun differences(
        old: BookingFacts,
        new: BookingFacts,
        said: BookingFacts?,
    ): List<BookingFieldChange> {
        val changes = mutableListOf<BookingFieldChange>()

        fun add(
            field: String,
            was: String?,
            now: String,
            asSaid: Boolean?,
        ) {
            val byHand =
                when {
                    was == null || asSaid == true -> "no"
                    asSaid == false -> "yes"
                    else -> "unknown"
                }
            changes += BookingFieldChange(field, was, now, byHand)
        }

        fun text(
            field: String,
            read: (BookingFacts) -> String?,
            same: (String?) -> String?,
        ) {
            val value = read(new) ?: return
            if (same(value) == null || same(value) == same(read(old))) return
            add(field, read(old), value, said?.let(read)?.let { same(it) == same(read(old)) })
        }

        // A new cost needs its currency. An amount filed without one is still a value, not a blank to fill, unless it
        // is the same amount now naming its currency.
        fun money() {
            val minor = new.costMinor
            val value = cost(new)
            if (minor == null || new.currency.isNullOrEmpty() || value == null || value == cost(old)) return
            val was = if (old.currency.isNullOrEmpty() && old.costMinor == minor) null else cost(old)
            add("cost", was, value, said?.let(::cost)?.let { it == cost(old) })
        }

        fun moment(
            field: String,
            read: (BookingFacts) -> Moment,
        ) {
            val was = read(old)
            val printed = read(new)
            val date = printed.date ?: was.date
            // A date that moved without a printed time keeps no old time.
            val next = Moment(date, printed.time ?: was.time.takeIf { date == was.date }, printed.zone ?: was.zone)
            val value = next.text ?: return
            if ((printed.date == null && printed.time == null) || next.reads(was)) return
            val before = said?.let(read)?.takeIf { it.text != null }
            add(field, was.text, value, before?.reads(was))
        }
        text("number", { it.number }, ::key)
        moment("start", ::start)
        moment("end", ::end)
        text("place", { it.place }, ::key)
        money()
        text("cancelBy", { CancelBy.parse(it.cancelBy)?.text }, { it })
        return changes
    }
}
