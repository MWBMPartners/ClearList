package com.mwbm.clearlist.core.featureslogic

// The Ideas board's pure rules (holiday plan M9.4, docs/plans/designs/M9c-votes-web-trip.md A5): the board order, the
// tallies and the vote button's words. A line for line port of iOS `UtilitiesPlanVotes.swift`; both read the same vectors,
// `IdeaOrderVectors.json`. No regex, ids compare as UTF-8 bytes, so it behaves the same on the JVM and on ART.

/** One idea's votes: how many people want it, and whether this account does (iOS `VoteTally`, UtilitiesPlanVotes.swift:14-17). */
public data class VoteTally(
    val count: Int,
    val mine: Boolean,
)

/** What the board needs to order an idea. [id] is a lowercase UUID string (iOS `IdeaSlot`, UtilitiesPlanVotes.swift:20-24). */
public data class IdeaSlot(
    val id: String,
    val sortOrder: Int,
    val crossedOut: Boolean,
)

public object IdeaOrder {
    /**
     * Ideas in board order. `tallies == null` (a personal trip, or votes unavailable): (sortOrder, id), exactly today's
     * `TripPlanEdits.ideas` order. Otherwise: weight descending, then sortOrder, then id (bytewise, lowercase). The weight is
     * 0 for a crossed-out idea, else its count; an idea without a tally weighs 0 (UtilitiesPlanVotes.swift:26-44).
     */
    public fun sorted(
        ideas: List<IdeaSlot>,
        tallies: Map<String, VoteTally>?,
    ): List<String> {
        fun weight(idea: IdeaSlot): Long =
            if (tallies == null ||
                idea.crossedOut
            ) {
                0L
            } else {
                (tallies[idea.id.lowercase()]?.count ?: 0).toLong()
            }

        val keys = ideas.associateWith { it.id.lowercase().encodeToByteArray() }
        val order =
            Comparator<IdeaSlot> { a, b ->
                val byWeight = weight(b).compareTo(weight(a))
                if (byWeight != 0) return@Comparator byWeight
                val bySort = a.sortOrder.compareTo(b.sortOrder)
                if (bySort != 0) return@Comparator bySort
                compareBytes(keys.getValue(a), keys.getValue(b))
            }
        return ideas.sortedWith(order).map { it.id }
    }

    /** Unsigned lexicographic order, like Swift's `Array<UInt8>.lexicographicallyPrecedes`. */
    private fun compareBytes(
        a: ByteArray,
        b: ByteArray,
    ): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return a.size.compareTo(b.size)
    }
}

/** One server row of `plan_votes`: the item, the user and whether they want it. */
public data class VoteRow(
    val item: String,
    val user: String,
    val voted: Boolean,
)

public object VoteTallies {
    /**
     * Server rows plus this account's pending values -> tallies per item id (lowercase). Only `voted` rows count, once per
     * person; `pending[item]` replaces this account's own row at once. Every item seen in [rows] or [pending] has an entry,
     * with count 0 when nobody wants it (UtilitiesPlanVotes.swift:46-65).
     */
    public fun make(
        rows: List<VoteRow>,
        pending: Map<String, Boolean>,
        me: String,
    ): Map<String, VoteTally> {
        val mine = me.lowercase()
        val voters = LinkedHashMap<String, MutableSet<String>>()
        for (row in rows) {
            val set = voters.getOrPut(row.item.lowercase()) { LinkedHashSet() }
            if (row.voted) set.add(row.user.lowercase())
        }
        for ((item, voted) in pending) {
            val set = voters.getOrPut(item.lowercase()) { LinkedHashSet() }
            if (voted) set.add(mine) else set.remove(mine)
        }
        return voters.mapValues { (_, set) -> VoteTally(count = set.size, mine = mine in set) }
    }
}

public object VoteText {
    /**
     * The vote button's accessibility value: "No votes", "Your vote", "1 vote", "3 votes, including yours". iOS writes these
     * as plain literals, not catalogue keys (UtilitiesPlanVotes.swift:67-77), so they stay literals here.
     */
    public fun value(tally: VoteTally): String =
        when {
            tally.count <= 0 && !tally.mine -> "No votes"
            tally.count <= 1 && tally.mine -> "Your vote"
            tally.count == 1 -> "1 vote"
            !tally.mine -> "${tally.count} votes"
            else -> "${tally.count} votes, including yours"
        }
}
