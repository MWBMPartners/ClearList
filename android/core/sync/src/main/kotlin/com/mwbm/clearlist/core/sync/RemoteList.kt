package com.mwbm.clearlist.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A `grocery_lists` row as fetched for reconcile or received over realtime (iOS `RemoteList`). */
@Serializable
public data class RemoteList(
    val id: String,
    @SerialName("user_id") val userId: String,
    val name: String,
    val emoji: String,
    @SerialName("list_type") val listType: String,
    @SerialName("accent_color_hex") val accentColorHex: String,
    val budget: Double? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("last_modified_by") val lastModifiedBy: String? = null,
    @SerialName("event_at") val eventAt: String? = null,
    @SerialName("event_place") val eventPlace: String? = null,
    // The event's end and structured place (iOS `RemoteList`, ServicesSupabaseManager.swift:529-536); servers before
    // 20261107140000 send none of them.
    @SerialName("event_end_at") val eventEndAt: String? = null,
    @SerialName("place_name") val placeName: String? = null,
    @SerialName("place_address") val placeAddress: String? = null,
    @SerialName("place_lat") val placeLat: Double? = null,
    @SerialName("place_lng") val placeLng: Double? = null,
    @SerialName("place_maps_id") val placeMapsId: String? = null,
    @SerialName("place_tz") val placeTz: String? = null,
    // The tree columns: servers before 20261107150000 send none of them; `root_list_id` is the server's (iOS `RemoteList`,
    // ServicesSupabaseManager.swift:537-541).
    val layout: String? = null,
    @SerialName("parent_list_id") val parentListId: String? = null,
    @SerialName("root_list_id") val rootListId: String? = null,
    @SerialName("sort_order_in_parent") val sortOrderInParent: Int? = null,
)

/**
 * A `grocery_lists` row's tree columns, as `patchListMetadataRow` asks for them back ([SELECT]): the shape the server
 * stored (iOS `RemoteListShape`, ServicesSupabaseManager.swift:566-584).
 */
@Serializable
public data class RemoteListShape(
    val id: String? = null,
    val layout: String? = null,
    @SerialName("parent_list_id") val parentListId: String? = null,
    @SerialName("root_list_id") val rootListId: String? = null,
    @SerialName("sort_order_in_parent") val sortOrderInParent: Int? = null,
) {
    public companion object {
        /** The `select` that returns it. */
        public const val SELECT: String = "id,layout,parent_list_id,root_list_id,sort_order_in_parent"
    }
}
