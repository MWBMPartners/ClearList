package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

// List groups, List Rules, pending ticks and the item history (docs/groups/DESIGN.md §3.1 13, §3.2 10, §4 §3.36-§3.42).
// The server decides everything here; nothing on the device computes a result it then trusts.

/** What a person reads when a group, rules or history call is refused (iOS `GroupText`). Every line is OWNER REVIEW. */
public object GroupText {
    // OWNER REVIEW
    public const val ONLY_ADMINS: String = "Only admins can do that."
    public const val OWNER_ONLY: String = "Only the owner can change the list rules."
    public const val TRY_AGAIN: String = "Something went wrong. Try again."
    public const val TRIPS_CANT: String = "Trips can't go in a folder."
    public const val IN_GROUP: String = "This list is in a folder. Take it out of the folder first."
    public const val IN_OTHER_GROUP: String = "This list is already in another folder. Take it out of that folder first."
    public const val GROUP_GONE: String = "This folder isn't there any more."
    public const val NOT_A_GROUP: String = "That isn't a folder."
    public const val HAS_BILLS: String = "A list with bills can't move into or out of a folder."
    public const val TOO_MANY: String = "A folder holds up to 50 lists."
    public const val OTHER_OWNER: String = "Only the lists you own can go in a folder."
    public const val HAS_CHILDREN: String = "A list with stops can't go in a folder."
    public const val SIGNED_OUT: String = "Sign in to do that."
    public const val OFFLINE: String = "You need to be online to do that."

    // iOS's words for these (ServicesGroupsAPI.swift `message(for:)`). OWNER REVIEW
    public const val GROUP_IN_GROUP: String = "A folder can't go in a folder."
    public const val LIST_DELETED: String = "That list was deleted."
    public const val ADMINS_ARE_THE_GROUPS: String = "Admins of a list in a folder are the folder's. Change them on the folder."
}

/**
 * What the People sheet says about admins on a plain shared list or a group (iOS `GroupText`, ServicesMembership.swift:379-399,
 * docs/groups/DESIGN.md P2). OWNER REVIEW; no promises.
 */
public object GroupAdminText {
    public const val MAKE_ADMIN: String = "Make Admin"
    public const val ADMIN_POWERS: String =
        "Admins can approve ticks, remove any item and manage members who aren't admins. Only you change the List Rules."
    public const val VIEWER_BECOMES_EDITOR: String = "They'll also be able to edit."
    public const val REMOVE_ADMIN_NOTE: String = "They can still add and edit items."
    public const val STEP_DOWN_TITLE: String = "Step Down as Admin?"
    public const val STEP_DOWN_NOTE: String = "You'll still be able to add and edit items."

    // On a list in a group (iOS `GroupText.leaveViaGroup`, ServicesMembership.swift:238, :410-411, ViewsShareListSheet.swift:145). OWNER REVIEW
    public const val LEAVE_VIA_GROUP: String = "This list is in a folder. To leave, or to hand over ownership or admins, use the folder."
    public const val LEAVE_THE_GROUP: String = "This list is in a folder. Leave the folder instead."
    public const val TRANSFER_THE_GROUP: String = "This list is in a folder. Transfer the folder instead."
    public const val DO_IT_ON_THE_GROUP: String = "Do it on the folder"

    public fun openGroup(name: String): String = "Open $name"

    public fun makeAdminTitle(name: String): String = "Make $name an Admin?"

    public fun removeAdminTitle(name: String): String = "Remove $name as Admin?"
}

/** A group, rules, review or history call refused ([code] and [hint] as the server sent them). */
public class GroupError(
    public val reason: Reason,
    public val status: Int,
    public val code: String?,
    public val hint: String?,
) : Exception(),
    LocalizedError {
    public enum class Reason {
        ACCOUNT_UNAVAILABLE,
        FORBIDDEN,
        NOT_ADMIN,
        OWNER_ONLY,
        INVALID_REQUEST,
        GROUP_TOP_LEVEL,
        IN_GROUP,
        NOT_A_GROUP,
        IN_OTHER_GROUP,
        GROUP_MISSING,
        OTHER_OWNER,
        HAS_CHILDREN,
        HAS_BILLS,
        TOO_MANY,
        DELETED,

        /** `PGRST202`: the server lacks the feature (the migrations aren't applied yet). */
        UNAVAILABLE,
        OTHER,
    }

    /** The refusal's words, or null where nothing is shown (the list is gone from this account; the members are read again). */
    public fun text(): String? =
        when (reason) {
            Reason.ACCOUNT_UNAVAILABLE, Reason.FORBIDDEN -> null
            Reason.NOT_ADMIN -> GroupText.ONLY_ADMINS
            Reason.OWNER_ONLY -> GroupText.OWNER_ONLY
            Reason.GROUP_TOP_LEVEL -> GroupText.GROUP_IN_GROUP
            Reason.HAS_CHILDREN -> GroupText.HAS_CHILDREN
            Reason.IN_GROUP -> GroupText.IN_GROUP
            Reason.NOT_A_GROUP -> GroupText.NOT_A_GROUP
            Reason.IN_OTHER_GROUP -> GroupText.IN_OTHER_GROUP
            Reason.GROUP_MISSING -> GroupText.GROUP_GONE
            Reason.DELETED -> GroupText.LIST_DELETED
            Reason.INVALID_REQUEST -> GroupText.ADMINS_ARE_THE_GROUPS
            Reason.OTHER_OWNER -> GroupText.OTHER_OWNER
            Reason.HAS_BILLS -> GroupText.HAS_BILLS
            Reason.TOO_MANY -> GroupText.TOO_MANY
            Reason.UNAVAILABLE, Reason.OTHER -> GroupText.TRY_AGAIN
        }

    override val message: String get() = text() ?: GroupText.TRY_AGAIN

    public companion object {
        public fun from(
            status: Int,
            body: String,
        ): GroupError {
            val obj =
                try {
                    SyncJson.parseToJsonElement(body) as? JsonObject
                } catch (_: IllegalArgumentException) {
                    null
                } ?: JsonObject(emptyMap())
            val code = (obj["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val hint = (obj["hint"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val reason =
                when {
                    code == "PGRST202" -> Reason.UNAVAILABLE
                    code == "42501" ->
                        when (hint) {
                            "account_unavailable" -> Reason.ACCOUNT_UNAVAILABLE
                            "not_admin" -> Reason.NOT_ADMIN
                            "owner_only" -> Reason.OWNER_ONLY
                            else -> Reason.FORBIDDEN
                        }
                    code == "22023" -> Reason.INVALID_REQUEST
                    code == "23514" ->
                        when (hint) {
                            "group_top_level" -> Reason.GROUP_TOP_LEVEL
                            "in_group" -> Reason.IN_GROUP
                            "not_a_group" -> Reason.NOT_A_GROUP
                            "in_other_group" -> Reason.IN_OTHER_GROUP
                            "group_missing" -> Reason.GROUP_MISSING
                            "other_owner" -> Reason.OTHER_OWNER
                            "has_children" -> Reason.HAS_CHILDREN
                            "has_bills" -> Reason.HAS_BILLS
                            "too_many" -> Reason.TOO_MANY
                            "deleted" -> Reason.DELETED
                            else -> Reason.OTHER
                        }
                    else -> Reason.OTHER
                }
            return GroupError(reason, status, code, hint)
        }
    }
}

/** `clearlist_set_list_rules`' reply (§3.38). [groupId] is set only for the owner. */
public data class RulesReply(
    val listId: UUID,
    val rules: ListRules,
    val followGroup: Boolean,
    val inGroup: Boolean,
    val groupId: UUID?,
    val rev: Int,
    val preset: String,
)

/** `clearlist_review_ticks`' reply (§3.39): which items were confirmed, rejected, withdrawn or skipped. */
public data class ReviewReply(
    val listId: UUID,
    val confirmed: List<UUID>,
    val rejected: List<UUID>,
    val withdrawn: List<UUID>,
    val skipped: List<UUID>,
)

/** One entry of the "Done and removed" history (§3.40). */
public data class HistoryEntry(
    val id: UUID,
    val name: String,
    val emoji: String?,
    val quantity: Double?,
    val unit: String?,
    val notes: String?,
    val addedBy: String?,
    val addedById: String?,
    val addedAt: String?,
    val checkedBy: String?,
    val checkedById: String?,
    val checkedAt: String?,
    val crossedOutBy: String?,
    val crossedOutAt: String?,
    /** `removed`, `cleared` or `not_added`. */
    val kind: String,
    val removedById: String?,
    val removedAt: String?,
    /** The remover's name, or null when the server has none. */
    val removedBy: String?,
    val canRestore: Boolean,
)

/** One page of the history; [cursor] is null on the last page, [canEmpty] true for admins. */
public data class HistoryPage(
    val listId: UUID,
    val entries: List<HistoryEntry>,
    val cursor: String?,
    val canEmpty: Boolean,
)

/** `clearlist_restore_items`' reply (§3.41). */
public data class RestoreReply(
    val listId: UUID,
    val restored: List<UUID>,
    val skipped: List<UUID>,
)

/** `clearlist_group_add_list` and `clearlist_group_remove_list`'s reply (§3.36, §3.37). */
public data class GroupMoveReply(
    val groupId: UUID?,
    val listId: UUID,
    val ownerId: UUID?,
    val moved: Boolean,
)

/** Paths, bodies and replies of the group RPCs: lowercase uuids, exactly the contract's parameters. */
public object GroupsWire {
    public const val ADD_LIST_PATH: String = "/rest/v1/rpc/clearlist_group_add_list"
    public const val REMOVE_LIST_PATH: String = "/rest/v1/rpc/clearlist_group_remove_list"
    public const val SET_RULES_PATH: String = "/rest/v1/rpc/clearlist_set_list_rules"
    public const val REVIEW_PATH: String = "/rest/v1/rpc/clearlist_review_ticks"
    public const val HISTORY_PATH: String = "/rest/v1/rpc/clearlist_item_history"
    public const val RESTORE_PATH: String = "/rest/v1/rpc/clearlist_restore_items"
    public const val EMPTY_PATH: String = "/rest/v1/rpc/clearlist_empty_item_history"

    /** The most the server takes in one history page (§3.2 10). */
    public const val MAX_PAGE: Int = 200

    /** The preset keys `rules_changed` feed rows carry as `item_name`. */
    public const val PRESET_GROUP: String = "group"

    public fun addListBody(
        group: UUID,
        list: UUID,
    ): JsonObject =
        buildJsonObject {
            put("p_group", Ids.wire(group))
            put("p_list", Ids.wire(list))
        }

    public fun removeListBody(list: UUID): JsonObject = buildJsonObject { put("p_list", Ids.wire(list)) }

    /** The five toggles by their wire names (`membersAdd` …). */
    public fun rulesJson(rules: ListRules): JsonObject =
        buildJsonObject {
            put("membersAdd", rules.membersAdd)
            put("membersTick", rules.membersTick)
            put("tickApproval", rules.tickApproval)
            put("membersClear", rules.membersClear)
            put("membersDeleteOwn", rules.membersDeleteOwn)
        }

    /** Sets the five toggles. */
    public fun setRulesBody(
        list: UUID,
        rules: ListRules,
    ): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(list))
            put("p_rules", rulesJson(rules))
        }

    /** "Reset to group": the list follows its group's rules again. */
    public fun followGroupBody(list: UUID): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(list))
            put("p_follow_group", true)
        }

    public fun reviewBody(
        list: UUID,
        items: List<UUID>,
        action: ReviewAction,
    ): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(list))
            put("p_items", JsonArray(items.map { JsonPrimitive(Ids.wire(it)) }))
            put("p_action", action.raw)
        }

    public fun historyBody(
        list: UUID,
        before: String?,
        limit: Int,
    ): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(list))
            put("p_before", before?.let(::JsonPrimitive) ?: JsonNull)
            put("p_limit", limit.coerceIn(1, MAX_PAGE))
        }

    public fun restoreBody(
        list: UUID,
        items: List<UUID>,
    ): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(list))
            put("p_items", JsonArray(items.map { JsonPrimitive(Ids.wire(it)) }))
        }

    public fun emptyBody(list: UUID): JsonObject = buildJsonObject { put("p_list", Ids.wire(list)) }

    public fun moveReply(body: String): GroupMoveReply {
        val obj = objectOf(body)
        return GroupMoveReply(id(obj["groupId"]), id(obj["listId"]) ?: bad("listId"), id(obj["ownerId"]), flag(obj["moved"]))
    }

    public fun rulesReply(body: String): RulesReply {
        val obj = objectOf(body)
        val rules = obj["rules"] as? JsonObject ?: bad("rules")
        return RulesReply(
            listId = id(obj["listId"]) ?: bad("listId"),
            rules =
                ListRules(
                    membersAdd = flag(rules["membersAdd"], true),
                    membersTick = flag(rules["membersTick"], true),
                    tickApproval = flag(rules["tickApproval"], false),
                    membersClear = flag(rules["membersClear"], true),
                    membersDeleteOwn = flag(rules["membersDeleteOwn"], true),
                ),
            followGroup = flag(obj["followGroup"], true),
            inGroup = flag(obj["inGroup"]),
            groupId = id(obj["groupId"]),
            rev = (obj["rev"] as? JsonPrimitive)?.intOrNull ?: 0,
            preset = text(obj["preset"]) ?: "custom",
        )
    }

    public fun reviewReply(body: String): ReviewReply {
        val obj = objectOf(body)
        return ReviewReply(
            id(obj["listId"]) ?: bad("listId"),
            ids(obj["confirmed"]),
            ids(obj["rejected"]),
            ids(obj["withdrawn"]),
            ids(obj["skipped"]),
        )
    }

    public fun historyPage(body: String): HistoryPage {
        val obj = objectOf(body)
        val entries =
            (obj["entries"] as? JsonArray).orEmpty().mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                HistoryEntry(
                    id = id(row["id"]) ?: return@mapNotNull null,
                    name = text(row["name"]).orEmpty(),
                    emoji = text(row["emoji"]),
                    quantity = (row["quantity"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull(),
                    unit = text(row["unit"]),
                    notes = text(row["notes"]),
                    addedBy = text(row["addedBy"]),
                    addedById = text(row["addedById"])?.lowercase(),
                    addedAt = text(row["addedAt"]),
                    checkedBy = text(row["checkedBy"]),
                    checkedById = text(row["checkedById"])?.lowercase(),
                    checkedAt = text(row["checkedAt"]),
                    crossedOutBy = text(row["crossedOutBy"]),
                    crossedOutAt = text(row["crossedOutAt"]),
                    kind = text(row["kind"]) ?: "removed",
                    removedById = text(row["removedById"])?.lowercase(),
                    removedAt = text(row["removedAt"]),
                    removedBy = text(row["removedBy"]),
                    canRestore = flag(row["canRestore"]),
                )
            }
        return HistoryPage(id(obj["listId"]) ?: bad("listId"), entries, text(obj["cursor"]), flag(obj["canEmpty"]))
    }

    public fun restoreReply(body: String): RestoreReply {
        val obj = objectOf(body)
        return RestoreReply(id(obj["listId"]) ?: bad("listId"), ids(obj["restored"]), ids(obj["skipped"]))
    }

    /** The count the server scrubbed. */
    public fun emptyReply(body: String): Int = (objectOf(body)["purged"] as? JsonPrimitive)?.intOrNull ?: 0

    private fun objectOf(body: String): JsonObject =
        try {
            SyncJson.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: throw SupabaseError.DecodingFailed("group reply")

    private fun bad(key: String): Nothing = throw SupabaseError.DecodingFailed("group reply: $key")

    private fun text(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun id(element: JsonElement?): UUID? = if (element == null || element is JsonNull) null else Ids.parse(text(element))

    private fun ids(element: JsonElement?): List<UUID> = (element as? JsonArray).orEmpty().mapNotNull { id(it) }

    private fun flag(
        element: JsonElement?,
        default: Boolean = false,
    ): Boolean = (element as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: default
}

/** What an admin does with a pending tick (`p_action`). */
public enum class ReviewAction(
    public val raw: String,
) {
    CONFIRM("confirm"),
    REJECT("reject"),
    WITHDRAW("withdraw"),
}

/** The group RPCs, each through [SupabaseRest.billRequest] so a test's fake transport answers them. A refusal throws [GroupError]. */
public class GroupsClient(
    private val rest: SupabaseRest,
) {
    private suspend fun call(
        path: String,
        body: JsonObject,
    ): String {
        val reply =
            try {
                rest.billRequest(path, "POST", body)
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                throw e
            }
        if (reply.status !in 200..299) {
            val refusal = GroupError.from(reply.status, reply.body)
            if (refusal.reason == GroupError.Reason.ACCOUNT_UNAVAILABLE) throw SupabaseError.Http(403, SupabaseError.ACCOUNT_UNAVAILABLE)
            throw refusal
        }
        return reply.body
    }

    public suspend fun addList(
        group: UUID,
        list: UUID,
    ): GroupMoveReply = GroupsWire.moveReply(call(GroupsWire.ADD_LIST_PATH, GroupsWire.addListBody(group, list)))

    public suspend fun removeList(list: UUID): GroupMoveReply =
        GroupsWire.moveReply(call(GroupsWire.REMOVE_LIST_PATH, GroupsWire.removeListBody(list)))

    public suspend fun setRules(
        list: UUID,
        rules: ListRules,
    ): RulesReply = GroupsWire.rulesReply(call(GroupsWire.SET_RULES_PATH, GroupsWire.setRulesBody(list, rules)))

    public suspend fun followGroup(list: UUID): RulesReply =
        GroupsWire.rulesReply(call(GroupsWire.SET_RULES_PATH, GroupsWire.followGroupBody(list)))

    public suspend fun review(
        list: UUID,
        items: List<UUID>,
        action: ReviewAction,
    ): ReviewReply = GroupsWire.reviewReply(call(GroupsWire.REVIEW_PATH, GroupsWire.reviewBody(list, items, action)))

    public suspend fun history(
        list: UUID,
        before: String? = null,
        limit: Int = 100,
    ): HistoryPage = GroupsWire.historyPage(call(GroupsWire.HISTORY_PATH, GroupsWire.historyBody(list, before, limit)))

    public suspend fun restore(
        list: UUID,
        items: List<UUID>,
    ): RestoreReply = GroupsWire.restoreReply(call(GroupsWire.RESTORE_PATH, GroupsWire.restoreBody(list, items)))

    public suspend fun emptyHistory(list: UUID): Int = GroupsWire.emptyReply(call(GroupsWire.EMPTY_PATH, GroupsWire.emptyBody(list)))
}
