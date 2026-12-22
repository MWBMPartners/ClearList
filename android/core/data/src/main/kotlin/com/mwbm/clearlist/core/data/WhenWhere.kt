package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.CapturePlace
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import com.mwbm.clearlist.core.sync.PreferenceStore
import java.util.UUID

/** An item's dates and the place its photo was taken, as this person keeps them on this phone (V2 A12). */
public class WhenWhere(
    public val prefs: PreferenceStore,
    private val account: () -> String,
    public val places: PhotoPlaces,
    /** The signed-in user's id, whose items on a shared list remind here. */
    public val myUserId: () -> String? = { null },
    /** Arms the reminders again after a choice about them: nothing in the store changes, so nothing else would. */
    public val reschedule: () -> Unit = {},
) {
    public val reminders: DateReminderStore = DateReminderStore(prefs)

    /** A place near where the photo was taken; [matched] when its name and position agree with the photo. */
    public data class Option(
        val place: NearbyPlace,
        val matched: Boolean,
    )

    /**
     * Places near where the photo was taken whose name is like [name], best first (iOS `PlaceSuggestSheet.search`). Asked only
     * when the person opens the search.
     */
    public suspend fun find(
        item: UUID,
        facts: ItemFacts,
        name: String,
    ): List<Option> {
        val taken = CapturePlace.taken(facts)?.let(CapturePlace::fix) ?: return emptyList()
        if (name.isBlank()) return emptyList()
        val found = places.search(name.trim(), taken)
        val record = CaptureLocationStore(prefs, account()).forItem(item)
        val sign =
            PlaceMatch.Sign(
                lines = record?.lines.orEmpty(),
                fix = record?.fix ?: taken,
                takenAt = record?.takenAt,
                isCamera = true,
                isPoster = CapturePlace.isPoster(facts),
            )
        val answer =
            PlaceMatch.match(
                sign,
                found.mapIndexed {
                    i,
                    place,
                    ->
                    PlaceMatch.Found(i.toString(), place.name, lat = place.lat, lon = place.lon)
                },
            )
        val ranked = answer.options.mapNotNull { it.id.toIntOrNull() }
        val order = ranked + found.indices.filterNot { it in ranked }
        return order.take(PlaceMatch.MAX_OPTIONS).map { Option(found[it], answer.verdict == "matched" && it == ranked.firstOrNull()) }
    }
}
