package com.mwbm.clearlist.core.common

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Timestamps and ids of the AI trip wire (AI trips A1; iOS `TripAIStamp`, ServicesTripAIWire.swift): whole-second UTC `Z`
 * both ways, and lowercase ids. A stamp is dropped to the whole second, never rounded up, so it can't sit in the future of
 * what the server wrote.
 */
public object TripAiStamp {
    /** A reply's timestamp: any form [SupabaseTimestamp] reads, dropped to the whole second; null for anything else. */
    public fun parse(text: String?): Instant? = SupabaseTimestamp.parse(text)?.let(::wholeSecond)

    /** [instant] dropped to the whole second (`Instant` keeps its nanoseconds positive, so this rounds down). */
    public fun wholeSecond(instant: Instant): Instant = instant.truncatedTo(ChronoUnit.SECONDS)

    /** `yyyy-MM-dd'T'HH:mm:ss'Z'`, rounded down to the whole second. */
    public fun string(instant: Instant): String = SupabaseTimestamp.format(wholeSecond(instant))

    /** The lowercase wire form of an id. */
    public fun lower(id: UUID): String = Ids.wire(id)
}
