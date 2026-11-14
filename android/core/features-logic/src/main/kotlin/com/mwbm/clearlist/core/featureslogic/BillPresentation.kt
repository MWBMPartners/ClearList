package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText
import java.time.DateTimeException
import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

// What the bill screens say, worked out from a bill (holiday plan M7, docs/plans/designs/M7-bills.md §5.5, §5.7): who is
// who, what each line's claims are, and the day. The sentences themselves are strings.xml's (`:feature:bills`
// `BillSentences`); the rules behind them are here, pure, so JVM tests pin them. iOS: UtilitiesBillText.swift:47-347.

/**
 * Who is who on a bill (iOS `BillNames`, UtilitiesBillText.swift:47-100; "Everyone's Totals"): a member's name is the list's
 * `display_name` when there is one, else the name the server stamped on the place; "You" for the device's user; "Former
 * member" for a deleted account; a guest by the name typed. [you], [former], [guest] and [member] are the words
 * ([BillWords] reads them from strings.xml).
 */
public class BillNames(
    members: Map<String, String> = emptyMap(),
    myUserId: String? = null,
    private val words: BillWords = BillWords.ENGLISH,
) {
    /** The list's members' names, by lowercase user id (the first of two ids that differ only by case wins). */
    private val members: Map<String, String> =
        LinkedHashMap<String, String>().also { map -> members.forEach { (id, name) -> map.putIfAbsent(id.lowercase(), name) } }

    /** The signed-in user's id, lowercase. */
    public val myUserId: String? = myUserId?.lowercase()

    public fun isMe(person: BillSnapshot.Participant): Boolean =
        when (val kind = person.kind) {
            BillSnapshot.Participant.Kind.Me -> true
            is BillSnapshot.Participant.Kind.Member -> kind.userId.lowercase() == myUserId
            BillSnapshot.Participant.Kind.Guest, BillSnapshot.Participant.Kind.Former -> false
        }

    public fun name(person: BillSnapshot.Participant): String {
        if (isMe(person)) return words.you
        return when (val kind = person.kind) {
            BillSnapshot.Participant.Kind.Me -> words.you
            BillSnapshot.Participant.Kind.Former -> words.former
            BillSnapshot.Participant.Kind.Guest -> trimmedName(person.name) ?: words.guest
            is BillSnapshot.Participant.Kind.Member ->
                trimmedName(members[kind.userId.lowercase()]) ?: trimmedName(person.name) ?: words.member
        }
    }

    /** [id]'s name on [bill]; "Former member" for a place that has gone. */
    public fun name(
        id: UUID,
        bill: BillSnapshot,
    ): String = bill.participant(id)?.let(::name) ?: words.former

    /** The people to list, the device's user first, then by position. */
    public fun ordered(bill: BillSnapshot): List<BillSnapshot.Participant> =
        bill.participants.sortedWith(
            compareByDescending<BillSnapshot.Participant> { isMe(it) }.thenBy { it.position }.thenBy { it.id.toString() },
        )

    private fun trimmedName(text: String?): String? = text?.let(SwiftText::trimmed)?.takeIf { it.isNotEmpty() }
}

/** The few words a name can be: iOS's literals "You", "Former member", "Guest" and "Member". */
public data class BillWords(
    val you: String,
    val former: String,
    val guest: String,
    val member: String,
) {
    public companion object {
        public val ENGLISH: BillWords = BillWords("You", "Former member", "Guest", "Member")
    }
}

/**
 * The bill's counted claims, indexed once (iOS `BillClaimIndex`, UtilitiesBillText.swift:262-296): parts by (line,
 * participant), and each line's claimed total. The rules of the maths' counted claims (parts > 0, a known line, a known
 * person, the largest of a repeated pair), so a row costs a map lookup instead of a pass over every claim.
 */
public class BillClaimIndex(
    bill: BillSnapshot,
) {
    private val parts = HashMap<UUID, HashMap<UUID, Long>>()
    private val capacity = HashMap<UUID, Long>()
    private val overclaimed = HashSet<UUID>()
    private val claimedTotals = HashMap<UUID, Long>()

    init {
        val people = bill.participants.mapTo(HashSet()) { it.id }
        val known = HashSet<UUID>()
        for (line in bill.lines) {
            known += line.id
            if (line.quantity in 1..BillMath.MAX_QUANTITY) capacity[line.id] = line.quantity * BillMath.PARTS_PER_UNIT
        }
        for (claim in bill.claims) {
            if (claim.parts <= 0 || claim.lineId !in known || claim.participantId !in people) continue
            val byPerson = parts.getOrPut(claim.lineId) { HashMap() }
            byPerson[claim.participantId] = maxOf(byPerson[claim.participantId] ?: 0L, claim.parts)
        }
        for ((line, byPerson) in parts) {
            var claimed = 0L
            for (value in byPerson.values) claimed = if (claimed > Long.MAX_VALUE - value) Long.MAX_VALUE else claimed + value
            val room = capacity[line]
            if (room != null && claimed > room) overclaimed += line
            claimedTotals[line] = claimed
        }
    }

    public fun parts(
        participant: UUID,
        line: UUID,
    ): Long = parts[line]?.get(participant) ?: 0L

    /** What nobody has claimed of [line]: all of it when overclaimed, 0 for a line with no valid quantity. */
    public fun unclaimedParts(line: UUID): Long {
        val room = capacity[line] ?: return 0L
        if (line in overclaimed) return room
        return maxOf(0L, room - (claimedTotals[line] ?: 0L))
    }
}

/**
 * What the claim screen's rows say, worked out once per redraw (iOS `BillRowContext`, UtilitiesBillText.swift:300-346): the
 * claims index, the people in order with their names.
 */
public class BillRowContext(
    public val bill: BillSnapshot,
    public val names: BillNames,
    private val locale: Locale = Locale.getDefault(),
) {
    public val index: BillClaimIndex = BillClaimIndex(bill)

    public data class Person(
        val id: UUID,
        val name: String,
        val isMe: Boolean,
    )

    public val people: List<Person> = names.ordered(bill).map { Person(it.id, names.name(it), names.isMe(it)) }

    public fun parts(
        participant: UUID,
        line: UUID,
    ): Long = index.parts(participant, line)

    public fun unclaimedParts(line: UUID): Long = index.unclaimedParts(line)

    /** Who has what of a line, in "You first, then position" order: "You 2 · Sam 1" (empty when nobody has any). */
    public fun claimers(line: UUID): String =
        people
            .mapNotNull { person ->
                val held = index.parts(person.id, line)
                if (held > 0) "${person.name} ${BillText.units(held, locale)}" else null
            }.joinToString(" · ")
}

/** A bill's day is a calendar date with no zone, "yyyy-MM-dd" (iOS `BillDates`, UtilitiesBillText.swift:200-230). */
public object BillDates {
    /** The first day a bill can have (`bills_bill_date_range`): 1 January 1970. */
    public val EARLIEST: LocalDate = LocalDate.of(1970, 1, 1)

    /** [stored] as a day, or null when it isn't a real bill date. */
    public fun date(stored: String?): LocalDate? {
        if (BillDraft.validDate(stored) == null) return null
        val parts = stored!!.split('-')
        if (parts.size != 3) return null
        return try {
            LocalDate.of(parts[0].toInt(), parts[1].toInt(), parts[2].toInt())
        } catch (_: DateTimeException) {
            null
        }
    }

    /** "yyyy-MM-dd" for [date], or null before 1970 or when it isn't a valid bill date. */
    public fun string(date: LocalDate): String? {
        val text = "%04d-%02d-%02d".format(Locale.ROOT, date.year, date.monthValue, date.dayOfMonth)
        return BillDraft.validDate(text)
    }

    /**
     * "7 Nov 2026" for a stored day, or null: iOS's abbreviated style (`.abbreviated`, the yMMMd skeleton), which is the locale's
     * long date with the month abbreviated ("7. Nov. 2026", "2026年11月7日"), not its numeric `MEDIUM` ("07.11.2026").
     *
     * Built from `getLocalizedDateTimePattern`, which java.time has on ART from API 26 (it has no skeletons before JDK 19), so
     * the same code gives the same answers there; `BillPresentationTest` pins them for en, de, fr and ja.
     */
    public fun text(
        stored: String?,
        locale: Locale = Locale.getDefault(),
    ): String? =
        date(stored)?.let {
            val long = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.LONG, null, IsoChronology.INSTANCE, locale)
            DateTimeFormatter.ofPattern(long.replace("MMMM", "MMM"), locale).format(it)
        }
}

/** The newest open bill the device's user is on and has claimed nothing of, unless dismissed (iOS `BillText.billToPick`, :188-199). */
public fun BillText.billToPick(
    bills: List<BillSnapshot>,
    myUserId: String?,
    dismissed: Set<UUID>,
): BillSnapshot? {
    val me = myUserId?.lowercase()
    val wanted =
        bills.filter { bill ->
            // Never a quick expense or a recurring bill (M8 §6): their shares are set, so nobody picks, even when a manager reopens one.
            if (!bill.isOpen ||
                bill.source == BillSource.EXPENSE ||
                bill.source == BillSource.RECURRING ||
                bill.id in dismissed
            ) {
                return@filter false
            }
            val mine = bill.myParticipant(me) ?: return@filter false
            bill.lines.isNotEmpty() && bill.claims.none { it.participantId == mine.id && it.parts > 0 }
        }
    return wanted.maxWithOrNull(compareBy { it.createdAt ?: java.time.Instant.MIN })
}
