package com.mwbm.clearlist.core.featureslogic

/**
 * F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md): how often a suggestion was kept as offered, counted on this
 * device only. Nothing is sent: Send Feedback puts one line of these counts under the email the person writes, where they see
 * it and can delete it. iOS: `SuggestionTally` in `UtilitiesSuggestionTally.swift`.
 */
public data class SuggestionTally(
    val counts: Map<String, Int> = emptyMap(),
) {
    /** The suggestions counted, in the order the line says them. */
    public enum class Kind(
        public val raw: String,
        public val label: String,
    ) {
        /** A stay's stop suggested from where its hotel is (F6 §2). */
        HOTEL_STOP("hotel-stop", "hotel stops"),

        /** A stay's stop suggested on opening Add Stay on the trip: the first with nights left (F6 §2, Add Next Stay). */
        NEXT_STOP("next-stop", "next stops"),

        /** A place's share of a new trip's days (F7 §1). */
        TRIP_DAYS("trip-days", "trip days"),
    }

    public fun kept(kind: Kind): Int = counts[key(kind, true)] ?: 0

    public fun changed(kind: Kind): Int = counts[key(kind, false)] ?: 0

    /** One suggestion resolved: taken as offered, or changed to something else. */
    public fun record(
        kind: Kind,
        kept: Boolean,
    ): SuggestionTally {
        val key = key(kind, kept)
        return copy(counts = counts + (key to (counts[key] ?: 0) + 1))
    }

    /** "Suggestions kept as offered: hotel stops 9 of 12, trip days 3 of 4." Null before any. */
    public val line: String?
        get() {
            val parts =
                Kind.entries.mapNotNull { kind ->
                    val shown = kept(kind) + changed(kind)
                    if (shown == 0) null else "${kind.label} ${kept(kind)} of $shown"
                }
            return if (parts.isEmpty()) null else "Suggestions kept as offered: ${parts.joinToString(", ")}."
        }

    /** Send Feedback's link: [base] (a mailto with its subject), with the line under room to write, when there is one. */
    public fun feedbackMail(base: String): String {
        val line = line ?: return base
        return base + "&body=" + percentEncoded("\n\n\n---\n" + line)
    }

    private fun key(
        kind: Kind,
        kept: Boolean,
    ): String = "${kind.raw}." + if (kept) "kept" else "changed"

    public companion object {
        /** iOS's UserDefaults key; Android's preference store keeps the counts under it too. */
        public const val KEY: String = "clearlist.suggestionTally"

        /** Every byte but A–Z, a–z, 0–9 and `-._~` as %XX (RFC 3986's unreserved), as iOS encodes it too. */
        public fun percentEncoded(text: String): String =
            text.toByteArray(Charsets.UTF_8).joinToString("") { signed ->
                val byte = signed.toInt() and 0xFF
                val unreserved = byte in 0x41..0x5A || byte in 0x61..0x7A || byte in 0x30..0x39 || byte.toChar() in "-._~"
                if (unreserved) byte.toChar().toString() else "%" + HEX[byte shr 4] + HEX[byte and 0xF]
            }

        /** Hex digits by hand, not `String.format`: the same on every locale and on ART. */
        private const val HEX = "0123456789ABCDEF"
    }
}
