package com.mwbm.clearlist.core.data

/** A calendar a test fills. [read] and [write] are the access given; [revoked] makes every call refuse, as access taken away does. */
public class FakePhoneCalendar(
    public var read: Boolean = true,
    public var write: Boolean = true,
) : PhoneCalendar {
    public val events: MutableList<PhoneEvent> = mutableListOf()
    public val removed: MutableList<Long> = mutableListOf()

    /** How many reads have been asked for. */
    public var reads: Int = 0
    public var revoked: Boolean = false

    override fun canRead(): Boolean = read && !revoked

    override fun canWrite(): Boolean = canRead() && write

    override suspend fun overlapping(
        from: Long,
        to: Long,
    ): List<PhoneEvent>? {
        if (!canRead()) return null
        reads++
        return events.filter { it.start <= to && it.end >= from }
    }

    override suspend fun latestEventId(): Long? = if (canRead()) events.maxOfOrNull { it.id } ?: 0L else null

    override suspend fun addedSince(
        after: Long,
        title: String,
        start: Long,
    ): List<PhoneEvent>? =
        if (canRead()) events.filter { it.id > after && ((title.isNotEmpty() && it.title == title) || it.start == start) } else null

    override suspend fun event(id: Long): PhoneEventLookup =
        if (!canRead()) {
            PhoneEventLookup.NoAccess
        } else {
            events.firstOrNull { it.id == id }?.let { PhoneEventLookup.Found(it) } ?: PhoneEventLookup.Gone
        }

    override suspend fun remove(id: Long): Boolean? {
        if (!canWrite()) return null
        removed += id
        return events.removeAll { it.id == id }
    }
}
