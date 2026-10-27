package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseRest
import kotlinx.serialization.json.JsonObject
import java.util.UUID

/** The server calls the engine makes (API_CONTRACT §5), so the engine can be tested against a fake. */
public interface SharedListBackend {
    public suspend fun upsertListItemRows(rows: List<JsonObject>)

    /** False when no live row matched. */
    public suspend fun patchListItemRow(
        itemId: UUID,
        fields: JsonObject,
    ): Boolean

    public suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    )

    /** False when no row changed. */
    public suspend fun softDeleteListItem(itemId: UUID): Boolean

    /** Null when no row is readable. */
    public suspend fun fetchRemoteItemIsLive(itemId: UUID): Boolean?

    public suspend fun fetchListMembers(listId: UUID): List<ListShareMember>

    /** Best effort; never throws. */
    public suspend fun logActivity(
        listId: UUID,
        action: ActivityAction,
        displayName: String?,
        itemName: String?,
        itemEmoji: String?,
        targetName: String? = null,
    )

    public suspend fun fetchMyDisplayName(): String?
}

/** [SharedListBackend] over the real PostgREST client. */
public class SupabaseSharedListBackend(
    private val rest: SupabaseRest,
) : SharedListBackend {
    override suspend fun upsertListItemRows(rows: List<JsonObject>): Unit = rest.upsertListItemRows(rows)

    override suspend fun patchListItemRow(
        itemId: UUID,
        fields: JsonObject,
    ): Boolean = rest.patchListItemRow(itemId, fields)

    override suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    ): Unit = rest.patchListMetadataRow(listId, fields)

    override suspend fun softDeleteListItem(itemId: UUID): Boolean = rest.softDeleteListItem(itemId)

    override suspend fun fetchRemoteItemIsLive(itemId: UUID): Boolean? = rest.fetchRemoteItemIsLive(itemId)

    override suspend fun fetchListMembers(listId: UUID): List<ListShareMember> = rest.fetchListMembers(listId)

    override suspend fun logActivity(
        listId: UUID,
        action: ActivityAction,
        displayName: String?,
        itemName: String?,
        itemEmoji: String?,
        targetName: String?,
    ): Unit = rest.logActivity(listId, action, displayName, itemName, itemEmoji, targetName)

    override suspend fun fetchMyDisplayName(): String? = rest.fetchMyDisplayName()
}
