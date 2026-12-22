package com.mwbm.clearlist.core.featureslogic

// What a booking read by the Smart Inbox adds to the plan it files, and when a new confirmation is about a booking already
// on a trip and has something to ask (ClearList V2 G1; API_CONTRACT §15.1, §18.4). iOS UtilitiesInboxBooking.swift, on
// ios/ClearlistTests/InboxBookingVectors.json. Pure.

public object InboxBooking {
    public data class Stamp(
        /** [StoredCancelBy.text]. */
        val cancelBy: String? = null,
        val said: BookingSaid? = null,
    )

    /**
     * The import's cancel-by date is the booking's, so only its first plan takes it: one deadline, not one for each leg.
     * [facts] is what was read for each booking, with the id of its plan (lower case).
     */
    public fun stamp(
        planID: String,
        isFirst: Boolean,
        facts: List<Pair<String?, BookingFacts>>,
        cancelBy: String?,
        zoneAssumed: Boolean,
        sentAt: Long?,
    ): Stamp {
        val by = if (isFirst) CancelBy.parse(cancelBy) else null
        val read = facts.firstOrNull { it.first == planID.lowercase() }?.second
        val said = if (by == null) read else read?.copy(cancelBy = by.text)
        return Stamp(by?.let { StoredCancelBy(it, zoneAssumed).text }, said?.let { BookingSaid(it, sentAt) })
    }

    /**
     * The first of [inputs] (a plan against what the message says) with something to ask the person: a cancellation, or a
     * field that reads differently.
     */
    public fun offer(inputs: List<BookingPlanInput>): Int? =
        inputs
            .indexOfFirst { input ->
                val result = BookingPlan.compare(input).result
                result.verdict == "cancellation" || (result.verdict != "unrelated" && result.changes.isNotEmpty())
            }.takeIf { it >= 0 }
}
