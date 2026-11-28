package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * [Place] as the list-metadata journal stores it (`core/model` has no serialization plugin; M4 design §1.6). iOS keeps
 * `Place` itself in `SyncedListMetadata` (ServicesListMetadataJournal.swift:15-17).
 */
@Serializable
public data class SyncedPlace(
    val name: String,
    val address: String? = null,
    val latitude: Double,
    val longitude: Double,
    val appleMapsId: String? = null,
    val timeZoneId: String? = null,
) {
    public fun toPlace(): Place = Place(name, address, latitude, longitude, appleMapsId, timeZoneId)

    /**
     * The six `place_*` columns, with an explicit null for each missing optional: they always travel together
     * (iOS `Place.columns`, ModelsPlace.swift:58-67).
     */
    public fun columns(): Map<String, JsonElement> =
        mapOf(
            "place_name" to JsonPrimitive(name),
            "place_lat" to JsonPrimitive(latitude),
            "place_lng" to JsonPrimitive(longitude),
            "place_address" to (address?.let(::JsonPrimitive) ?: JsonNull),
            "place_maps_id" to (appleMapsId?.let(::JsonPrimitive) ?: JsonNull),
            "place_tz" to (timeZoneId?.let(::JsonPrimitive) ?: JsonNull),
        )

    public companion object {
        public fun from(place: Place): SyncedPlace =
            SyncedPlace(place.name, place.address, place.latitude, place.longitude, place.appleMapsId, place.timeZoneId)

        /**
         * A `grocery_lists` row's place, unbounded: null unless its name and both coordinates are present (the table's
         * `grocery_lists_place_complete` CHECK holds them together; iOS `Place(remote)`, ModelsPlace.swift:40-47).
         */
        public fun from(remote: RemoteList): Place? {
            val name = remote.placeName ?: return null
            val latitude = remote.placeLat ?: return null
            val longitude = remote.placeLng ?: return null
            return Place(name, remote.placeAddress, latitude, longitude, remote.placeMapsId, remote.placeTz)
        }

        /** The six `place_*` columns all null: a cleared place (iOS `Place.clearedColumns`, ModelsPlace.swift:69-73). */
        public val CLEARED_COLUMNS: Map<String, JsonElement> =
            listOf("place_name", "place_lat", "place_lng", "place_address", "place_maps_id", "place_tz").associateWith { JsonNull }
    }
}
