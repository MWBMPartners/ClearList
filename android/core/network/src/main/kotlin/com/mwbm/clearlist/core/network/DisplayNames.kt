package com.mwbm.clearlist.core.network

/** `set_display_name`'s rule, checked before any request (iOS `validatedDisplayName`, API_CONTRACT §1.4). */
public object DisplayNames {
    /** The limit in Postgres `length`, i.e. Unicode scalars. */
    public const val MAX_LENGTH: Int = 60
    public const val RULE: String = "Your name must be 1 to $MAX_LENGTH characters long."

    /** The trimmed name, or [SupabaseError.InvalidInput] with [RULE]. */
    public fun validated(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length) > MAX_LENGTH) throw SupabaseError.InvalidInput(RULE)
        return trimmed
    }
}
