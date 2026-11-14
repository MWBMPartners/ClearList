package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** What a trip screen shows in the zone note's place (iOS `TripZoneBanner`: `trip-zone-note` or `trip-zone-none`). */
public sealed interface TripZoneBanner {
    /** The one line, and what TalkBack reads instead. */
    public data class Note(
        val text: String,
        val spoken: String,
    ) : TripZoneBanner

    /** "Times follow this phone's time zone."; [canAddPlace] shows the "Add a Place" button (the person can edit). */
    public data class Zoneless(
        val canAddPlace: Boolean,
    ) : TripZoneBanner
}

/**
 * Time zones on trip screens (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §3.3-3.4; iOS
 * `TripZoneText`, UtilitiesTripZone.swift): the pure words of the trip-wide zone note ("Tokyo time (GMT+9) · 8 h ahead of
 * you"), its spoken form and the Item Details footer. The strings are literals, as [TripText.yourTime] is; [TripZoneTest]
 * pins them. The device zone itself is the caller's (`DeviceZone` in `:core:platform`, T10), passed in as a [ZoneId].
 */
public object TripZoneText {
    /**
     * `GMT` for 0; else `GMT+9`, `GMT-3`, `GMT+5:30`, `GMT+12:45` (ASCII sign, hours without a leading zero, `:mm` when the
     * minutes aren't 0; seconds are ignored).
     */
    public fun gmt(offsetSeconds: Int): String {
        val minutes = Math.abs(offsetSeconds) / 60
        if (minutes == 0) return "GMT"
        val hours = minutes / 60
        val rest = minutes % 60
        val tail = if (rest == 0) "" else ":" + (if (rest < 10) "0" else "") + rest
        return "GMT" + (if (offsetSeconds < 0) "-" else "+") + hours + tail
    }

    /**
     * The city of a zone id: null for ids without `/` and for `Etc/...`; else the last component with `_` as a space
     * (`America/Argentina/Buenos_Aires` -> `Buenos Aires`).
     */
    public fun city(zoneId: String): String? {
        if (!zoneId.contains('/') || zoneId.startsWith("Etc/")) return null
        val last = zoneId.substringAfterLast('/')
        return last.takeIf { it.isNotEmpty() }?.replace('_', ' ')
    }

    /** `"<city> time (<gmt>)"`, or the GMT text alone when the zone has no city. */
    public fun label(
        zone: ZoneId,
        at: Instant,
    ): String {
        val gmtText = gmt(offsetSeconds(zone, at))
        return city(zone.id)?.let { "$it time ($gmtText)" } ?: gmtText
    }

    /**
     * The moment the note's difference is read at: [now] when the stop has no days or today (in [zone]) is one of them;
     * noon of the first day when today is before them; noon of the last when after. A trip viewed in November about June
     * reads June's offsets, not November's.
     */
    public fun referenceInstant(
        days: List<String>,
        zone: ZoneId,
        now: Instant,
    ): Instant {
        val first = days.firstOrNull() ?: return now
        val last = days.last()
        val today = TripTime.localDate(now, zone)
        if (today < first) return TripTime.noon(first, zone) ?: now
        if (today > last) return TripTime.noon(last, zone) ?: now
        return now
    }

    private fun offsetSeconds(
        zone: ZoneId,
        at: Instant,
    ): Int = zone.rules.getOffset(at).totalSeconds

    /** Stop offset minus device offset, in seconds, at the reference instant. */
    private fun difference(
        stopZone: ZoneId,
        deviceZone: ZoneId,
        at: Instant,
    ): Int = offsetSeconds(stopZone, at) - offsetSeconds(deviceZone, at)

    /** `"Tokyo time (GMT+9) · 8 h ahead of you"` (or `behind you`); null when the offsets are the same. */
    public fun note(
        stopZone: ZoneId,
        deviceZone: ZoneId,
        days: List<String>,
        now: Instant,
    ): String? {
        val at = referenceInstant(days, stopZone, now)
        val d = difference(stopZone, deviceZone, at)
        if (d == 0) return null
        return "${label(stopZone, at)} · ${TripText.duration(Math.abs(d) / 60)} ${if (d > 0) "ahead of" else "behind"} you"
    }

    /** `"Times are Tokyo time, 8 hours ahead of you"`; `"Times are GMT+9, …"` without a city. Null when the same. */
    public fun spokenNote(
        stopZone: ZoneId,
        deviceZone: ZoneId,
        days: List<String>,
        now: Instant,
    ): String? {
        val at = referenceInstant(days, stopZone, now)
        val d = difference(stopZone, deviceZone, at)
        if (d == 0) return null
        val name = city(stopZone.id)?.let { "$it time" } ?: gmt(offsetSeconds(stopZone, at))
        return "Times are $name, ${TravelText.spoken(Math.abs(d) / 60)} ${if (d > 0) "ahead of" else "behind"} you"
    }

    /**
     * Item Details' footer: `"Times are Tokyo time (GMT+9)."`, plus `" Starts at 09:30 your time."` when a start is set;
     * null when the offsets are the same.
     */
    public fun planFooter(
        stopZone: ZoneId,
        deviceZone: ZoneId,
        start: Instant?,
        days: List<String>,
        now: Instant,
        locale: Locale = Locale.getDefault(),
    ): String? {
        val at = referenceInstant(days, stopZone, now)
        if (difference(stopZone, deviceZone, at) == 0) return null
        var footer = "Times are ${label(stopZone, at)}."
        if (start != null) footer += " Starts at ${TripText.time(start, deviceZone, locale)} your time."
        return footer
    }

    /**
     * Whether the zone-less note ([ZONELESS_TEXT]) replaces the zone note: the node has no own or inherited zone and at least
     * one timed plan.
     */
    public fun showsZonelessNote(
        hasZone: Boolean,
        timedPlanCount: Int,
    ): Boolean = !hasZone && timedPlanCount > 0

    /**
     * The zone note's place (iOS `TripZoneText.banner`): the zone-less note when the node has no zone and a timed plan, else the
     * note when the stop's zone differs from the phone's at the reference instant, else nothing. [timedPlanCount] counts the
     * node's plans with a start time on any day, crossed-out ones and Ideas with a remembered time included.
     */
    public fun banner(
        stopZone: ZoneId,
        hasZone: Boolean,
        timedPlanCount: Int,
        deviceZone: ZoneId,
        days: List<String>,
        now: Instant,
        canEdit: Boolean,
    ): TripZoneBanner? {
        if (showsZonelessNote(hasZone, timedPlanCount)) return TripZoneBanner.Zoneless(canEdit)
        if (!hasZone) return null
        val text = note(stopZone, deviceZone, days, now) ?: return null
        val spoken = spokenNote(stopZone, deviceZone, days, now) ?: return null
        return TripZoneBanner.Note(text, spoken)
    }

    public const val ZONELESS_TEXT: String = "Times follow this phone's time zone."
    public const val ADD_PLACE_TEXT: String = "Add a Place"
}
