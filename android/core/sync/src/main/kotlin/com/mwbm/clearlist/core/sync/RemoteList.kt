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
)
