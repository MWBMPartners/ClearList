package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembershipText

// What each member's row in the People sheet offers, and the words of Leave and Transfer Ownership (iOS `MembershipRules`; client spec
// run-notes/loop-members-client-spec.md §3). Pure, so the tests pass plain values in. The server decides who may do what (the members
// state's flags and `isAdmin`); these rules only choose what to show, and a refusal after a stale screen is the server's.

public object MembershipRules {
    /** A row's menu entries, in the order they show (iOS `MembershipRules.Action`). */
    public enum class Action {
        /** "Can add & check items" ("Can add & edit plans" on a trip). */
        SET_EDITOR,

        /** "View only". */
        SET_VIEWER,
        MAKE_ADMIN,
        REMOVE_ADMIN,
        STEP_DOWN,

        /** "Transfer Ownership…". */
        TRANSFER,

        /** "Remove from List" or "Remove from Trip". */
        REMOVE,
    }

    /** The row being looked at. */
    public data class Row(
        val userId: String,
        /** `owner`, `editor` or `viewer`. */
        val role: String,
        /** A delegated trip admin (never the owner). */
        val isAdmin: Boolean = false,
        /** The member's account is being deleted: only Remove applies. */
        val beingDeleted: Boolean = false,
    )

    /** Who is looking, and what the server says they may do. */
    public data class Viewer(
        val me: String?,
        val ownerId: String?,
        val isTrip: Boolean,
        val canManageMembers: Boolean,
        val canManageAdmins: Boolean,
        val canTransfer: Boolean,
        /** The server has the membership RPCs; without them only the owner has member controls, as before. */
        val present: Boolean,
        /** Make Trip Admin is on offer: the server has AI planning and the switch is on for this person. */
        val canMakeAdmins: Boolean = false,
        /** A list in a group: its admins and its owner are the group's, so those controls live on the group (docs/groups/DESIGN.md §4 §3.31). */
        val isInGroup: Boolean = false,
    ) {
        val isOwner: Boolean get() = me != null && ownerId != null && me.lowercase() == ownerId.lowercase()

        public companion object {
            /** From the members state the server last sent. */
            public fun from(
                state: MembersState,
                me: String?,
                canMakeAdmins: Boolean,
            ): Viewer =
                Viewer(
                    me,
                    state.ownerId.toString(),
                    state.isTrip,
                    state.canManageMembers,
                    state.canManageAdmins,
                    state.canTransfer,
                    present = true,
                    canMakeAdmins = canMakeAdmins,
                    isInGroup = state.groupId != null && !state.isGroup,
                )

            /** A server without the RPCs (or before the first read): the owner alone changes roles, removes members and makes admins. */
            public fun legacy(
                me: String?,
                isOwner: Boolean,
                isTrip: Boolean,
                canMakeAdmins: Boolean,
            ): Viewer =
                Viewer(
                    me,
                    if (isOwner) me else null,
                    isTrip,
                    canManageMembers = isOwner,
                    canManageAdmins = isOwner && isTrip,
                    canTransfer = false,
                    present = false,
                    canMakeAdmins = canMakeAdmins,
                )
        }
    }

    /** What [viewer] can do to [row]. */
    public fun actions(
        row: Row,
        viewer: Viewer,
    ): List<Action> {
        val id = row.userId.lowercase()
        if (viewer.ownerId != null && id == viewer.ownerId.lowercase()) return emptyList()
        if (viewer.me != null && id == viewer.me.lowercase()) return if (row.isAdmin) listOf(Action.STEP_DOWN) else emptyList()
        if (!viewer.canManageMembers) return emptyList()
        if (row.beingDeleted) return if (row.isAdmin && !viewer.isOwner) emptyList() else listOf(Action.REMOVE)
        val roles = listOf(Action.SET_EDITOR, Action.SET_VIEWER)
        return when {
            // Only the owner touches an admin: roles, removal as admin, a handover, or removal from the trip.
            row.isAdmin ->
                if (mayManageAdmins(viewer)) {
                    roles + Action.REMOVE_ADMIN + transfer(viewer) + Action.REMOVE
                } else {
                    emptyList()
                }
            viewer.isOwner ->
                roles +
                    // A trip's admins also need its AI switch; on any other shared list or a group the owner just makes them (P2).
                    listOfNotNull(
                        Action.MAKE_ADMIN.takeIf {
                            mayManageAdmins(viewer) &&
                                (!viewer.isTrip || viewer.canMakeAdmins) &&
                                row.role != "owner"
                        },
                    ) +
                    transfer(viewer) + Action.REMOVE
            else -> roles + Action.REMOVE
        }
    }

    /** The server's say once it is asked (a list in a group says no: its admins are the group's); a server without the RPCs leaves it to the owner. */
    private fun mayManageAdmins(viewer: Viewer): Boolean = if (viewer.present) viewer.canManageAdmins else viewer.isOwner

    private fun transfer(viewer: Viewer): List<Action> = if (viewer.present && viewer.canTransfer) listOf(Action.TRANSFER) else emptyList()

    // Leave

    /** What the danger section offers for Leave. */
    public sealed interface Leave {
        /** Not offered (an owner on a server without the RPCs). */
        public data object Hidden : Leave

        public data object Enabled : Leave

        /** The last person on it (the owner with nobody to take over): leaving means deleting, so Leave asks to delete it. */
        public data object DeletesList : Leave

        /** The owner of a list in a group: the group is left, not the list (the server says `in_group`). */
        public data object ViaGroup : Leave
    }

    /**
     * Everyone can leave; the owner only while the server has the RPCs, and with nobody to take over leaving deletes the list or trip
     * (the owner's rule: the last person must delete it).
     */
    public fun leave(
        viewer: Viewer,
        successorId: String?,
    ): Leave =
        when {
            !viewer.isOwner -> Leave.Enabled
            !viewer.present -> Leave.Hidden
            viewer.isInGroup -> Leave.ViaGroup
            successorId == null -> Leave.DeletesList
            else -> Leave.Enabled
        }

    /** The owner also keeps Stop Sharing. */
    public fun offersStopSharing(viewer: Viewer): Boolean = viewer.isOwner

    // Confirmations

    public data class Confirmation(
        val title: String,
        val message: String,
        val button: String,
    )

    /** "Make {name} the Owner?" */
    public fun transferConfirmation(
        name: String,
        list: String,
        trip: Boolean,
    ): Confirmation =
        Confirmation(MembershipText.transferTitle(name), MembershipText.transferMessage(name, list, trip), MembershipText.TRANSFER_BUTTON)

    /** The last person's Leave: "Delete {list}?", saying leaving deletes it for good, with "Delete Trip" / "Delete List". */
    public fun deleteInsteadConfirmation(
        list: String,
        trip: Boolean,
    ): Confirmation = Confirmation(MembershipText.deleteTitle(list), MembershipText.deleteMessage(trip), MembershipText.deleteButton(trip))

    /** The owner's "Leave “{list}”?", naming [successor] (the display name of the server's `successorId`). */
    public fun ownerLeaveConfirmation(
        successor: String,
        list: String,
        trip: Boolean,
    ): Confirmation =
        Confirmation(
            MembershipText.ownerLeaveTitle(list),
            MembershipText.ownerLeaveMessage(successor, trip),
            MembershipText.leaveButton(trip),
        )
}
