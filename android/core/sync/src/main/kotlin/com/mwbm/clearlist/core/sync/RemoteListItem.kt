package com.mwbm.clearlist.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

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
    /** The item's https link: servers before 20261107120000 don't send it (ServicesSupabaseManager.swift:336-337). */
    val link: String? = null,
    /** Crossed out, when and by whom: servers before 20261107130000 send neither (ServicesSupabaseManager.swift:338-340). */
    @SerialName("crossed_out_at") val crossedOutAt: String? = null,
    @SerialName("crossed_out_by") val crossedOutBy: String? = null,
)
