package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.network.TripAiChanges
import com.mwbm.clearlist.core.network.TripAiSuggestion
import java.time.DateTimeException
import java.time.Duration
import java.time.ZoneId
import java.util.UUID

// The edit sheet's form for an AI suggestion (AI trips A2; iOS UtilitiesTripAIEditForm.swift, `TripAIEditForm`; API_CONTRACT §3.30
// `edit`), as a pure value: what the person changed becomes [TripAiChanges] (only what differs, the time group all together), and
// what the server would refuse is a [TripAiEditForm.problem] the sheet shows first (`name` 1-200, a timed draft on a day of its
// stop, an end after its start and at most 8 hours later). Times are read in the chosen stop's zone.

/** A stop a draft can be edited onto: its days and its zone. */
public data class TripAiEditStop(
    val id: UUID,
    val name: String,
    val days: List<String>,
    val zoneId: String,
) {
    public val zone: ZoneId? get() = zoneOf(zoneId)
}

private fun zoneOf(id: String): ZoneId? =
    try {
        ZoneId.of(id)
    } catch (_: DateTimeException) {
        null
    }

public data class TripAiEditForm(
    val original: TripAiSuggestion,
    val stops: List<TripAiEditStop>,
    val name: String,
    val stopId: UUID,
    /** The day, null for an Idea. */
    val day: String?,
    val timed: Boolean,
    val startMinute: Int,
    val endMinute: Int,
    val travelMode: String,
) {
    public enum class Problem { NAME, ENDS, TOO_LONG, DAY }

    public val stop: TripAiEditStop? get() = stops.firstOrNull { it.id == stopId }

    private val zone: ZoneId get() = stop?.zone ?: zoneOf(original.zone) ?: ZoneId.systemDefault()

    /** The instants the form asks for (null when untimed or without a day). */
    private val instants: Pair<java.time.Instant, java.time.Instant>? get() {
        val day = day ?: return null
        if (!timed) return null
        val start = TripTime.instant(day, startMinute, zone) ?: return null
        val end = TripTime.instant(day, endMinute, zone) ?: return null
        return start to end
    }

    public val trimmedName: String get() = name.trim { it.isWhitespace() }

    /** What the server would refuse, first problem only. */
    public val problem: Problem? get() {
        if (trimmedName.isEmpty() || trimmedName.codePointCount(0, trimmedName.length) > MAX_NAME_SCALARS) return Problem.NAME
        val day = day
        val stop = stop
        if (day != null && stop != null && day !in stop.days) return Problem.DAY
        if (timed && day == null) return Problem.DAY
        val instants = instants
        if (timed && instants != null) {
            val span = Duration.between(instants.first, instants.second)
            if (span.isZero || span.isNegative) return Problem.ENDS
            if (span > Duration.ofMinutes(MAX_MINUTES.toLong())) return Problem.TOO_LONG
        } else if (timed) {
            return Problem.ENDS
        }
        return null
    }

    /** Only what differs from the draft; null when nothing does (or the form has a problem). */
    public val changes: TripAiChanges? get() {
        if (problem != null) return null
        val instants = instants
        val wanted =
            TripAiChanges.Time(
                day,
                if (timed) instants?.first else null,
                if (timed) instants?.second else null,
            )
        val was = TripAiChanges.Time(original.dayDate, original.startAt, original.endAt)
        val out =
            TripAiChanges(
                name = trimmedName.takeIf { it != original.name },
                listId = stopId.takeIf { it != original.listId },
                travelMode = travelMode.takeIf { it != original.travelMode },
                time = wanted.takeIf { it != was || stopId != original.listId },
            )
        return out.takeUnless { it.isEmpty }
    }

    /** The stop chosen, with the day kept when the new stop has it and else its first (the picker's behaviour). */
    public fun withStop(id: UUID): TripAiEditForm {
        val next = copy(stopId = id)
        val days = next.stop?.days ?: return next
        return if (next.day != null && next.day !in days) next.copy(day = days.firstOrNull()) else next
    }

    public companion object {
        public const val MAX_MINUTES: Int = 8 * 60
        public const val MAX_NAME_SCALARS: Int = 200
        private const val DEFAULT_START: Int = 9 * 60

        public fun of(
            draft: TripAiSuggestion,
            stops: List<TripAiEditStop>,
        ): TripAiEditForm {
            val zone = stops.firstOrNull { it.id == draft.listId }?.zone ?: zoneOf(draft.zone) ?: ZoneId.systemDefault()
            val start = draft.startAt?.let { TripTime.minuteOfDay(it, zone) } ?: DEFAULT_START
            val end =
                draft.endAt?.let { TripTime.minuteOfDay(it, zone) }
                    ?: minOf(23 * 60 + 59, (if (draft.startAt == null) DEFAULT_START else start) + 60)
            return TripAiEditForm(
                original = draft,
                stops = stops,
                name = draft.name,
                stopId = draft.listId,
                day = draft.dayDate,
                timed = draft.startAt != null,
                startMinute = start,
                endMinute = end,
                travelMode = draft.travelMode,
            )
        }
    }
}
