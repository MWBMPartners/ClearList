package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

// The rules around an item's dates and the place a photo was taken (ClearList V2 A12, UNI-05 and UNI-06) that aren't in
// ItemDates or PlaceMatch: which of an item's reminders this phone should really set, and what may be kept about where a
// photo was taken. iOS UtilitiesWhenWhere.swift, with the same answers on ios/ClearlistTests/WhenWhereVectors.json. Pure.

public object ReminderPlan {
    /** Entries older than this are forgotten. */
    public const val LEDGER_DAYS: Int = 400

    private const val DAY = 86_400L

    /** What a change of dates, or of reminders being accepted, is told apart by. The same for the same dates every time. */
    public fun mark(
        facts: ItemFacts,
        on: Boolean,
    ): String {
        val dates =
            facts.dates.map { date ->
                listOf(
                    date.id,
                    date.role?.raw.orEmpty(),
                    date.date.start,
                    date.date.end.orEmpty(),
                    date.date.zone.orEmpty(),
                    date.date.repeats
                        ?.let { "${it.every}${it.unit}" }
                        .orEmpty(),
                    date.basis?.raw.orEmpty(),
                ).joinToString(",")
            }
        return (listOf(if (on) "on" else "off") + dates.sorted()).joinToString(";")
    }

    /**
     * An item's reminders without the ones the phone already gives: a booking's own cancel-by reminder stands for every
     * cancel-by date, and nothing is said on a day the item's due (or cancel-by) reminder already speaks.
     */
    public fun without(
        reminders: List<ItemReminder>,
        others: List<Long>,
        hasCancelBy: Boolean,
        zone: ZoneId,
    ): List<ItemReminder> {
        val days = others.mapTo(HashSet()) { localDay(it, zone) }
        return reminders.filter {
            !(hasCancelBy && it.role == ItemFacts.DateRole.CANCEL_BY.raw) && localDay(it.at, zone) !in days
        }
    }

    /** Without those already delivered: a changed zone or time of day can bring the same reminder round again. */
    public fun undelivered(
        reminders: List<ItemReminder>,
        ledger: Map<String, Long>,
        now: Long,
    ): List<ItemReminder> = reminders.filter { reminder -> ledger[reminder.id]?.let { it > now } ?: true }

    /** The ledger after a sweep: what has been delivered, and what is now pending. What was pending and no longer is, is gone. */
    public fun ledger(
        old: Map<String, Long>,
        scheduled: Map<String, Long>,
        now: Long,
    ): Map<String, Long> = scheduled + old.filterValues { it <= now && it > now - LEDGER_DAYS * DAY }

    private fun localDay(
        at: Long,
        zone: ZoneId,
    ): Long = Math.floorDiv(at + zone.rules.getOffset(Instant.ofEpochSecond(at)).totalSeconds, DAY)
}

/** Where a photo was taken: kept on the phone, shown with how exact it is, and never taken for where the thing is. */
public object CapturePlace {
    /** A position this far out names a region, not a place to remember. */
    public const val MAX_ACCURACY: Double = 10_000.0

    private const val SEARCH_NAME = 80

    /** A fix worth keeping: a real position, taken with the photo. */
    public fun usable(
        fix: PlaceMatch.Fix,
        takenAt: Long,
    ): Boolean =
        abs(fix.lat) <= 90 &&
            abs(fix.lon) <= 180 &&
            (fix.lat != 0.0 || fix.lon != 0.0) &&
            fix.accuracy > 0 &&
            fix.accuracy <= MAX_ACCURACY &&
            abs(takenAt - fix.at) <= PlaceMatch.MAX_AGE

    public fun taken(facts: ItemFacts): ItemFacts.Place? = facts.places.firstOrNull { it.role == ItemFacts.PlaceRole.TAKEN }

    /**
     * [facts] with where the photo was taken, five decimals (about a metre) and whole metres. Unchanged when it has one
     * already or has no room.
     */
    public fun adding(
        fix: PlaceMatch.Fix,
        facts: ItemFacts,
    ): ItemFacts {
        if (taken(facts) != null) return facts
        val place =
            ItemFacts.Place(
                role = ItemFacts.PlaceRole.TAKEN,
                lat = degrees(fix.lat),
                lon = degrees(fix.lon),
                accuracy = ceil(fix.accuracy).toLong().toString(),
            )
        return facts.setPlace(place) ?: facts
    }

    public fun degrees(value: Double): String {
        val scaled = (abs(value) * 100_000).roundToLong()
        val fraction = (100_000 + scaled % 100_000).toString().drop(1)
        return "${if (value < 0 && scaled != 0L) "-" else ""}${scaled / 100_000}.$fraction"
    }

    public fun fix(place: ItemFacts.Place): PlaceMatch.Fix? {
        val lat = place.lat?.toDoubleOrNull() ?: return null
        val lon = place.lon?.toDoubleOrNull() ?: return null
        // Kept without its time: the match then offers places and never says it is sure.
        return PlaceMatch.Fix(lat, lon, place.accuracy?.toDoubleOrNull() ?: 0.0, 0)
    }

    /** The only words a place search is sent: the name the item gives for a place, else the item's own name. */
    public fun searchName(
        facts: ItemFacts,
        title: String,
    ): String? {
        val named = facts.places.firstOrNull { it.role != ItemFacts.PlaceRole.TAKEN && !it.name.isNullOrEmpty() }?.name
        val name = (named ?: title).trim()
        return name.take(SEARCH_NAME).ifEmpty { null }
    }

    /** Whether the place the item shows is already one with a position. */
    public fun isPlaced(facts: ItemFacts): Boolean = facts.places.any { it.role != ItemFacts.PlaceRole.TAKEN && it.lat != null }

    /** Words about something at a time of its own: a poster may hang somewhere else. */
    public fun isPoster(facts: ItemFacts): Boolean =
        facts.look == ItemFacts.Look.EVENT ||
            facts.dates.any { it.role == ItemFacts.DateRole.STARTS || it.role == ItemFacts.DateRole.ENDS }

    /** The place the person chose from a search, in place of a nameless one of the same role. */
    public fun choosing(
        name: String,
        address: String?,
        lat: Double,
        lon: Double,
        maps: String?,
        facts: ItemFacts,
    ): ItemFacts? {
        val held = facts.places.firstOrNull { it.role != ItemFacts.PlaceRole.TAKEN && it.lat == null }
        val place =
            ItemFacts.Place(
                role = held?.role ?: ItemFacts.PlaceRole.SHOWS,
                name = name,
                address = address,
                lat = degrees(lat),
                lon = degrees(lon),
                maps = maps,
            )
        return facts.setPlace(place, held?.id)
    }
}
