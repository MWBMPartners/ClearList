package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.TripHubFacts
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import java.util.UUID

/** A trip with seven saved places, more than the card shows at first; [empty] has none. */
internal object SavedPlacesSample {
    val trip = ClearList(id = UUID(0, 1), name = "Italy", layout = TripLayout.ITINERARY)

    private fun item(
        id: Long,
        name: String,
        place: String? = null,
    ) = ListItem(
        id = UUID(2, id),
        name = name,
        place = place?.let { Place(it, latitude = id.toDouble(), longitude = id.toDouble()) },
    )

    val items: List<ListItem> =
        listOf(
            item(1, "Gelato crawl"),
            item(2, "See the ruins", "Roman Forum and Palatine Hill archaeological area"),
            item(3, "Lunch", "Trattoria da Enzo"),
            item(4, "Aqueduct walk"),
            item(5, "Borghese Gallery"),
            item(6, "Trevi Fountain"),
            item(7, "Vineyard"),
        )

    val facts = TripHubFacts(trip, listOf(trip), mapOf(trip.id to items))

    val empty = TripHubFacts(trip, listOf(trip), emptyMap())
}
