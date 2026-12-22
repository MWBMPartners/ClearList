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
    // List groups and List Rules (docs/groups/DESIGN.md §4): servers before 20261219100000 send none of them.
    @SerialName("group_id") val groupId: String? = null,
    @SerialName("rule_members_add") val ruleMembersAdd: Boolean? = null,
    @SerialName("rule_members_tick") val ruleMembersTick: Boolean? = null,
    @SerialName("rule_tick_approval") val ruleTickApproval: Boolean? = null,
    @SerialName("rule_members_clear") val ruleMembersClear: Boolean? = null,
    @SerialName("rule_members_delete_own") val ruleMembersDeleteOwn: Boolean? = null,
    @SerialName("rules_follow_group") val rulesFollowGroup: Boolean? = null,
    @SerialName("rules_rev") val rulesRev: Int? = null,
    // A project's type and budget (servers before 20261223100000 send none of them). Null and "no such column" must
    // decode differently, so an absent `project_type` keeps [NO_COLUMN] (iOS `ColumnPresence`).
    @SerialName("project_type") val projectTypeColumn: String? = NO_COLUMN,
    @SerialName("project_budget_minor") val projectBudgetMinor: Long? = null,
    @SerialName("project_budget_currency") val projectBudgetCurrency: String? = null,
) {
    /** The row carries the project columns at all, null or not. */
    val sendsProjectColumns: Boolean get() = projectTypeColumn != NO_COLUMN

    val projectType: String? get() = projectTypeColumn.takeIf { it != NO_COLUMN }

    public companion object {
        /** No `project_type` the server can hold: its CHECK allows four words. */
        public const val NO_COLUMN: String = ""
    }
}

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
    @SerialName("group_id") val groupId: String? = null,
) {
    public companion object {
        /** The `select` that returns it. */
        public const val SELECT: String = "id,layout,parent_list_id,root_list_id,sort_order_in_parent,group_id"
    }
}
