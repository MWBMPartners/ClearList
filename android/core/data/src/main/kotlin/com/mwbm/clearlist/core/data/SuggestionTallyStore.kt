package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import java.io.IOException

/**
 * F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md): this device's [SuggestionTally], under iOS's key
 * [SuggestionTally.KEY] (iOS `SuggestionTally.onDevice` / `recordOnDevice`, UtilitiesSuggestionTally.swift). Nothing is synced or
 * sent; Settings ▸ Send Feedback puts its line under the email the person writes.
 *
 * iOS keeps a `[String: Int]` dictionary; here one text, `hotel-stop.kept=3,trip-days.changed=1`. Text that isn't that reads as
 * no counts, as iOS's `as? [String: Int] ?? [:]` does.
 */
public object SuggestionTallyStore {
    /** This device's tally (iOS `SuggestionTally.onDevice`). */
    public fun tally(settings: AppSettings): SuggestionTally = decode(settings[AppSetting.SUGGESTION_TALLY])

    /** Counts one suggestion resolved on this device (iOS `SuggestionTally.recordOnDevice(_:kept:)`). */
    public suspend fun record(
        settings: AppSettings,
        kind: SuggestionTally.Kind,
        kept: Boolean,
    ): Unit = record(settings, listOf(kind to kept))

    /**
     * Counts each of [resolved] (a suggestion's kind, and whether it was kept as offered) in one write. A write that fails is
     * dropped: a count never stops what the user did (iOS's `UserDefaults.set` can't fail).
     */
    public suspend fun record(
        settings: AppSettings,
        resolved: List<Pair<SuggestionTally.Kind, Boolean>>,
    ) {
        if (resolved.isEmpty()) return
        val tally = resolved.fold(tally(settings)) { counted, (kind, kept) -> counted.record(kind, kept) }
        try {
            settings.set(AppSetting.SUGGESTION_TALLY, encode(tally))
        } catch (_: IOException) {
            // Not counted.
        }
    }

    /** The counts in [text]; none when any entry isn't `name=count` (a name of a–z, `.` and `-`; a count of digits that fits). */
    public fun decode(text: String): SuggestionTally {
        if (text.isEmpty()) return SuggestionTally()
        val counts = mutableMapOf<String, Int>()
        for (entry in text.split(',')) {
            val name = entry.substringBefore('=', missingDelimiterValue = "")
            val digits = entry.substringAfter('=', missingDelimiterValue = "")
            val named = name.isNotEmpty() && name.all { it in 'a'..'z' || it == '.' || it == '-' }
            val count = digits.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()
            if (!named || count == null || name in counts) return SuggestionTally()
            counts[name] = count
        }
        return SuggestionTally(counts)
    }

    /** [tally] as stored, its names in order so the same counts always read the same. */
    public fun encode(tally: SuggestionTally): String =
        tally.counts.entries
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}=${it.value}" }
}
