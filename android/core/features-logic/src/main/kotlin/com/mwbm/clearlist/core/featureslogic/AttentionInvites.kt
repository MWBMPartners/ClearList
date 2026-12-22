package com.mwbm.clearlist.core.featureslogic

/**
 * Which invitations the Groups tab says need attention (iOS `AttentionInvites`, UtilitiesAttentionInvites.swift; ClearList V2,
 * BRIEF §2.4). Invitations are links with no named recipient, so nobody is shown "invited": there is only a link this phone
 * opened and hasn't joined, and, for an owner, a link nobody has used that is about to run out or has. Pure: cases in
 * ios/ClearlistTests/AttentionInviteVectors.json.
 */
public object AttentionInvites {
    /** A link runs out "soon" within this, in seconds. */
    public const val SOON: Long = 48L * 60 * 60

    /** A link that ran out is mentioned for this long, then left alone: old rows are never deleted. */
    public const val REMEMBERED: Long = 7L * 24 * 60 * 60

    /** A `share_invites` row, times in epoch seconds. */
    public data class Link(
        val id: String,
        val listId: String,
        val created: Long,
        val expires: Long,
        val used: Boolean,
        val revoked: Boolean,
    )

    public enum class Kind { OPENED, EXPIRING, EXPIRED }

    public data class Row(
        val kind: Kind,
        val inviteId: String? = null,
        val listId: String? = null,
    )

    /**
     * The opened invitation first, then links running out (soonest first), then run out (latest first). Only a list's newest
     * link counts: an older one has been replaced.
     */
    public fun rows(
        opened: Boolean,
        links: List<Link>,
        dismissed: Set<String>,
        now: Long,
    ): List<Row> {
        val open =
            links
                .groupBy { it.listId }
                .values
                .map { same -> same.maxWith(compareBy<Link>({ it.created }, { it.id })) }
                .filter { !it.used && !it.revoked && it.id !in dismissed }
        val expiring =
            open
                .filter { it.expires > now && it.expires - now <= SOON }
                .sortedWith(compareBy<Link>({ it.expires }, { it.listId }))
        val expired =
            open
                .filter { it.expires <= now && now - it.expires < REMEMBERED }
                .sortedWith(compareByDescending<Link> { it.expires }.thenBy { it.listId })
        return listOfNotNull(Row(Kind.OPENED).takeIf { opened }) +
            expiring.map { Row(Kind.EXPIRING, it.id, it.listId) } +
            expired.map { Row(Kind.EXPIRED, it.id, it.listId) }
    }
}
