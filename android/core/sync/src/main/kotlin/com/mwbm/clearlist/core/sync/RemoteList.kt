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
    // The event's end and structured place (iOS `RemoteList`, ServicesSupabaseManager.swift:378-385); servers before
    // 20261107140000 send none of them.
    @SerialName("event_end_at") val eventEndAt: String? = null,
    @SerialName("place_name") val placeName: String? = null,
    @SerialName("place_address") val placeAddress: String? = null,
    @SerialName("place_lat") val placeLat: Double? = null,
    @SerialName("place_lng") val placeLng: Double? = null,
    @SerialName("place_maps_id") val placeMapsId: String? = null,
    @SerialName("place_tz") val placeTz: String? = null,
)
