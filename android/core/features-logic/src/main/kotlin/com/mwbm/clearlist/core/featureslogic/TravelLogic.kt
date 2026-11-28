package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

// The pure rules of travel time between plans (holiday plan M6; iOS UtilitiesTravel.swift): which plans get a gap row, the
// minutes and lateness maths, "leave by", the cache key, the debounce queue, the batches, the call budget and the back-off.
// Times are whole seconds since 1970 (milliseconds for the queue and the budget), so both platforms give the same answers
// on the shared vectors (ios/ClearlistTests/TravelVectors.json, TravelLogicTest).
//
// Rounding, stated once (UtilitiesTravel.swift:8-12):
// - travel time: seconds round UP to whole minutes, at least 1 ("14 min" for 13 min 10 s);
// - free time: whole minutes, rounded DOWN (towards minus infinity: 90 s short is -2 min);
// - lateness: travel minutes minus free minutes, shown only when positive;
// - leave by: the next plan's start minus the travel minutes.

/**
 * How to get to the next plan. Stored on the earlier plan as `travelModeToNext` (`walk`, `drive`, `transit`); anything else
 * reads as the default (iOS `TravelMode`, UtilitiesTravel.swift:20-31).
 */
public enum class TravelMode(
    public val raw: String,
) {
    WALK("walk"),
    DRIVE("drive"),
    TRANSIT("transit"),
    ;

    public companion object {
        /**
         * The stored word for "the trip continues somewhere else: no travel gap after this plan" (a flight's departure, M9b;
         * iOS `TravelMode.noGap`). It isn't a mode: [effective] reads it as the fallback, and no request is made for it.
         */
        public const val NO_GAP: String = "none"

        /** The mode with this raw word, else null. */
        public fun fromRaw(raw: String?): TravelMode? = entries.firstOrNull { it.raw == raw }

        /** The mode a plan's stored word means, else [fallback]. */
        public fun effective(
            stored: String?,
            fallback: TravelMode,
        ): TravelMode = fromRaw(stored) ?: fallback
    }
}

/** A place's coordinates. */
public data class TravelPoint(
    val lat: Double,
    val lng: Double,
)

/** A plan reduced to what the gap rules read; [end] is the plan's end (end, else start + duration, else start). */
public data class TravelPlan(
    val id: String,
    val point: TravelPoint?,
    val start: Long?,
    val end: Long?,
    val crossedOut: Boolean = false,
    /** `travelModeToNext == TravelMode.NO_GAP`: no gap is drawn after this plan. */
    val endsElsewhere: Boolean = false,
)

public data class TravelPair(
    val from: String,
    val to: String,
)

public object TravelGaps {
    /**
     * The gaps of a day's plans (in day order): crossed-out plans are skipped, then each two consecutive plans with places
     * make one gap, unless the earlier one ends elsewhere ([TravelMode.NO_GAP]).
     */
    public fun pairs(plans: List<TravelPlan>): List<TravelPair> {
        val live = plans.filter { !it.crossedOut }
        return (0 until live.size - 1)
            .filter { live[it].point != null && live[it + 1].point != null && !live[it].endsElsewhere }
            .map { TravelPair(live[it].id, live[it + 1].id) }
    }
}

public object TravelMath {
    /** What a gap row says about the time. */
    public sealed interface Verdict {
        /** The travel time is longer than the free time by this many minutes (at least 1). */
        public data class Late(
            val minutes: Int,
        ) : Verdict

        /** The latest moment to set off and still arrive at the next plan's start (seconds since 1970). */
        public data class LeaveBy(
            val epoch: Long,
        ) : Verdict

        public data object None : Verdict
    }

    /** Seconds to whole minutes, rounded up, at least 1. */
    public fun minutes(seconds: Long): Int = maxOf(1L, (maxOf(seconds, 0L) + 59) / 60).toInt()

    /** Whole minutes from the end of one plan to the start of the next, rounded down (negative when they overlap). */
    public fun freeMinutes(
        end: Long,
        nextStart: Long,
    ): Int = Math.floorDiv(nextStart - end, 60L).toInt()

    /**
     * Late when both times are known and the travel is longer than the free time; else, while [showsLeaveBy] and the next plan
     * has a start, when to leave (not already past); else nothing.
     */
    public fun verdict(
        travelMinutes: Int,
        end: Long?,
        nextStart: Long?,
        showsLeaveBy: Boolean,
        now: Long,
    ): Verdict {
        if (end != null && nextStart != null) {
            val late = travelMinutes - freeMinutes(end, nextStart)
            if (late > 0) return Verdict.Late(late)
        }
        if (showsLeaveBy && nextStart != null) {
            val leave = nextStart - travelMinutes * 60L
            if (leave >= now) return Verdict.LeaveBy(leave)
        }
        return Verdict.None
    }

    /** "Leave by" shows during the trip only: today (a local date in the stop's zone) is one of the trip's dates and the gap's day isn't past. */
    public fun showsLeaveBy(
        day: String,
        today: String,
        tripFirst: String?,
        tripLast: String?,
    ): Boolean {
        if (tripFirst == null || tripLast == null) return false
        return today >= tripFirst && today <= tripLast && day >= today
    }
}

public object TravelKey {
    /** A coordinate at 4 decimals (about 11 m), halves away from zero, never "-0.0000": 51.51945 -> "51.5195". */
    public fun coordinate(value: Double): String {
        // The shortest decimal text of the double, rounded half up on its magnitude, so a half is never lost to binary error.
        val magnitude = BigDecimal(java.lang.Double.toString(abs(value))).setScale(4, RoundingMode.HALF_UP)
        val sign = if (value < 0 && magnitude.signum() != 0) "-" else ""
        return sign + magnitude.toPlainString()
    }

    /** A key up to and including the "|" before its hour: the same mode and places at any hour. */
    public fun withoutHour(key: String): String = key.lastIndexOf('|').let { if (it >= 0) key.substring(0, it + 1) else key }

    public fun point(point: TravelPoint): String = "${coordinate(point.lat)},${coordinate(point.lng)}"

    /** 0..167: the hour of the week in [zone], counted from Monday 00:00 (Monday 09:xx is 9, Sunday 23:xx is 167). */
    public fun hourOfWeek(
        epoch: Long,
        zone: ZoneId,
    ): Int {
        val local = epoch + TripTime.offset(zone, epoch)
        val days = Math.floorDiv(local, 86_400L)
        val weekday = (((days + 3) % 7 + 7) % 7).toInt() // 1970-01-01 was a Thursday
        val hour = ((local - days * 86_400L) / 3_600L).toInt()
        return weekday * 24 + hour
    }

    /**
     * `v1|<mode>|<from>|<to>|h<hour of week>` (`hx` without a departure time). Walking takes as long at any hour, so a walk
     * is always `hx` and has no departure.
     */
    public fun key(
        from: TravelPoint,
        to: TravelPoint,
        mode: TravelMode,
        departure: Long?,
        zone: ZoneId,
    ): String {
        val hour = departure?.takeIf { mode != TravelMode.WALK }?.let { hourOfWeek(it, zone).toString() } ?: "x"
        return "v1|${mode.raw}|${point(from)}|${point(to)}|h$hour"
    }

    private const val COORDINATE_SCALE = 10_000.0
}

/** One ETA to fetch: [key] is the cache key; [departure] is when to set off (the earlier plan's end), whole seconds, or null. */
public data class TravelRequest(
    val key: String,
    val from: TravelPoint,
    val to: TravelPoint,
    val mode: TravelMode,
    val departure: Long?,
)

public object TravelRequests {
    /** The request for a gap: a walk has no departure (it takes as long at any hour), so its key is `hx` and nothing is sent for it. */
    public fun of(
        from: TravelPoint,
        to: TravelPoint,
        mode: TravelMode,
        departure: Long?,
        zone: ZoneId,
    ): TravelRequest {
        val at = departure.takeIf { mode != TravelMode.WALK }
        return TravelRequest(TravelKey.key(from, to, mode, at, zone), from, to, mode, at)
    }

    /**
     * The gap from [from] to [to] exactly as the gap row asks for it (iOS `TravelRequests.gap`): the earlier plan's mode (else
     * [defaultMode]), departure = its planEnd, keyed in [zone]. Null unless both have places, and null when the earlier plan ends
     * elsewhere ([TravelMode.NO_GAP], a flight's departure), as the row (feature/trip `travelRequest`) asks for nothing then.
     */
    public fun gap(
        from: ListItem,
        to: ListItem,
        zone: ZoneId,
        defaultMode: TravelMode,
    ): TravelRequest? {
        if (from.travelModeToNext == TravelMode.NO_GAP) return null
        val a = from.place?.let { TravelPoint(it.latitude, it.longitude) } ?: return null
        val b = to.place?.let { TravelPoint(it.latitude, it.longitude) } ?: return null
        val mode = TravelMode.effective(from.travelModeToNext, defaultMode)
        return of(a, b, mode, from.planEnd?.epochSecond, zone)
    }
}

public object TravelBatcher {
    /** The Edge function's limit on destinations per `eta` call. */
    public const val MAX_DESTINATIONS: Int = 10

    /**
     * Requests with the same origin, mode and departure hour go together, at most [maxDestinations] to a batch; a key already
     * seen is dropped. Groups and requests keep their first-seen order. On Android a batch is one `eta` op.
     */
    public fun batches(
        requests: List<TravelRequest>,
        maxDestinations: Int = MAX_DESTINATIONS,
    ): List<List<TravelRequest>> {
        val seen = HashSet<String>()
        val groups = LinkedHashMap<String, MutableList<TravelRequest>>()
        for (request in requests) {
            if (!seen.add(request.key)) continue
            val hour = request.departure?.let { Math.floorDiv(it, 3_600L).toString() } ?: "x"
            groups.getOrPut("${request.mode.raw}|${TravelKey.point(request.from)}|$hour") { mutableListOf() }.add(request)
        }
        return groups.values.flatMap { it.chunked(maxOf(1, maxDestinations)) }
    }
}

/**
 * What waits to be fetched, one request per slot (a gap, named "<from>|<to>"). A slot asking for something new replaces its old
 * request and starts its wait again; asking for the same thing again changes nothing, so a view that redraws doesn't push the
 * fetch back. Times are milliseconds.
 */
public class TravelQueue {
    private class Entry(
        val request: TravelRequest,
        val readyAt: Long,
    )

    private val entries = HashMap<String, Entry>()

    public val isEmpty: Boolean get() = entries.isEmpty()

    /** Queues [request] for [slot], ready [delay] ms from [now]. */
    public fun add(
        slot: String,
        request: TravelRequest,
        now: Long,
        delay: Long = DEBOUNCE_MS,
    ) {
        if (entries[slot]?.request == request) return
        entries[slot] = Entry(request, now + delay)
    }

    /**
     * Puts a request back to wait until [readyAt] (after a back-off or a full budget). A slot that has since asked for
     * something else keeps that newer request.
     */
    public fun defer(
        slot: String,
        request: TravelRequest,
        readyAt: Long,
    ) {
        val held = entries[slot]
        if (held != null && held.request != request) return
        entries[slot] = Entry(request, readyAt)
    }

    /** Takes [request] back (its row left the screen before the wait was over); only if [slot] still holds exactly that request. */
    public fun remove(
        slot: String,
        request: TravelRequest,
    ) {
        if (entries[slot]?.request == request) entries.remove(slot)
    }

    /** The requests whose wait is over, oldest first (ties by slot), as (slot, request); they leave the queue. */
    public fun take(now: Long): List<Pair<String, TravelRequest>> {
        val ready = entries.filter { it.value.readyAt <= now }.entries.sortedWith(compareBy({ it.value.readyAt }, { it.key }))
        for (entry in ready) entries.remove(entry.key)
        return ready.map { it.key to it.value.request }
    }

    /** When the next request is ready, if any. */
    public val nextReadyAt: Long? get() = entries.values.minOfOrNull { it.readyAt }

    public companion object {
        public const val DEBOUNCE_MS: Long = 1_000
    }
}

/** At most [limit] calls in any 60 seconds (milliseconds on a monotonic clock). */
public class TravelBudget(
    public val limit: Int = DEFAULT_LIMIT,
) {
    private val calls = ArrayList<Long>()

    /** Spends one call if one is free in the minute before [now] (milliseconds). */
    public fun spend(now: Long): Boolean {
        calls.removeAll { it <= now - WINDOW_MS }
        if (calls.size >= limit) return false
        calls.add(now)
        return true
    }

    /** Milliseconds until a call is free (0 when one is). */
    public fun wait(now: Long): Long {
        val recent = calls.filter { it > now - WINDOW_MS }.sorted()
        if (recent.size < limit) return 0
        return recent[recent.size - limit] + WINDOW_MS - now
    }

    public companion object {
        /** The client's own cap for the `eta` op (the server's is 20 a minute): 15. */
        public const val DEFAULT_LIMIT: Int = 15
        private const val WINDOW_MS = 60_000L
    }
}

public object TravelBackoff {
    public const val BASE_MS: Long = 30_000
    public const val MAX_MS: Long = 900_000

    /** How long to stop asking after [failures] throttling errors in a row: none for 0, then 30 s doubling up to 15 min. */
    public fun delayMs(failures: Int): Long = if (failures <= 0) 0 else min(MAX_MS, BASE_MS shl min(failures - 1, 10))
}

public object TravelDirections {
    private fun coordinates(point: TravelPoint): String = String.format(Locale.ROOT, "%.6f,%.6f", point.lat, point.lng)

    /** Apple Maps directions (`dirflg`: w walking, d driving, r transit). Coordinates only. */
    public fun appleMaps(
        from: TravelPoint,
        to: TravelPoint,
        mode: TravelMode,
    ): String {
        val flag =
            when (mode) {
                TravelMode.WALK -> "w"
                TravelMode.DRIVE -> "d"
                TravelMode.TRANSIT -> "r"
            }
        return "https://maps.apple.com/?saddr=${coordinates(from)}&daddr=${coordinates(to)}&dirflg=$flag"
    }

    /** Google Maps directions: an https link, which opens the Google Maps app when it is installed and the browser otherwise. */
    public fun googleMaps(
        from: TravelPoint,
        to: TravelPoint,
        mode: TravelMode,
    ): String {
        val word =
            when (mode) {
                TravelMode.WALK -> "walking"
                TravelMode.DRIVE -> "driving"
                TravelMode.TRANSIT -> "transit"
            }
        return "https://www.google.com/maps/dir/?api=1&origin=${coordinates(from)}&destination=${coordinates(to)}&travelmode=$word"
    }
}

/** The words of a gap row (iOS `TravelText`, UtilitiesTravel.swift:286-326). */
public object TravelText {
    public fun modeName(mode: TravelMode): String =
        when (mode) {
            TravelMode.WALK -> "Walk"
            TravelMode.DRIVE -> "Drive"
            TravelMode.TRANSIT -> "Transit"
        }

    /** The SF Symbol of a mode (the design system draws the Material counterpart). */
    public fun symbol(mode: TravelMode): String =
        when (mode) {
            TravelMode.WALK -> "figure.walk"
            TravelMode.DRIVE -> "car.fill"
            TravelMode.TRANSIT -> "tram.fill"
        }

    /** "14 min", "1 h 5 min". */
    public fun time(minutes: Int): String = TripText.duration(minutes)

    /** "8 min late". */
    public fun late(minutes: Int): String = "${TripText.duration(minutes)} late"

    /** "14 min walking", "9 min driving", "22 min by public transport". */
    public fun journey(
        minutes: Int,
        mode: TravelMode,
    ): String = "${TripText.duration(minutes)} ${spokenMode(mode)}"

    /** "Leave by 10:42". */
    public fun leaveBy(clock: String): String = "Leave by $clock"

    /** "14 minutes", "1 hour, 5 minutes": a duration spoken in full (English; the app has no other language yet). */
    public fun spoken(minutes: Int): String {
        val hours = minutes / 60
        val rest = minutes % 60
        val parts =
            buildList {
                if (hours > 0) add(if (hours == 1) "1 hour" else "$hours hours")
                if (rest > 0 || hours == 0) add(if (rest == 1) "1 minute" else "$rest minutes")
            }
        return parts.joinToString(", ")
    }

    /** "walking", "driving", "by public transport". */
    public fun spokenMode(mode: TravelMode): String =
        when (mode) {
            TravelMode.WALK -> "walking"
            TravelMode.DRIVE -> "driving"
            TravelMode.TRANSIT -> "by public transport"
        }

    /**
     * What TalkBack reads for a gap row (iOS `TravelGapSlot.spoken`, ViewsTravelGap.swift:89-100): "14 minutes walking to Tower of
     * London; leave by 10:42", "…; 7 minutes late", "; last known" for a stale value, "Directions walking to <plan>" with no time.
     */
    public fun sentence(
        minutes: Int?,
        mode: TravelMode,
        toName: String,
        verdict: TravelMath.Verdict,
        leaveByClock: String?,
        stale: Boolean,
    ): String {
        if (minutes == null) return "Directions ${spokenMode(mode)} to $toName"
        var text = "${spoken(minutes)} ${spokenMode(mode)} to $toName"
        when (verdict) {
            is TravelMath.Verdict.Late -> text += "; ${spoken(verdict.minutes)} late"
            is TravelMath.Verdict.LeaveBy -> if (leaveByClock != null) text += "; leave by $leaveByClock"
            TravelMath.Verdict.None -> Unit
        }
        if (stale) text += "; last known"
        return text
    }
}
