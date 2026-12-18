package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Recipe
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/*
 * The Smart Inbox's proactive checks (S2-05; CONTRACT section 18): plain, deterministic rules over what a person already has,
 * giving a few "Heads Up" suggestions in the inbox sheet. iOS `InboxChecks` (UtilitiesInboxChecks.swift). Pure: it is tested on
 * the shared vectors (`supabase/tests/proactive-check-vectors.json`, the same file the server's `_shared/inbox/checks.ts` runs).
 * [InboxCheckInputBuilder] reads this device's trips, receipts, recipes and shopping lists into the check input.
 *
 * - overlap: two timed plans (never a stay) overlap by 15 minutes or more.
 * - arrival_gap: a flight or train lands at 22:00 or later on the day a stay begins, or a night has no stay.
 * - missing_segment: no way home after the last flight, or a stay in a city nothing travels to.
 * - duplicate_receipt: same shop, day, currency and a total of 3.00 or more, in the last 45 days.
 * - receipt_total: items, subtotal, tax and total that don't agree.
 * - recipe_suggestion: which ingredients of a new recipe look to be on a shopping list. It never says what is in a cupboard.
 *
 * A finding is a suggestion: it never books, pays, messages or invites. Times are timestamps with an offset, read as their own
 * wall clock (no time-zone database), so this and the TypeScript side cannot drift. Logs hold no names or text.
 */

// MARK: - Shapes

public data class InboxCheckPlan(
    val id: String,
    val kind: String? = null,
    val title: String,
    val startsAt: String? = null,
    val endsAt: String? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val place: String? = null,
)

public data class InboxCheckTrip(
    val id: String,
    val title: String,
    val startDate: String? = null,
    val endDate: String? = null,
    val plans: List<InboxCheckPlan>,
)

public data class InboxCheckReceipt(
    val id: String,
    val merchant: String,
    val date: String,
    val currency: String,
    val totalMinor: Int,
    val subtotalMinor: Int? = null,
    val taxMinor: Int? = null,
    val extraMinor: Int? = null,
    val items: List<Line>? = null,
) {
    public data class Line(
        val totalMinor: Int,
    )
}

public data class InboxCheckRecipe(
    val id: String,
    val title: String,
    val ingredients: List<String>,
    val addedOn: String? = null,
)

public data class InboxCheckListItem(
    val name: String,
    val listId: String? = null,
    val listName: String? = null,
    val collected: Boolean? = null,
)

public data class InboxCheckInput(
    val today: String,
    val trips: List<InboxCheckTrip>? = null,
    val receipts: List<InboxCheckReceipt>? = null,
    val recipes: List<InboxCheckRecipe>? = null,
    val listItems: List<InboxCheckListItem>? = null,
)

public data class InboxFinding(
    val id: String,
    /** `overlap`, `arrival_gap`, `missing_segment`, `duplicate_receipt`, `receipt_total` or `recipe_suggestion`. */
    val check: String,
    /** `urgent` or `digest`. */
    val severity: String,
    val message: String,
    val link: Link,
    val refs: List<String>,
) {
    public data class Link(
        /** `trip`, `receipt` or `recipe`. */
        val kind: String,
        val id: String,
    )

    val isUrgent: Boolean get() = severity == "urgent"
}

// MARK: - The checks

public object InboxChecks {
    public val checkNames: List<String> =
        listOf("overlap", "arrival_gap", "missing_segment", "duplicate_receipt", "receipt_total", "recipe_suggestion")

    // Thresholds, as `CHECK_LIMITS` in checks.ts.
    private const val OVERLAP_MINUTES = 15
    private const val LATE_ARRIVAL_MINUTE_OF_DAY = 22 * 60
    private const val URGENT_DAYS = 2
    private const val MISSING_RETURN_HORIZON_DAYS = 120
    private const val MISSING_RETURN_GAP_DAYS = 2
    private const val RECEIPT_WINDOW_DAYS = 45
    private const val DUPLICATE_MIN_MINOR = 300
    private const val TOTAL_TOLERANCE_FLOOR_MINOR = 50
    private const val RECIPE_WINDOW_DAYS = 7
    private const val RECIPE_MIN_INGREDIENTS = 3

    /** S2-18 (P1-M1): the nights check walks a trip night by night only when it spans at most this many days (CHECK_LIMITS.nightsSpanDays). */
    private const val NIGHTS_SPAN_DAYS = 366
    private const val TITLE_CHARS = 40

    // MARK: Dates and times

    /** Days since 1970-01-01 for the proleptic civil date (iOS `TripTime.daysFromCivil`); a day past the month's end rolls over. */
    private fun daysFromCivil(
        year: Int,
        month: Int,
        day: Int,
    ): Int {
        val y = if (month <= 2) year - 1 else year
        val era = Math.floorDiv(y, 400)
        val yoe = y - era * 400
        val doy = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    private fun civil(days: Int): Triple<Int, Int, Int> {
        val z = days + 719_468
        val era = Math.floorDiv(z, 146_097)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val y = yoe + era * 400 + if (m <= 2) 1 else 0
        return Triple(y, m, d)
    }

    private fun digits(
        text: String,
        from: Int,
        count: Int,
    ): Int? {
        if (from + count > text.length) return null
        var n = 0
        for (i in from until from + count) {
            val c = text[i]
            if (c !in '0'..'9') return null
            n = n * 10 + (c - '0')
        }
        return n
    }

    /** Days since 1970-01-01 for a "YYYY-MM-DD" with a month 1...12 and a day 1...31, else null. */
    public fun dayNumber(day: String?): Int? {
        if (day == null || day.length != 10 || day[4] != '-' || day[7] != '-') return null
        val y = digits(day, 0, 4) ?: return null
        val m = digits(day, 5, 2) ?: return null
        val d = digits(day, 8, 2) ?: return null
        if (m !in 1..12 || d !in 1..31) return null
        return daysFromCivil(y, m, d)
    }

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** "14 Mar". */
    public fun dayLabel(n: Int): String {
        val (_, m, d) = civil(n)
        return "$d ${MONTHS[m - 1]}"
    }

    public data class Stamp(
        val day: Int,
        val minuteOfDay: Int,
        /** Minutes since the epoch. */
        val instant: Int,
    )

    /** "2026-03-14T22:15:00+01:00" (seconds and fraction optional, "Z" or an offset required), else null. */
    public fun parseStamp(text: String?): Stamp? {
        if (text == null || !text.all { it.code < 128 }) return null
        if (text.length < 17 || text[10] != 'T' || text[13] != ':') return null
        val day = dayNumber(text.substring(0, 10)) ?: return null
        val hour = digits(text, 11, 2) ?: return null
        val minute = digits(text, 14, 2) ?: return null
        if (hour > 23 || minute > 59) return null
        var i = 16
        if (i < text.length && text[i] == ':') {
            digits(text, i + 1, 2) ?: return null
            i += 3
        }
        if (i < text.length && text[i] == '.') {
            i += 1
            val start = i
            while (i < text.length && text[i] in '0'..'9') i += 1
            if (i <= start) return null
        }
        if (i >= text.length) return null
        var offset = 0
        if (text[i] == 'Z') {
            if (i + 1 != text.length) return null
        } else {
            if (text[i] != '+' && text[i] != '-') return null
            val sign = if (text[i] == '-') -1 else 1
            i += 1
            val oh = digits(text, i, 2) ?: return null
            i += 2
            if (i < text.length && text[i] == ':') i += 1
            val om = digits(text, i, 2) ?: return null
            if (i + 2 != text.length) return null
            offset = sign * (oh * 60 + om)
        }
        val minuteOfDay = hour * 60 + minute
        return Stamp(day, minuteOfDay, day * 1440 + minuteOfDay - offset)
    }

    public fun clockLabel(minuteOfDay: Int): String = "%02d:%02d".format(Locale.ROOT, minuteOfDay / 60, minuteOfDay % 60)

    // MARK: Words

    public fun durationLabel(minutes: Int): String {
        fun plural(
            n: Int,
            w: String,
        ) = "$n $w${if (n == 1) "" else "s"}"
        if (minutes < 60) return plural(minutes, "minute")
        val h = minutes / 60
        val r = minutes % 60
        return if (r == 0) plural(h, "hour") else "${plural(h, "hour")} ${plural(r, "minute")}"
    }

    private fun isSpace(cp: Int): Boolean = Character.isWhitespace(cp) || Character.isSpaceChar(cp)

    private fun scalars(text: String): IntArray = text.codePoints().toArray()

    private fun fromScalars(
        values: IntArray,
        from: Int,
        to: Int,
    ): String {
        val out = StringBuilder()
        for (i in from until to) out.appendCodePoint(values[i])
        return out.toString()
    }

    /** A name cut to 40 characters (Unicode scalars) with "…". */
    public fun shortTitle(text: String): String {
        val clean = splitSpaces(text).joinToString(" ")
        val cps = scalars(clean)
        if (cps.size <= TITLE_CHARS) return clean
        var cut = fromScalars(cps, 0, TITLE_CHARS - 1)
        while (cut.isNotEmpty() &&
            isSpace(cut.codePointBefore(cut.length))
        ) {
            cut =
                cut.substring(0, cut.length - Character.charCount(cut.codePointBefore(cut.length)))
        }
        return "$cut…"
    }

    private fun splitSpaces(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (cp in scalars(text)) {
            if (isSpace(cp)) {
                if (current.isNotEmpty()) out += current.toString()
                current.clear()
            } else {
                current.appendCodePoint(cp)
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    private val ZERO_DIGIT = setOf("JPY", "KRW", "VND", "CLP", "ISK", "UGX")
    private val SYMBOLS = mapOf("GBP" to "£", "USD" to "$", "EUR" to "€")

    /** Minor units in one whole unit of [currency] (1 for yen, 100 for pounds). */
    public fun minorFactor(currency: String): Int = if (currency in ZERO_DIGIT) 1 else 100

    /** "£1,234.50", "CHF 12.00", "JPY 5,000". */
    public fun moneyLabel(
        minor: Int,
        currency: String,
    ): String {
        val scale = minorFactor(currency)
        val magnitude = abs(minor)
        val whole = (magnitude / scale).toString()
        val grouped =
            whole
                .reversed()
                .chunked(3)
                .joinToString(",")
                .reversed()
        val fraction = if (scale == 1) "" else "." + "%02d".format(Locale.ROOT, magnitude % scale)
        return "${if (minor < 0) "-" else ""}${SYMBOLS[currency] ?: "$currency "}$grouped$fraction"
    }

    private fun isLetterOrNumber(cp: Int): Boolean =
        when (Character.getType(cp).toByte()) {
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
            Character.OTHER_LETTER, Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
            -> true
            else -> false
        }

    private fun isNumber(cp: Int): Boolean =
        when (Character.getType(cp).toByte()) {
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            else -> false
        }

    /** Lower-cased runs of letters and digits. */
    public fun words(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (cp in scalars(
            com.mwbm.clearlist.core.common.SwiftText
                .lowercased(text),
        )) {
            if (isLetterOrNumber(cp)) {
                current.appendCodePoint(cp)
            } else if (current.isNotEmpty()) {
                out += current.toString()
                current.clear()
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    private val HOTEL_WORDS = setOf("hotel", "hostel", "airbnb", "resort", "lodge", "motel", "stay", "accommodation", "apartment")
    private val FLIGHT_WORDS = setOf("flight", "flights", "fly", "airline", "plane")
    private val TRAIN_WORDS = setOf("train", "rail", "eurostar", "tgv", "amtrak")

    /** The plan's kind: the one it carries, else read from its title (a device plan stores none). */
    public fun planKind(
        kind: String?,
        title: String,
    ): String {
        if (kind != null && kind in setOf("flight", "hotel", "train", "event", "other")) return kind
        val w = words(title)
        if (w.any { it in HOTEL_WORDS }) return "hotel"
        if (w.any { it in FLIGHT_WORDS }) return "flight"
        if (w.any { it in TRAIN_WORDS }) return "train"
        return "other"
    }

    /** A shop name reduced to lower-case letters and digits. */
    public fun merchantKey(name: String): String {
        val out = StringBuilder()
        for (cp in scalars(
            com.mwbm.clearlist.core.common.SwiftText
                .lowercased(name),
        )) {
            if (isLetterOrNumber(cp)) out.appendCodePoint(cp)
        }
        return out.toString()
    }

    private fun trimmed(text: String): String =
        com.mwbm.clearlist.core.common.SwiftText
            .trimmed(text)

    /** The place's last comma-separated part, lower case; null for blank. */
    public fun cityKey(place: String?): String? {
        if (place == null) return null
        return place
            .split(",")
            .map {
                com.mwbm.clearlist.core.common.SwiftText
                    .lowercased(trimmed(it))
            }.filter { it.isNotEmpty() }
            .lastOrNull()
    }

    private fun sameCity(
        a: String,
        b: String,
    ): Boolean = a == b || a.contains(b) || b.contains(a)

    // MARK: Trips

    private class Resolved(
        val plan: InboxCheckPlan,
        val kind: String,
        val start: Stamp?,
        val end: Stamp?,
        val startDay: Int?,
        val endDay: Int?,
    ) {
        val id: String get() = plan.id
    }

    private fun resolve(plan: InboxCheckPlan): Resolved {
        val start = parseStamp(plan.startsAt)
        var end = parseStamp(plan.endsAt)
        if (start != null && end != null && end.instant <= start.instant) end = null
        val startDay = start?.day ?: dayNumber(plan.startDate)
        val endDay = end?.day ?: dayNumber(plan.endDate) ?: startDay
        return Resolved(plan, planKind(plan.kind, plan.title), start, end, startDay, endDay)
    }

    private class TripView(
        val trip: InboxCheckTrip,
        val plans: List<Resolved>,
        val first: Int,
        val last: Int,
    )

    private fun view(
        trip: InboxCheckTrip,
        today: Int,
    ): TripView? {
        val plans =
            trip.plans.map(::resolve).sortedWith { a, b ->
                val ai = a.start?.instant ?: ((a.startDay ?: 0) * 1440)
                val bi = b.start?.instant ?: ((b.startDay ?: 0) * 1440)
                if (ai != bi) ai.compareTo(bi) else a.id.compareTo(b.id)
            }
        val days = plans.flatMap { listOf(it.startDay, it.endDay) }.filterNotNull()
        val first = dayNumber(trip.startDate) ?: days.minOrNull() ?: return null
        val last = dayNumber(trip.endDate) ?: days.maxOrNull() ?: return null
        if (last < today) return null
        return TripView(trip, plans, first, last)
    }

    private fun severity(
        day: Int?,
        today: Int,
    ): String = if (day == null || day - today < 0 || day - today > URGENT_DAYS) "digest" else "urgent"

    private fun link(
        kind: String,
        id: String,
    ) = InboxFinding.Link(kind, id)

    private fun overlap(
        v: TripView,
        today: Int,
    ): InboxFinding? {
        val timed = v.plans.filter { it.kind != "hotel" && it.start != null && it.end != null }
        var best: Triple<Resolved, Resolved, Int>? = null
        var count = 0
        var earliest: Int? = null
        val refs = HashSet<String>()
        for (i in timed.indices) {
            for (j in i + 1 until timed.size) {
                val a = timed[i]
                val b = timed[j]
                val minutes = minOf(a.end!!.instant, b.end!!.instant) - maxOf(a.start!!.instant, b.start!!.instant)
                if (minutes < OVERLAP_MINUTES) continue
                count += 1
                refs += a.id
                refs += b.id
                val day = maxOf(a.start.day, b.start.day)
                if (earliest == null || day < earliest) earliest = day
                if (best == null || minutes > best.third) best = Triple(a, b, minutes)
            }
        }
        val top = best ?: return null
        val title = shortTitle(v.trip.title)
        val pair = "${shortTitle(top.first.plan.title)} and ${shortTitle(top.second.plan.title)}"
        val message =
            if (count == 1) {
                "$pair overlap by ${durationLabel(top.third)} on $title. Check the times."
            } else {
                "$count pairs of plans overlap on $title. The biggest clash is $pair, by ${durationLabel(top.third)}. Check the times."
            }
        return InboxFinding(
            "overlap:${v.trip.id}",
            "overlap",
            severity(earliest, today),
            message,
            link("trip", v.trip.id),
            listOf(v.trip.id) + refs.sorted(),
        )
    }

    private fun isJourney(p: Resolved): Boolean = p.kind == "flight" || p.kind == "train"

    private fun arrivalGap(
        v: TripView,
        today: Int,
    ): InboxFinding? {
        val parts = ArrayList<String>()
        val refs = HashSet<String>()
        var soonest: Int? = null

        fun note(day: Int) {
            if (soonest == null || day < soonest!!) soonest = day
        }
        val stays = v.plans.filter { it.kind == "hotel" }

        for (arrival in v.plans) {
            val end = arrival.end
            if (!isJourney(arrival) || end == null || end.minuteOfDay < LATE_ARRIVAL_MINUTE_OF_DAY) continue
            val stay = stays.firstOrNull { it.startDay == end.day } ?: continue
            parts +=
                "${shortTitle(arrival.plan.title)} gets in at ${clockLabel(end.minuteOfDay)}, late for check-in at " +
                "${shortTitle(stay.plan.title)}. Ask the stay if you can check in late."
            refs += arrival.id
            refs += stay.id
            note(end.day)
            break
        }

        val known =
            stays.isNotEmpty() &&
                stays.all { s ->
                    val a = s.startDay
                    val b = s.endDay
                    a != null && b != null && b > a
                }
        if (known && v.last - v.first <= NIGHTS_SPAN_DAYS) {
            val nights = ArrayList<Int>()
            var d = v.first
            while (d < v.last) {
                val covered = stays.any { it.startDay!! <= d && d < it.endDay!! }
                val travelling =
                    v.plans.any { p ->
                        val s = p.start
                        val e = p.end
                        isJourney(p) && s != null && e != null && s.day <= d && e.day > d
                    }
                if (!covered && !travelling) nights += d
                d += 1
            }
            val runStart = nights.firstOrNull()
            if (runStart != null) {
                // The first run of consecutive nights: `nights` is ascending, so walk it (a search per night was quadratic).
                var k = 0
                while (k + 1 < nights.size && nights[k + 1] == nights[k] + 1) k += 1
                val runEnd = nights[k]
                val whereText =
                    if (runStart ==
                        runEnd
                    ) {
                        "the night of ${dayLabel(runStart)}"
                    } else {
                        "the nights of ${dayLabel(runStart)} to ${dayLabel(runEnd)}"
                    }
                val more = nights.size - (runEnd - runStart + 1)
                val tail = if (more > 0) ", and $more more night${if (more == 1) "" else "s"}" else ""
                parts += "${shortTitle(v.trip.title)} has no stay for $whereText$tail. Add one if you need it."
                refs += v.trip.id
                note(runStart)
            }
        }
        if (parts.isEmpty()) return null
        return InboxFinding(
            "arrival_gap:${v.trip.id}",
            "arrival_gap",
            severity(soonest, today),
            parts.joinToString(" "),
            link("trip", v.trip.id),
            listOf(v.trip.id) + refs.filter { it != v.trip.id }.sorted(),
        )
    }

    private fun missingSegment(
        v: TripView,
        today: Int,
    ): InboxFinding? {
        val parts = ArrayList<String>()
        val refs = HashSet<String>()
        var soonest: Int? = null
        val travel = v.plans.filter(::isJourney)
        val flights = travel.filter { it.kind == "flight" }
        val stays = v.plans.filter { it.kind == "hotel" }

        if (flights.isNotEmpty() && v.first - today <= MISSING_RETURN_HORIZON_DAYS) {
            val lastTravel = travel.maxOf { it.endDay ?: it.startDay ?: v.first }
            val tripEnd = maxOf(v.last, stays.mapNotNull { it.endDay }.maxOrNull() ?: v.last)
            if (tripEnd - lastTravel >= MISSING_RETURN_GAP_DAYS) {
                val lastFlight = flights.drop(1).fold(flights[0]) { a, b -> if ((b.endDay ?: 0) >= (a.endDay ?: 0)) b else a }
                parts +=
                    "There's no flight or train home after ${shortTitle(lastFlight.plan.title)}. " +
                    "The trip runs to ${dayLabel(tripEnd)}. Add it if you've booked it."
                refs += lastFlight.id
                refs += v.trip.id
                soonest = lastTravel
            }
        }

        val cities = travel.map { cityKey(it.plan.place) }
        if (travel.isNotEmpty() && cities.all { it != null }) {
            for (stay in stays) {
                val place = stay.plan.place ?: ""
                if (!place.contains(",")) continue
                val city = cityKey(place) ?: continue
                if (cities.any { sameCity(it!!, city) }) continue
                val label =
                    place
                        .split(",")
                        .map { trimmed(it) }
                        .filter { it.isNotEmpty() }
                        .lastOrNull() ?: city
                parts +=
                    "${shortTitle(
                        stay.plan.title,
                    )} is in ${shortTitle(label)}, but no flight or train goes there. Add it if you've booked it."
                refs += stay.id
                refs += v.trip.id
                val day = stay.startDay
                if (day != null && (soonest == null || day < soonest)) soonest = day
                break
            }
        }
        if (parts.isEmpty()) return null
        return InboxFinding(
            "missing_segment:${v.trip.id}",
            "missing_segment",
            severity(soonest, today),
            parts.joinToString(" "),
            link("trip", v.trip.id),
            listOf(v.trip.id) + refs.filter { it != v.trip.id }.sorted(),
        )
    }

    // MARK: Receipts

    private fun recent(
        receipts: List<InboxCheckReceipt>,
        today: Int,
    ): List<Pair<InboxCheckReceipt, Int>> =
        receipts.mapNotNull { r ->
            val day = dayNumber(r.date) ?: return@mapNotNull null
            if (day > today || today - day > RECEIPT_WINDOW_DAYS) null else r to day
        }

    private fun duplicates(
        receipts: List<InboxCheckReceipt>,
        today: Int,
    ): List<InboxFinding> {
        val groups = LinkedHashMap<String, MutableList<Pair<InboxCheckReceipt, Int>>>()
        for (e in recent(receipts, today)) {
            val key = merchantKey(e.first.merchant)
            if (key.isEmpty() || e.first.totalMinor < DUPLICATE_MIN_MINOR) continue
            groups.getOrPut("$key|${e.first.date}|${e.first.currency}|${e.first.totalMinor}") { ArrayList() } += e
        }
        val out = ArrayList<InboxFinding>()
        for (entries in groups.values) {
            if (entries.size < 2) continue
            val ids = entries.map { it.first.id }.sorted()
            val first = entries.minWith { a, b -> a.first.id.compareTo(b.first.id) }
            val times = if (entries.size == 2) "twice" else "${entries.size} times"
            val message =
                "${shortTitle(first.first.merchant)} on ${dayLabel(first.second)} looks recorded $times for " +
                    "${moneyLabel(first.first.totalMinor, first.first.currency)}. Delete the extra if it's a repeat."
            out +=
                InboxFinding(
                    "duplicate_receipt:${ids.joinToString("+")}",
                    "duplicate_receipt",
                    "digest",
                    message,
                    link("receipt", ids[0]),
                    ids,
                )
        }
        return out
    }

    private fun totalProblem(r: InboxCheckReceipt): String? {
        val total = r.totalMinor
        if (total <= 0) return null
        val tolerance = maxOf(TOTAL_TOLERANCE_FLOOR_MINOR, total / 50)

        fun money(n: Int) = moneyLabel(n, r.currency)
        val lines = r.items.orEmpty()
        val sum = lines.sumOf { it.totalMinor }
        val subtotal = r.subtotalMinor
        if (lines.isNotEmpty() && subtotal != null && abs(sum - subtotal) > tolerance) {
            return "the items add up to ${money(sum)}, but the subtotal says ${money(subtotal)}."
        }
        val tax = r.taxMinor
        if (subtotal != null && tax != null) {
            val parts = subtotal + tax + (r.extraMinor ?: 0)
            if (abs(parts - total) > tolerance) return "the subtotal and tax come to ${money(parts)}, but the total says ${money(total)}."
        }
        if (lines.isNotEmpty() && subtotal == null) {
            if (sum > total + tolerance) {
                return "the items add up to ${money(sum)}, more than the total of ${money(total)}. A discount would explain it."
            }
            if (Math.floorDiv(sum * 3, 2) + tolerance < total) {
                return "the items add up to ${money(sum)}, well under the total of ${money(total)}. An item may be missing."
            }
        }
        return null
    }

    private fun totals(
        receipts: List<InboxCheckReceipt>,
        today: Int,
    ): List<InboxFinding> {
        val bad =
            recent(receipts, today)
                .mapNotNull { e -> totalProblem(e.first)?.let { Triple(e.first, e.second, it) } }
                .sortedBy { it.first.id }
        val first = bad.firstOrNull() ?: return emptyList()
        val ids = bad.map { it.first.id }
        val shop = "${shortTitle(first.first.merchant)} on ${dayLabel(first.second)}: ${first.third}"
        val message =
            if (bad.size == 1) {
                "$shop Check the receipt."
            } else {
                "${bad.size} receipts have totals that don't add up. The first is $shop Check them."
            }
        return listOf(
            InboxFinding("receipt_total:${ids.joinToString("+")}", "receipt_total", "digest", message, link("receipt", ids[0]), ids),
        )
    }

    // MARK: Recipes

    private val UNIT_WORDS =
        setOf(
            "g",
            "kg",
            "mg",
            "ml",
            "l",
            "cl",
            "dl",
            "tsp",
            "tbsp",
            "cup",
            "cups",
            "oz",
            "lb",
            "lbs",
            "pinch",
            "dash",
            "clove",
            "cloves",
            "can",
            "cans",
            "tin",
            "tins",
            "tbs",
            "teaspoon",
            "teaspoons",
            "tablespoon",
            "tablespoons",
            "gram",
            "grams",
            "litre",
            "litres",
            "slice",
            "slices",
            "bunch",
            "handful",
            "pack",
            "packet",
        )
    private val FILLER_WORDS =
        setOf(
            "a",
            "an",
            "of",
            "the",
            "and",
            "or",
            "to",
            "for",
            "fresh",
            "chopped",
            "sliced",
            "diced",
            "large",
            "small",
            "medium",
            "ripe",
            "finely",
            "optional",
            "extra",
            "some",
            "about",
            "plus",
            "more",
        )

    /** The words that name an ingredient or an item: no numbers, units or filler, a trailing "s" removed. */
    public fun foodWords(text: String): List<String> {
        val out = ArrayList<String>()
        for (w in words(removingClosedParentheses(text))) {
            if (isNumber(w.codePointAt(0))) continue
            if (w in UNIT_WORDS || w in FILLER_WORDS) continue
            out += if (w.codePointCount(0, w.length) > 3 && w.endsWith("s") && !w.endsWith("ss")) w.dropLast(1) else w
        }
        return out
    }

    /** [text] with each "(...)" pair that closes replaced by a space, and an unclosed "(" left as it is (the TypeScript `\([^)]*\)`). */
    private fun removingClosedParentheses(text: String): String {
        val out = StringBuilder()
        var rest = text
        while (true) {
            val open = rest.indexOf('(')
            if (open < 0) break
            val close = rest.indexOf(')', open + 1)
            if (close < 0) break
            out.append(rest, 0, open).append(' ')
            rest = rest.substring(close + 1)
        }
        return out.append(rest).toString()
    }

    private fun onList(
        ingredient: String,
        listWords: List<List<String>>,
    ): Boolean {
        val ing = foodWords(ingredient).toSet()
        if (ing.isEmpty()) return false
        return listWords.any { item -> item.isNotEmpty() && (item.all { it in ing } || ing.all { it in item }) }
    }

    private fun recipeSuggestion(
        recipes: List<InboxCheckRecipe>,
        items: List<InboxCheckListItem>,
        today: Int,
    ): InboxFinding? {
        val listWords = items.filter { it.collected != true }.map { foodWords(it.name) }

        class Hit(
            val recipe: InboxCheckRecipe,
            val total: Int,
            val listed: Int,
        )
        val hits = ArrayList<Hit>()
        for (recipe in recipes) {
            val added = dayNumber(recipe.addedOn) ?: continue
            if (added > today || today - added > RECIPE_WINDOW_DAYS) continue
            val named = recipe.ingredients.filter { foodWords(it).isNotEmpty() }
            if (named.size < RECIPE_MIN_INGREDIENTS) continue
            val listed = named.count { onList(it, listWords) }
            if (listed == named.size) continue
            hits += Hit(recipe, named.size, listed)
        }
        hits.sortBy { it.recipe.id }
        val first = hits.firstOrNull() ?: return null
        val cupboard = "ClearList doesn't know what's in your cupboard, so check what you have first."
        val message =
            when {
                hits.size > 1 -> "${hits.size} recipes you saved lately have ingredients that aren't on a shopping list. $cupboard"
                first.listed == 0 -> "${shortTitle(
                    first.recipe.title,
                )}: none of its ${first.total} ingredients are on a shopping list yet. $cupboard"
                else ->
                    "${shortTitle(first.recipe.title)}: ${first.listed} of ${first.total} ingredients " +
                        "${if (first.listed == 1) "seems" else "seem"} to be on a shopping list already. $cupboard"
            }
        val ids = hits.map { it.recipe.id }
        return InboxFinding(
            "recipe_suggestion:${ids.joinToString("+")}",
            "recipe_suggestion",
            "digest",
            message,
            link("recipe", ids[0]),
            ids,
        )
    }

    // MARK: Run

    /** Every finding for this input: urgent first, then by check, then by id. Empty when `today` isn't a valid day. */
    public fun run(input: InboxCheckInput): List<InboxFinding> {
        val today = dayNumber(input.today) ?: return emptyList()
        val out = ArrayList<InboxFinding>()
        for (trip in input.trips.orEmpty()) {
            val v = view(trip, today) ?: continue
            out.addAll(listOfNotNull(overlap(v, today), arrivalGap(v, today), missingSegment(v, today)))
        }
        out.addAll(duplicates(input.receipts.orEmpty(), today))
        out.addAll(totals(input.receipts.orEmpty(), today))
        recipeSuggestion(input.recipes.orEmpty(), input.listItems.orEmpty(), today)?.let { out += it }
        return out.sortedWith { a, b ->
            if (a.severity != b.severity) {
                if (a.severity == "urgent") -1 else 1
            } else {
                val ca = maxOf(checkNames.indexOf(a.check), 0)
                val cb = maxOf(checkNames.indexOf(b.check), 0)
                if (ca != cb) ca.compareTo(cb) else a.id.compareTo(b.id)
            }
        }
    }
}

// MARK: - This device's data

/** Reads the person's own trips, receipts, recipes and shopping lists into check input. Nothing leaves the device. */
public object InboxCheckInputBuilder {
    /** A timestamp with the zone's offset at that instant ("2026-03-14T22:15:00+01:00"). */
    public fun stamp(
        instant: Instant,
        zone: ZoneId,
    ): String {
        val epoch = instant.epochSecond
        val offset = (TripTime.offset(zone, epoch) / 60).toInt()
        val sign = if (offset < 0) "-" else "+"
        val minutes = TripTime.minuteOfDay(epoch, zone)
        val clock = "%02d:%02d".format(Locale.ROOT, minutes / 60, minutes % 60)
        val shift = "%02d:%02d".format(Locale.ROOT, abs(offset) / 60, abs(offset) % 60)
        return "${TripTime.localDate(epoch, zone)}T$clock:00$sign$shift"
    }

    private fun minor(
        amount: Double,
        currency: String,
    ): Int = Math.round(amount * InboxChecks.minorFactor(currency)).toInt()

    public fun input(
        lists: List<ClearList>,
        itemsOf: (ListKey) -> List<ListItem>,
        receipts: List<Receipt>,
        recipes: List<Recipe>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): InboxCheckInput {
        val live = lists.distinctBy { it.id }
        val trips = ArrayList<InboxCheckTrip>()
        for (root in live) {
            if (!root.isItinerary || root.parentListId != null || root.isArchived) continue
            val tripZone = TripTree.zone(root, live, zone)
            val plans = ArrayList<InboxCheckPlan>()
            val seen = HashSet<UUID>()
            for (node in TripTree.tree(root.id, live)) {
                val nodeZone = TripTree.zone(node, live, zone)
                for (item in TripPlanEdits.plans(itemsOf(node.key))) {
                    if (item.isCrossedOut || !seen.add(item.id)) continue
                    val name =
                        com.mwbm.clearlist.core.common.SwiftText
                            .trimmed(item.name)
                    if (name.isEmpty()) continue
                    var startsAt: String? = null
                    var endsAt: String? = null
                    var startDate: String? = null
                    val start = item.startAt
                    if (start != null) {
                        startsAt = stamp(start, nodeZone)
                        item.planEnd?.takeIf { it > start }?.let { endsAt = stamp(it, nodeZone) }
                    } else {
                        startDate = item.dayDate
                    }
                    plans += InboxCheckPlan(item.id.toString().lowercase(), null, name, startsAt, endsAt, startDate, null, item.place?.name)
                }
            }
            trips +=
                InboxCheckTrip(
                    root.id.toString().lowercase(),
                    root.name,
                    root.eventDate?.let { TripTime.localDate(it, tripZone) },
                    root.eventEndDate?.let { TripTime.localDate(it, tripZone) },
                    plans,
                )
        }

        val seenReceipts = HashSet<UUID>()
        val receiptInputs =
            receipts.mapNotNull { r ->
                if (!seenReceipts.add(r.id)) return@mapNotNull null
                val currency = r.currency.uppercase(Locale.ROOT)
                InboxCheckReceipt(
                    r.id.toString().lowercase(),
                    r.storeName,
                    TripTime.localDate(r.receiptDate, zone),
                    currency,
                    minor(r.total, currency),
                    r.subtotal?.let { minor(it, currency) },
                    r.tax?.let { minor(it, currency) },
                    null,
                    r.uniqueItems.map { InboxCheckReceipt.Line(minor(it.totalPrice, currency)) },
                )
            }

        val recipeInputs =
            recipes.map {
                InboxCheckRecipe(it.id.toString().lowercase(), it.name, it.ingredients, TripTime.localDate(it.createdAt, zone))
            }

        // Shopping lists only: a trip, a stop or an archived list says nothing about what to buy.
        val listItems = ArrayList<InboxCheckListItem>()
        for (list in live) {
            if (list.listType != ListType.GROCERY || list.isTripNode || list.isArchived) continue
            for (item in itemsOf(list.key)) {
                if (item.isCrossedOut) continue
                listItems += InboxCheckListItem(item.name, list.id.toString().lowercase(), list.name, item.isChecked)
            }
        }
        return InboxCheckInput(TripTime.localDate(now, zone), trips, receiptInputs, recipeInputs, listItems)
    }
}
