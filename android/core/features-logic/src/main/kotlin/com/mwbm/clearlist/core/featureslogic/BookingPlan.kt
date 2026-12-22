package com.mwbm.clearlist.core.featureslogic

import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

// A trip's plan as BookingChange reads it, and what accepting a change does to it (V2 P7-3; ARCHITECTURE.md A11). iOS
// UtilitiesBookingPlan.swift, with the same answers on ios/ClearlistTests/BookingPlanVectors.json. Pure: the plan goes in
// and the plan as it should read comes out; the writer stores it. Each accepted change names the value it replaces: a
// field that no longer holds it was edited since, so it is kept and said so. Nothing here deletes.

/** `list_items.cancel_by`: a [CancelBy], then " assumed" when the message printed no zone and one was taken for it. */
public data class StoredCancelBy(
    val by: CancelBy,
    val zoneAssumed: Boolean = false,
) {
    val text: String get() = by.text + if (zoneAssumed) MARK else ""

    public companion object {
        private const val MARK = " assumed"

        /** Null when there is none, or this app can't read it (a zone this device doesn't know). */
        public fun parse(stored: String?): StoredCancelBy? {
            stored ?: return null
            val assumed = stored.endsWith(MARK)
            return CancelBy.parse(if (assumed) stored.removeSuffix(MARK) else stored)?.let { StoredCancelBy(it, assumed) }
        }
    }
}

/** What a confirmation said and when it was sent, for a booking the inbox didn't file. Kept on this person's devices only. */
public data class BookingSaid(
    val facts: BookingFacts,
    /** Seconds since 1970. */
    val sentAt: Long? = null,
) {
    val text: String
        get() {
            val said =
                with(facts) {
                    RecipeJson.obj(
                        "type" to RecipeJson.string(type),
                        "provider" to RecipeJson.string(provider),
                        "reference" to RecipeJson.string(reference),
                        "number" to RecipeJson.string(number),
                        "title" to RecipeJson.string(title),
                        "startDate" to RecipeJson.string(startDate),
                        "startTime" to RecipeJson.string(startTime),
                        "startZone" to RecipeJson.string(startZone),
                        "endDate" to RecipeJson.string(endDate),
                        "endTime" to RecipeJson.string(endTime),
                        "endZone" to RecipeJson.string(endZone),
                        "place" to RecipeJson.string(place),
                        "costMinor" to costMinor?.let { RecipeJson.Num(it.toString()) },
                        "currency" to RecipeJson.string(currency),
                        "cancelBy" to RecipeJson.string(cancelBy),
                    )
                }
            return RecipeJson.obj("facts" to said, "sentAt" to sentAt?.let { RecipeJson.Num(it.toString()) }).text
        }

    public companion object {
        private const val MAX_BYTES = 64_000

        public fun parse(text: String?): BookingSaid? {
            val top = text?.let { RecipeJson.parse(it, MAX_BYTES) } as? RecipeJson.Obj ?: return null
            val said = top["facts"] as? RecipeJson.Obj ?: return null

            fun string(key: String) = (said[key] as? RecipeJson.Str)?.value

            fun long(value: RecipeJson?) = (value as? RecipeJson.Num)?.literal?.toLongOrNull()
            return BookingSaid(
                BookingFacts(
                    type = string("type"),
                    provider = string("provider"),
                    reference = string("reference"),
                    number = string("number"),
                    title = string("title"),
                    startDate = string("startDate"),
                    startTime = string("startTime"),
                    startZone = string("startZone"),
                    endDate = string("endDate"),
                    endTime = string("endTime"),
                    endZone = string("endZone"),
                    place = string("place"),
                    costMinor = long(said["costMinor"]),
                    currency = string("currency"),
                    cancelBy = string("cancelBy"),
                ),
                long(top["sentAt"]),
            )
        }
    }
}

public data class BookedPlan(
    val name: String,
    val day: String? = null,
    /** Seconds since 1970, as [end]. */
    val start: Long? = null,
    val end: Long? = null,
    /** The day it ends, when no time is known. */
    val endDay: String? = null,
    /** The end is another plan (a stay's check-out): it moves only when a change to it is accepted. */
    val endIsOwnPlan: Boolean = false,
    /** The notes are the person's, so an end day can't be written there. */
    val hasNotes: Boolean = false,
    val place: String? = null,
    val bookingRef: String? = null,
    val costMinor: Long? = null,
    val currency: String? = null,
    /** As stored ([StoredCancelBy.text]). */
    val cancelBy: String? = null,
)

public data class BookingPlanInput(
    val plan: BookedPlan,
    /** The zone the trip shows the plan in. */
    val zone: String,
    val captured: BookingFacts,
    val said: BookingFacts? = null,
    val saidAt: Long? = null,
    val capturedAt: Long? = null,
    val cancelled: Boolean = false,
    val cancels: Boolean = false,
    /** The captured cancel-by date's zone was assumed. */
    val zoneAssumed: Boolean = false,
)

public data class BookingComparison(
    val result: BookingChangeResult,
    /** A number the message has and the plan's name doesn't show: say it, as there is no field to put it in. */
    val unplacedNumber: String? = null,
)

public data class BookingEdit(
    val plan: BookedPlan,
    /** Fields written. */
    val applied: List<String> = emptyList(),
    /** Fields that already read as the message says. */
    val already: List<String> = emptyList(),
    /** Fields left alone: edited since the preview, or the plan can't hold the value. */
    val kept: List<String> = emptyList(),
    /** `end`, when the new start has no time and the plan's end needed one. */
    val cleared: List<String> = emptyList(),
)

public object BookingPlan {
    // Reading

    /**
     * The plan as facts. Its times are read in the message's zones when it names them, so one instant reads alike on both
     * sides. A plan has no number of its own: it is looked for in the name, by what the messages said it is.
     */
    public fun facts(input: BookingPlanInput): BookingFacts {
        val plan = input.plan
        val startZone = zone(input.captured.startZone, input.zone)
        val endZone = zone(input.captured.endZone, input.zone)
        return BookingFacts(
            type = input.said?.type,
            provider = input.said?.provider,
            reference = plan.bookingRef,
            number =
                listOf(input.said?.number, input.captured.number)
                    .firstNotNullOfOrNull { numberRange(it, plan.name) }
                    ?.let(plan.name::substring),
            title = plan.name,
            startDate = plan.start?.let { TripTime.localDate(it, startZone) } ?: plan.day,
            startTime = plan.start?.let { clock(it, startZone) },
            startZone = plan.start?.let { startZone.id },
            endDate = plan.end?.let { TripTime.localDate(it, endZone) } ?: plan.endDay,
            endTime = plan.end?.let { clock(it, endZone) },
            endZone = plan.end?.let { endZone.id },
            place = plan.place,
            costMinor = plan.costMinor,
            currency = plan.currency,
            cancelBy = StoredCancelBy.parse(plan.cancelBy)?.by?.text,
        )
    }

    /** [BookingChange.compare] for a plan. */
    public fun compare(input: BookingPlanInput): BookingComparison {
        val existing = facts(input)
        // Matching needs a number on both sides, so taking it off this one changes no verdict.
        val captured = if (existing.number == null) input.captured.copy(number = null) else input.captured
        val result =
            BookingChange.compare(
                BookingChangeInput(
                    existing = existing,
                    captured = captured,
                    lastSaid = input.said,
                    existingAt = input.saidAt,
                    capturedAt = input.capturedAt,
                    cancelled = input.cancelled,
                    cancels = input.cancels,
                ),
            )
        return BookingComparison(result, input.captured.number.takeIf { result.verdict != "unrelated" && existing.number == null })
    }

    // Accepting

    /** The plan after the person accepted [changes] of [compare]'s, in whichever order they come. */
    public fun accept(
        changes: List<BookingFieldChange>,
        input: BookingPlanInput,
    ): BookingEdit {
        val now = facts(input)
        var edit = BookingEdit(input.plan)
        for (field in BookingChange.FIELDS) {
            val change = changes.firstOrNull { it.field == field } ?: continue
            val value = BookingChange.value(field, now)
            val written = if (value == change.old && value != change.new) write(change, input, edit) else null
            edit =
                when {
                    value == change.new -> edit.copy(already = edit.already + field)
                    written != null -> written.copy(applied = edit.applied + field)
                    else -> edit.copy(kept = edit.kept + field)
                }
        }
        return if ("end" in edit.applied) edit.copy(cleared = emptyList()) else edit
    }

    /** Null when the plan can't hold the value. */
    private fun write(
        change: BookingFieldChange,
        input: BookingPlanInput,
        edit: BookingEdit,
    ): BookingEdit? {
        val plan = edit.plan
        return when (change.field) {
            "number" ->
                numberRange(
                    change.old,
                    plan.name,
                )?.let { edit.copy(plan = plan.copy(name = plan.name.replaceRange(it, change.new))) }
            "start" -> moment(change.new, zone(input.captured.startZone, input.zone))?.let { start(it, input, edit) }
            "end" -> moment(change.new, zone(input.captured.endZone, input.zone))?.let { end(it, plan) }?.let { edit.copy(plan = it) }
            "place" -> edit.copy(plan = plan.copy(place = change.new))
            "cost" -> {
                val parts = change.new.split(" ")
                val minor = parts[0].toLongOrNull()
                if (parts.size != 2 || minor == null) null else edit.copy(plan = plan.copy(costMinor = minor, currency = parts[1]))
            }
            "cancelBy" ->
                CancelBy.parse(change.new)?.let { edit.copy(plan = plan.copy(cancelBy = StoredCancelBy(it, input.zoneAssumed).text)) }
            else -> null
        }
    }

    private fun start(
        moment: Moment,
        input: BookingPlanInput,
        edit: BookingEdit,
    ): BookingEdit {
        val plan = edit.plan
        val start = moment.epoch
        if (start == null) {
            val loses = !plan.endIsOwnPlan && plan.end != null
            return edit.copy(
                plan = plan.copy(start = null, day = moment.day, end = plan.end.takeIf { !loses }),
                cleared = if (loses) listOf("end") else edit.cleared,
            )
        }
        // A plan that moves keeps its length, unless its new end is accepted too.
        val end = if (plan.endIsOwnPlan || plan.start == null) plan.end else plan.end?.let { it + (start - plan.start) }
        return edit.copy(plan = plan.copy(start = start, day = TripTime.localDate(start, zone(null, input.zone)), end = end))
    }

    private fun end(
        moment: Moment,
        plan: BookedPlan,
    ): BookedPlan? {
        val end = moment.epoch
        if (end != null) {
            val fits = plan.start?.let { end > it } ?: plan.endIsOwnPlan
            return if (fits) plan.copy(end = end, endDay = null) else null
        }
        val after = plan.day != null && plan.day < moment.day
        return if (after && (plan.endIsOwnPlan || !plan.hasNotes)) plan.copy(end = null, endDay = moment.day) else null
    }

    // Parts

    private data class Moment(
        val day: String,
        val epoch: Long?,
    )

    private fun zone(
        name: String?,
        fallback: String,
    ): ZoneId = name?.let(BookingShape::zone) ?: BookingShape.zone(fallback) ?: ZoneOffset.UTC

    private fun clock(
        epoch: Long,
        zone: ZoneId,
    ): String = TripTime.minuteOfDay(epoch, zone).let { "%02d:%02d".format(Locale.ROOT, it / 60, it % 60) }

    /** "date[ time[ zone]]", as [BookingChange] writes a start or an end. */
    private fun moment(
        text: String,
        fallback: ZoneId,
    ): Moment? {
        val parts = text.split(" ")
        if (TripTime.parseDay(parts[0]) == null) return null
        if (parts.size == 1) return Moment(parts[0], null)
        val minute = CancelBy.minute(parts[1]) ?: return null
        val zone = parts.getOrNull(2)?.let(BookingShape::zone) ?: fallback
        return TripTime.instant(parts[0], minute, zone)?.let { Moment(parts[0], it.epochSecond) }
    }

    /**
     * Where the name shows this number, however it is spaced ("BA 2490"). Three characters or more, one a digit, so that a
     * date or a word isn't taken for one.
     */
    private fun numberRange(
        number: String?,
        name: String,
    ): IntRange? {
        val key = BookingChange.key(number)?.takeIf { NUMBER.matches(it) && it.any(Char::isDigit) } ?: return null
        val pattern = "(?<![A-Za-z0-9])" + key.toList().joinToString("[ -]?") + "(?![A-Za-z0-9])"
        return Regex(pattern, RegexOption.IGNORE_CASE).find(name)?.range
    }

    private val NUMBER = Regex("[A-Z0-9]{3,10}")
}
