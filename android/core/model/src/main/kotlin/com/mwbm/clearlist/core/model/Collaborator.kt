package com.mwbm.clearlist.core.model

/** A participant in a shared list, behind the list header's avatars (iOS `Collaborator`). */
public data class Collaborator(
    /** Supabase user id. */
    val id: String,
    val name: String,
    val isCurrentUser: Boolean,
) {
    val avatarColorHex: String get() = avatarColorHex(id)

    public companion object {
        public val avatarPalette: List<String> = listOf("#2DD4BF", "#007AFF", "#5856D6", "#AF52DE", "#FF6B6B", "#34C759", "#FF9500")

        /**
         * Palette colour for a user id, or a display name where only the name is
         * known (activity feed). The same key gets the same colour on every device,
         * iOS included.
         */
        public fun avatarColorHex(key: String): String = avatarPalette[avatarPaletteIndex(stableHash(key))]

        /** 64-bit FNV-1a over the UTF-8 bytes, as a signed value like iOS's `Int(truncatingIfNeeded:)`. */
        public fun stableHash(key: String): Long {
            var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
            for (byte in key.toByteArray(Charsets.UTF_8)) {
                hash = (hash xor (byte.toLong() and 0xFF)) * 0x100000001b3L
            }
            return hash
        }

        /** The hash's unsigned magnitude modulo the palette size; defined for [Long.MIN_VALUE] too. */
        public fun avatarPaletteIndex(hash: Long): Int {
            val magnitude = if (hash < 0) 0uL - hash.toULong() else hash.toULong()
            return (magnitude % avatarPalette.size.toULong()).toInt()
        }
    }
}
