package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.LocalizedError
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
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

// Membership authority, leaving, ownership transfer and succession (API_CONTRACT §2.3 "Membership authority", §3.31-§3.35; client spec
// run-notes/loop-members-client-spec.md; iOS ServicesMembershipWire.swift). The server computes who may do what and who takes over:
// nothing here decides either, the members state it returns does.

/** The words of the membership controls and refusals (iOS `MembershipText`). */
public object MembershipText {
    public const val ONLY_ADMINS: String = "Only admins can manage members."
    public const val OWNER_ONLY: String = "Only the owner can do that."
    public const val TRY_AGAIN: String = "Something went wrong. Try again."
    public const val OWNER_ROLE: String = "The owner's role can't be changed."
    public const val TRANSFER_OWNERSHIP: String = "Transfer Ownership…"
    public const val TRANSFER_BUTTON: String = "Transfer Ownership"
    public const val TRANSFER_ERROR: String = "Couldn't Transfer Ownership"

    public fun deleteError(trip: Boolean): String = if (trip) "Couldn't Delete Trip" else "Couldn't Delete List"

    public const val OWNER: String = "Owner"

    /** Who the owner's Leave names when the successor has no display name (iOS `?? "Someone"`). */
    public const val SOMEONE: String = "Someone"

    public fun notMember(
        name: String?,
        trip: Boolean,
    ): String = name?.let { "$it isn't on this ${noun(trip)} any more." } ?: "They aren't on this ${noun(trip)} any more."

    public fun soleMember(trip: Boolean): String = "You're the only one on this ${noun(trip)}. Stop sharing or delete it instead."

    public fun noun(trip: Boolean): String = if (trip) "trip" else "list"

    public fun transferTitle(name: String): String = "Make $name the Owner?"

    public fun transferMessage(
        name: String,
        list: String,
        trip: Boolean,
    ): String =
        if (trip) {
            "$name will own “$list” and decide who's on it and who's an admin. You'll stay on the trip as an admin, and can step down " +
                "or leave later. Invite links you've sent will stop working."
        } else {
            "$name will own “$list” and decide who's on it. You'll stay on the list as an editor, and can leave later. " +
                "Invite links you've sent will stop working."
        }

    public fun ownerLeaveTitle(list: String): String = "Leave “$list”?"

    public fun ownerLeaveMessage(
        successor: String,
        trip: Boolean,
    ): String =
        "$successor will become the owner and can manage everyone on it. The ${noun(trip)} will be removed from your device. " +
            "Invite links you've sent will stop working."

    public fun leaveButton(trip: Boolean): String = if (trip) "Leave Trip" else "Leave List"

    /** The last person's Leave deletes (owner rule, 17 December 2026): "Delete “Spring tour”?". */
    public fun deleteTitle(list: String): String = "Delete “$list”?"

    public fun deleteMessage(trip: Boolean): String = "You're the last person on this ${noun(trip)}, so leaving deletes it for good."

    public fun deleteButton(trip: Boolean): String = if (trip) "Delete Trip" else "Delete List"

    /** The feed's phrases: the actor's name shows apart (iOS `TripAIText.madeOwnerPhrase`, `becameOwnerPhrase`). */
    public fun madeOwnerPhrase(member: String): String = TripAiText.madeOwnerPhrase(member)

    public const val BECAME_OWNER_PHRASE: String = TripAiText.BECAME_OWNER_PHRASE
}

/** A member of the members state (`members[]`). */
public data class MembersStateMember(
    /** Lowercase uuid. */
    val userId: String,
    /** `owner`, `editor` or `viewer`. */
    val role: String,
    val displayName: String?,
    val joinedAt: String?,
    /** A delegated trip admin (never the owner). */
    val isAdmin: Boolean,
)

/** What every members RPC returns (§3.31): the root's members and what the caller may do with them. */
public data class MembersState(
    val listId: UUID,
    val ownerId: UUID,
    val isTrip: Boolean,
    val myRole: String,
    val canManageMembers: Boolean,
    val canManageAdmins: Boolean,
    val canTransfer: Boolean,
    /** Who would take over if the owner left now; null when nobody could. Never computed on the device. */
    val successorId: UUID?,
    val members: List<MembersStateMember>,
    /** The list is a group's root (docs/groups/DESIGN.md §3.1 11): its members are the whole group's. */
    val isGroup: Boolean = false,
    /** For a grouped list, its group's id when the caller has a role there; null otherwise (a list-only member never sees it, D8). */
    val groupId: UUID? = null,
    /** For a grouped list, the people who reach it through the group, by name and role ("Through {group}"). */
    val groupMembers: List<MembersStateMember> = emptyList(),
) {
    public fun member(userId: String?): MembersStateMember? = members.firstOrNull { it.userId == userId?.lowercase() }

    public fun isOwner(userId: String?): Boolean = userId != null && userId.lowercase() == ownerId.toString()

    /** The member who would take over, when there is one. */
    public val successor: MembersStateMember? get() = successorId?.let { member(it.toString()) }

    /** The state as [ListShareMember] rows (what the sheet and the engine's member list hold). */
    public fun rows(): List<ListShareMember> =
        members.map { ListShareMember("$listId:${it.userId}", listId.toString(), it.userId, it.role, it.displayName) }
}

/** `clearlist_leave_list`'s reply (§3.34). `left: false` means the caller was already gone: that is success. */
public data class LeaveReply(
    val listId: UUID,
    val left: Boolean,
    val newOwnerId: UUID?,
)

/**
 * A membership RPC's refusal, by what the server said ([code] and [hint], §3.31-§3.35). [text] is what a person reads, or null where
 * nothing is shown (the list is gone from this account, and the members are read again, which revokes the copy).
 */
public class MembershipError(
    public val reason: Reason,
    public val status: Int,
    public val code: String?,
    public val hint: String?,
) : Exception(),
    LocalizedError {
    public enum class Reason {
        /** `42501 account_unavailable`: the account is being deleted (the existing deletion handling stops sync). */
        ACCOUNT_UNAVAILABLE,

        /** `42501 forbidden`: not on the list any more. */
        FORBIDDEN,
        NOT_ADMIN,
        OWNER_ONLY,
        INVALID_REQUEST,

        /** `23514 owner`: the target is the owner. */
        OWNER,
        NOT_MEMBER,
        SELF,
        SOLE_MEMBER,

        /** `23514 in_group`: a list in a group is left or handed over through its group (docs/groups/DESIGN.md §4 §3.31). */
        IN_GROUP,
        DELETED,

        /** `PGRST202`: the server lacks the feature. */
        UNAVAILABLE,
        OTHER,
    }

    /** The refusal's words for [name] on a trip or list, or null when none is shown. */
    public fun text(
        name: String? = null,
        trip: Boolean = false,
        leaving: Boolean = false,
    ): String? =
        when (reason) {
            Reason.IN_GROUP -> if (leaving) GroupAdminText.LEAVE_THE_GROUP else GroupAdminText.TRANSFER_THE_GROUP
            Reason.ACCOUNT_UNAVAILABLE, Reason.FORBIDDEN, Reason.DELETED -> null
            Reason.NOT_ADMIN -> MembershipText.ONLY_ADMINS
            Reason.OWNER_ONLY -> MembershipText.OWNER_ONLY
            Reason.OWNER -> MembershipText.OWNER_ROLE
            Reason.NOT_MEMBER -> MembershipText.notMember(name, trip)
            Reason.SOLE_MEMBER -> MembershipText.soleMember(trip)
            Reason.SELF, Reason.INVALID_REQUEST, Reason.UNAVAILABLE, Reason.OTHER -> MembershipText.TRY_AGAIN
        }

    override val message: String get() = text() ?: MembershipText.TRY_AGAIN

    public companion object {
        /** A refusal's reply (PostgREST `{code, message, details, hint}`). */
        public fun from(
            status: Int,
            body: String,
        ): MembershipError {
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
                            "owner" -> Reason.OWNER
                            "not_member" -> Reason.NOT_MEMBER
                            "self" -> Reason.SELF
                            "sole_member" -> Reason.SOLE_MEMBER
                            "in_group" -> Reason.IN_GROUP
                            "deleted" -> Reason.DELETED
                            else -> Reason.OTHER
                        }
                    else -> Reason.OTHER
                }
            return MembershipError(reason, status, code, hint)
        }
    }
}

/** Paths, bodies and replies of §3.31-§3.35: lowercase uuids, exactly the contract's parameters, no caller id. */
public object MembershipWire {
    public const val MEMBERS_PATH: String = "/rest/v1/rpc/clearlist_list_members"
    public const val ROLE_PATH: String = "/rest/v1/rpc/clearlist_set_member_role"
    public const val REMOVE_PATH: String = "/rest/v1/rpc/clearlist_remove_member"
    public const val LEAVE_PATH: String = "/rest/v1/rpc/clearlist_leave_list"
    public const val TRANSFER_PATH: String = "/rest/v1/rpc/clearlist_transfer_ownership"
    public const val ZERO_ID: String = "00000000-0000-0000-0000-000000000000"

    public val probeBody: JsonObject = buildJsonObject { put("p_list", ZERO_ID) }

    public fun membersBody(list: UUID): JsonObject = buildJsonObject { put("p_list", Ids.wire(list)) }

    public fun roleBody(
        list: UUID,
        member: String,
        role: String,
    ): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(list))
            put("p_member", member.lowercase())
            put("p_role", role)
        }

    public fun removeBody(
        list: UUID,
        member: String,
    ): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(list))
            put("p_member", member.lowercase())
        }

    public fun leaveBody(list: UUID): JsonObject = buildJsonObject { put("p_list", Ids.wire(list)) }

    public fun transferBody(
        list: UUID,
        newOwner: String,
    ): JsonObject =
        buildJsonObject {
            put("p_list", Ids.wire(list))
            put("p_new_owner", newOwner.lowercase())
        }

    /**
     * The probe's answer: 2xx or a refusal that only an existing function gives (403) means present; `PGRST202` means absent;
     * anything else says nothing (null, asked again later).
     */
    public fun availability(
        status: Int,
        body: String,
    ): Boolean? {
        if (status in 200..299) return true
        return when (MembershipError.from(status, body).reason) {
            MembershipError.Reason.UNAVAILABLE -> false
            MembershipError.Reason.FORBIDDEN, MembershipError.Reason.ACCOUNT_UNAVAILABLE, MembershipError.Reason.NOT_ADMIN,
            MembershipError.Reason.OWNER_ONLY, MembershipError.Reason.INVALID_REQUEST,
            -> true
            else -> null
        }
    }

    /** The members state, ignoring keys it doesn't know. Throws [SupabaseError.DecodingFailed] when it can't be read. */
    public fun state(body: String): MembersState {
        val obj = objectOf(body)
        val listId = id(obj["listId"]) ?: bad("listId")
        val ownerId = id(obj["ownerId"]) ?: bad("ownerId")

        fun people(key: String): List<MembersStateMember> =
            (obj[key] as? JsonArray).orEmpty().mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                val userId = id(row["userId"]) ?: return@mapNotNull null
                MembersStateMember(
                    userId = userId.toString(),
                    role = text(row["role"]) ?: return@mapNotNull null,
                    displayName = text(row["displayName"])?.takeIf { it.isNotEmpty() },
                    joinedAt = text(row["joinedAt"]),
                    isAdmin = flag(row["isAdmin"]),
                )
            }
        val members = people("members")
        return MembersState(
            listId = listId,
            ownerId = ownerId,
            isTrip = flag(obj["isTrip"]),
            myRole = text(obj["myRole"]) ?: "viewer",
            canManageMembers = flag(obj["canManageMembers"]),
            canManageAdmins = flag(obj["canManageAdmins"]),
            canTransfer = flag(obj["canTransfer"]),
            successorId = id(obj["successorId"]),
            members = members,
            isGroup = flag(obj["isGroup"]),
            groupId = id(obj["groupId"]),
            groupMembers = people("groupMembers"),
        )
    }

    public fun leave(body: String): LeaveReply {
        val obj = objectOf(body)
        return LeaveReply(id(obj["listId"]) ?: bad("listId"), flag(obj["left"]), id(obj["newOwnerId"]))
    }

    private fun objectOf(body: String): JsonObject =
        try {
            SyncJson.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: throw SupabaseError.DecodingFailed("membership reply")

    private fun bad(key: String): Nothing = throw SupabaseError.DecodingFailed("membership reply: $key")

    private fun text(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun id(element: JsonElement?): UUID? = if (element == null || element is JsonNull) null else Ids.parse(text(element))

    private fun flag(element: JsonElement?): Boolean = (element as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: false
}

/** The membership RPCs, each through [SupabaseRest.billRequest] so a test's fake transport answers them. A refusal throws [MembershipError]. */
public class MembershipClient(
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
            val refusal = MembershipError.from(reply.status, reply.body)
            // The deletion handling that every other call gets.
            val deleting = refusal.reason == MembershipError.Reason.ACCOUNT_UNAVAILABLE
            if (deleting) throw SupabaseError.Http(403, SupabaseError.ACCOUNT_UNAVAILABLE)
            throw refusal
        }
        return reply.body
    }

    /** Once per signed-in session: true when the server has the feature, false for `PGRST202`, null when the answer says nothing. */
    public suspend fun probe(): Boolean? {
        val reply =
            try {
                rest.billRequest(MembershipWire.MEMBERS_PATH, "POST", MembershipWire.probeBody)
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                return null
            } catch (_: Exception) {
                return null
            }
        return MembershipWire.availability(reply.status, reply.body)
    }

    public suspend fun members(list: UUID): MembersState =
        MembershipWire.state(call(MembershipWire.MEMBERS_PATH, MembershipWire.membersBody(list)))

    public suspend fun setRole(
        list: UUID,
        member: String,
        role: String,
    ): MembersState = MembershipWire.state(call(MembershipWire.ROLE_PATH, MembershipWire.roleBody(list, member, role)))

    public suspend fun remove(
        list: UUID,
        member: String,
    ): MembersState = MembershipWire.state(call(MembershipWire.REMOVE_PATH, MembershipWire.removeBody(list, member)))

    public suspend fun leave(list: UUID): LeaveReply = MembershipWire.leave(call(MembershipWire.LEAVE_PATH, MembershipWire.leaveBody(list)))

    public suspend fun transfer(
        list: UUID,
        newOwner: String,
    ): MembersState = MembershipWire.state(call(MembershipWire.TRANSFER_PATH, MembershipWire.transferBody(list, newOwner)))
}
