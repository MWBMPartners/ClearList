package com.mwbm.clearlist.core.common

import java.util.UUID

/**
 * Identifier rules shared with iOS (API_CONTRACT §0.3, SYNC_SPEC §1.2).
 * iOS often sends UPPERCASE UUIDs; Postgres returns lowercase. Android always
 * sends lowercase and compares without regard to case.
 */
public object Ids {
    /** The wire form: lowercase, hyphenated. */
    public fun wire(id: UUID): String = id.toString()

    /** Any-case UUID text, or null when it isn't one. */
    public fun parse(value: String?): UUID? = value?.takeIf { UUID_PATTERN.matches(it) }?.let { UUID.fromString(it) }

    /** User ids (`last_modified_by`, `assignee_id`, presence keys) compared as lowercase text. */
    public fun sameUser(
        a: String?,
        b: String?,
    ): Boolean = a != null && b != null && a.lowercase() == b.lowercase()

    // UUID.fromString accepts short groups like "1-2-3-4-5"; the server never does.
    private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
}
