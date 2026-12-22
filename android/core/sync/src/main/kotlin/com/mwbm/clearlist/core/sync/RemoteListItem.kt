package com.mwbm.clearlist.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * A `list_items` row as fetched for reconcile or received over realtime (iOS
 * `RemoteListItem`). Columns added by later migrations are optional, because
 * older servers don't send them.
 */
@Serializable
public data class RemoteListItem(
    val id: String,
    @SerialName("list_id") val listId: String,
    val name: String,
    val emoji: String? = null,
    val quantity: Double,
    val unit: String,
    val category: String,
    @SerialName("sort_order") val sortOrder: Int,
    @SerialName("is_checked") val isChecked: Boolean,
    @SerialName("checked_at") val checkedAt: String? = null,
    @SerialName("checked_by") val checkedBy: String? = null,
    val notes: String? = null,
    val price: Double? = null,
    @SerialName("recipe_source") val recipeSource: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("last_modified_by") val lastModifiedBy: String? = null,
    @SerialName("added_by") val addedBy: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("assignee_id") val assigneeId: String? = null,
    @SerialName("assignee_name") val assigneeName: String? = null,
    @SerialName("due_at") val dueAt: String? = null,
    /** The item's https link: servers before 20261107120000 don't send it (ServicesSupabaseManager.swift:448-449). */
    val link: String? = null,
    /** Crossed out, when and by whom: servers before 20261107130000 send neither (ServicesSupabaseManager.swift:450-452). */
    @SerialName("crossed_out_at") val crossedOutAt: String? = null,
    @SerialName("crossed_out_by") val crossedOutBy: String? = null,
    // Plan fields: servers before 20261107150000 send none of them (iOS `RemoteListItem`, ServicesSupabaseManager.swift:453-468).
    // `cost_minor` is a `bigint`, which PostgREST returns as a JSON number.
    @SerialName("start_at") val startAt: String? = null,
    @SerialName("end_at") val endAt: String? = null,
    @SerialName("duration_minutes") val durationMinutes: Int? = null,
    @SerialName("day_date") val dayDate: String? = null,
    @SerialName("place_name") val placeName: String? = null,
    @SerialName("place_address") val placeAddress: String? = null,
    @SerialName("place_lat") val placeLat: Double? = null,
    @SerialName("place_lng") val placeLng: Double? = null,
    @SerialName("place_maps_id") val placeMapsId: String? = null,
    @SerialName("place_tz") val placeTz: String? = null,
    @SerialName("booking_ref") val bookingRef: String? = null,
    @SerialName("cost_minor") val costMinor: Long? = null,
    val currency: String? = null,
    @SerialName("travel_mode_to_next") val travelModeToNext: String? = null,
    // The link's starting price (M9e §3.2): servers before 20261107200100 send none of them. `link_price_minor` is a `bigint`
    // (a JSON number), `link_price_at` a timestamp string (iOS `RemoteListItem.linkPriceMinor`…`linkPriceKey`).
    @SerialName("link_price_minor") val linkPriceMinor: Long? = null,
    @SerialName("link_price_currency") val linkPriceCurrency: String? = null,
    @SerialName("link_price_at") val linkPriceAt: String? = null,
    @SerialName("link_price_key") val linkPriceKey: String? = null,
    /** A planned meal, and what a meal plan put on the item: servers before 20261226100000 send neither. */
    val meal: String? = null,
    @SerialName("meal_shopping") val mealShopping: String? = null,
    /** A booking's cancel-by date (servers before 20261228100000 don't send it). */
    @SerialName("cancel_by") val cancelBy: String? = null,
    /** An item's details (servers before 20270101100000 don't send it; realtime leaves out a long unchanged one). */
    @SerialName("facts") val factsColumn: JsonElement = NOT_SENT,
    // Item rules and history (docs/groups/DESIGN.md §4): servers before 20261219100100 send none of them. `user_id` is the
    // author (D20), `checked_by_id` the server-stamped ticker (D25), `tick_pending_*` an unconfirmed tick (D33), and
    // `removed_*` stamp a removal (D19), the 30-day history.
    @SerialName("user_id") val userId: String? = null,
    @SerialName("checked_by_id") val checkedById: String? = null,
    @SerialName("tick_pending_by") val tickPendingBy: String? = null,
    @SerialName("tick_pending_at") val tickPendingAt: String? = null,
    @SerialName("tick_pending_name") val tickPendingName: String? = null,
    @SerialName("removed_at") val removedAt: String? = null,
    @SerialName("removed_by") val removedBy: String? = null,
    @SerialName("removed_kind") val removedKind: String? = null,
    @SerialName("purged_at") val purgedAt: String? = null,
) {
    val sendsFacts: Boolean get() = factsColumn != NOT_SENT

    val facts: JsonElement? get() = factsColumn.takeIf { it != NOT_SENT && it != JsonNull }

    init {
        // The row itself proves the server has the column, before anything is converted.
        if (factsColumn != NOT_SENT) UniversalColumns.seen()
    }

    public companion object {
        /** The column is `null` or an object, so never this. */
        public val NOT_SENT: JsonElement = JsonPrimitive("")
    }
}
