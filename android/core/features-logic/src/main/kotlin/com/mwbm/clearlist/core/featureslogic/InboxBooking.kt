package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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

    // Reviewing an action. A proposed action about bookings already on a trip has parts: each difference on each plan,
    // each cancellation, and each plan of a `trip.add_plans` that isn't on a trip yet. Every part is answered on its own;
    // the action closes only when none is left.

    /** One plan on a trip against one of the message's bookings. */
    public data class Pairing(
        /** The id the action would add that booking under; null when the message gives none. */
        val message: String?,
        /** The plan on the trip. */
        val plan: String,
        val input: BookingPlanInput,
    )

    public data class Review(
        /** The first pairing with a part to answer. */
        val next: Int? = null,
        /** The keys of the changes and cancellations not yet answered. */
        val open: List<String> = emptyList(),
        /** The only plans a confirmation may add now; empty when it adds what it says, or nothing. */
        val add: List<String> = emptyList(),
        /** Confirming the action as it stands would add a plan twice, or apply what wasn't accepted. */
        val holdsConfirm: Boolean = false,
        /** "reviewed" or "dismiss" once every part is answered (§15.7). */
        val closes: String? = null,
    )

    /** What a comparison asks the person. An answered part is never asked, or applied, again. */
    public fun keys(
        plan: String,
        result: BookingChangeResult,
    ): List<String> =
        when (result.verdict) {
            "unrelated" -> emptyList()
            "cancellation" -> listOf("$plan|cancel")
            else -> result.changes.map { "$plan|${it.field}|${it.new}" }
        }

    private class Match(
        val rank: List<Int>,
        val index: Int,
        val result: BookingChangeResult,
    )

    /**
     * The pairings that are one booking: each plan is at most one of the message's, and each of the message's at most one
     * plan. A shared reference alone matches every leg to every other, so the surer pairs are taken first: one that names
     * the plan (its title or number), then one that brings no number the plan doesn't show, then one with more than the
     * reference agreeing, then the closer.
     */
    private fun matches(pairings: List<Pairing>): List<Match> {
        val found =
            pairings.mapIndexedNotNull { index, pairing ->
                val comparison = BookingPlan.compare(pairing.input)
                val result = comparison.result
                if (result.verdict == "unrelated") return@mapIndexedNotNull null
                val captured = pairing.input.captured
                val number = BookingPlan.facts(pairing.input).number
                val title = BookingChange.key(captured.title)
                val named =
                    (title != null && title == BookingChange.key(pairing.input.plan.name)) ||
                        (number != null && BookingChange.key(number) == BookingChange.key(captured.number))
                Match(
                    listOf(
                        if (named) 0 else 1,
                        if (comparison.unplacedNumber == null) 0 else 1,
                        if (result.reasons.firstOrNull() == "uncorroborated") 1 else 0,
                        result.changes.size,
                        index,
                    ),
                    index,
                    result,
                )
            }
        val plans = HashSet<String>()
        val messages = HashSet<String>()
        return found
            .sortedWith { a, b -> a.rank.indices.firstNotNullOfOrNull { (a.rank[it] - b.rank[it]).takeIf { d -> d != 0 } } ?: 0 }
            .filter { match ->
                val pairing = pairings[match.index]
                val free = pairing.plan !in plans && (pairing.message == null || pairing.message !in messages)
                if (free) {
                    plans.add(pairing.plan)
                    pairing.message?.let { messages.add(it) }
                }
                free
            }.sortedBy { it.index }
    }

    /** [adds] for `trip.add_plans`, with [messages] the ids of the plans it would add. [answers]: true for a part accepted. */
    public fun review(
        adds: Boolean,
        cancels: Boolean,
        messages: List<String>,
        pairings: List<Pairing>,
        answers: Map<String, Boolean>,
    ): Review {
        var next: Int? = null
        val open = ArrayList<String>()
        // The messages' bookings that are on a trip already.
        val onTrip = HashSet<String>()
        val matched = matches(pairings)
        var asked = false
        for (match in matched) {
            val index = match.index
            val result = match.result
            val pairing = pairings[index]
            pairing.message?.let { onTrip.add(it) }
            val parts = keys(pairing.plan, result)
            asked = asked || parts.isNotEmpty()
            val unanswered = parts.filter { it !in answers && it !in open }
            if (unanswered.isNotEmpty() && next == null) next = index
            open += unanswered
        }
        val fresh = if (adds && !cancels && matched.isNotEmpty()) messages.filter { it !in onTrip } else emptyList()
        // A message that only repeats what the trip says asks nothing, and stays as any other.
        val reviewing = asked || answers.isNotEmpty() || (fresh.isNotEmpty() && onTrip.isNotEmpty())
        val add = if (reviewing && open.isEmpty()) fresh else emptyList()
        val holds = reviewing && (!adds || add.isEmpty())
        val closes = if (reviewing && open.isEmpty() && fresh.isEmpty()) dismissal(answers) else null
        return Review(next, open, add, holds, closes)
    }

    /**
     * Whether what the message said may now be kept on [plan]: nothing on it is left to answer and something was accepted.
     * Kept sooner, the changes still to answer would read as the person's own edits.
     */
    public fun remembers(
        plan: String,
        result: BookingChangeResult,
        answers: Map<String, Boolean>,
    ): Boolean = keys(plan, result).all { it in answers } && answers.any { it.value && it.key.startsWith("$plan|") }

    /** How closing the action records it: "If they accept none, use `dismiss`" (§15.7). */
    public fun dismissal(answers: Map<String, Boolean>): String = if (answers.values.any { it }) "reviewed" else "dismiss"

    /** [payload] with only the plans whose ids are in [ids], each beside its own id. Unchanged if it holds none of them. */
    public fun narrowed(
        payload: JsonObject,
        ids: List<String>,
    ): JsonObject {
        val allIDs = (payload["new_ids"] as? JsonObject)?.toMutableMap() ?: return payload
        val result = payload.toMutableMap()
        for (key in listOf("plans", "events")) {
            val plans = result[key] as? JsonArray ?: continue
            val planIDs = allIDs[key] as? JsonArray ?: continue
            if (plans.size != planIDs.size) continue
            val kept =
                planIDs.indices.filter { index ->
                    val id = (planIDs[index] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    id != null && id.lowercase() in ids
                }
            if (kept.isEmpty()) continue
            result[key] = JsonArray(kept.map { plans[it] })
            allIDs[key] = JsonArray(kept.map { planIDs[it] })
        }
        result["new_ids"] = JsonObject(allIDs)
        return JsonObject(result)
    }

    /**
     * The message describes a booking the action no longer adds: the person was left with only the new plans. One of those
     * sharing its booking reference with a plan on the trip is added all the same.
     */
    public fun isNarrowed(
        planIDs: List<String>,
        described: List<String>,
    ): Boolean {
        val ids = planIDs.map { it.lowercase() }.toSet()
        return ids.isNotEmpty() && described.any { it.lowercase() !in ids }
    }
}
