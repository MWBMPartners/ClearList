package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.MembershipRules.Action
import com.mwbm.clearlist.core.featureslogic.MembershipRules.Row
import com.mwbm.clearlist.core.featureslogic.MembershipRules.Viewer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What each People row offers, by who is looking (client spec §3; iOS `MembershipRulesTests`, under the same names), and the words
 * of Transfer Ownership and the owner's Leave.
 */
class MembershipRulesTests {
    private val owner = "00000000-0000-0000-0000-000000000001"
    private val admin = "00000000-0000-0000-0000-000000000002"
    private val editor = "00000000-0000-0000-0000-000000000003"
    private val viewer = "00000000-0000-0000-0000-000000000004"
    private val leaver = "00000000-0000-0000-0000-000000000005"

    private val ownerRow = Row(owner, "owner")
    private val adminRow = Row(admin, "editor", isAdmin = true)
    private val editorRow = Row(editor, "editor")
    private val viewerRow = Row(viewer, "viewer")

    private fun asOwner(
        trip: Boolean = true,
        canMakeAdmins: Boolean = true,
    ) = Viewer(
        owner,
        owner,
        trip,
        canManageMembers = true,
        canManageAdmins = true,
        canTransfer = true,
        present = true,
        canMakeAdmins = canMakeAdmins,
    )

    private fun asAdmin() =
        Viewer(
            admin,
            owner,
            true,
            canManageMembers = true,
            canManageAdmins = false,
            canTransfer = false,
            present = true,
            canMakeAdmins = true,
        )

    private fun asMember(me: String) =
        Viewer(me, owner, true, canManageMembers = false, canManageAdmins = false, canTransfer = false, present = true)

    @Test
    fun ownerSeesRoleAdminTransferAndRemoveOnEveryOtherRow() {
        val roles = listOf(Action.SET_EDITOR, Action.SET_VIEWER)
        assertEquals(roles + Action.MAKE_ADMIN + Action.TRANSFER + Action.REMOVE, MembershipRules.actions(editorRow, asOwner()))
        assertEquals(roles + Action.MAKE_ADMIN + Action.TRANSFER + Action.REMOVE, MembershipRules.actions(viewerRow, asOwner()))
        assertEquals(roles + Action.REMOVE_ADMIN + Action.TRANSFER + Action.REMOVE, MembershipRules.actions(adminRow, asOwner()))
        // Make Trip Admin needs the trip's AI planning to be on for this person.
        assertEquals(roles + Action.TRANSFER + Action.REMOVE, MembershipRules.actions(editorRow, asOwner(canMakeAdmins = false)))
        // The owner's own row has nothing.
        assertEquals(emptyList(), MembershipRules.actions(ownerRow, asOwner()))
    }

    @Test
    fun delegatedAdminSeesRoleAndRemoveOnNonAdminsOnly() {
        val expected = listOf(Action.SET_EDITOR, Action.SET_VIEWER, Action.REMOVE)
        assertEquals(expected, MembershipRules.actions(editorRow, asAdmin()))
        assertEquals(expected, MembershipRules.actions(viewerRow, asAdmin()))
        // No Make Trip Admin, no Transfer Ownership…
        assertTrue(
            Action.MAKE_ADMIN !in MembershipRules.actions(editorRow, asAdmin()) &&
                Action.TRANSFER !in MembershipRules.actions(editorRow, asAdmin()),
        )
    }

    @Test
    fun delegatedAdminSeesNothingOnAdminsOrTheOwner() {
        assertEquals(emptyList(), MembershipRules.actions(ownerRow, asAdmin()))
        assertEquals(emptyList(), MembershipRules.actions(Row("00000000-0000-0000-0000-000000000009", "editor", isAdmin = true), asAdmin()))
    }

    @Test
    fun delegatedAdminStepsDownOnOwnRowOnly() {
        assertEquals(listOf(Action.STEP_DOWN), MembershipRules.actions(adminRow, asAdmin()))
        // The owner has no row of their own to step down from, and a plain member has no admin to step down as.
        assertEquals(emptyList(), MembershipRules.actions(ownerRow, asOwner()))
        assertEquals(emptyList(), MembershipRules.actions(editorRow.copy(), asMember(editor)))
    }

    @Test
    fun editorsAndViewersSeeNoMemberControls() {
        for (me in listOf(editor, viewer)) {
            for (row in listOf(ownerRow, adminRow, editorRow, viewerRow)) {
                if (row.userId != me) assertEquals(emptyList(), MembershipRules.actions(row, asMember(me)), "$me on ${row.userId}")
            }
        }
    }

    @Test
    fun plainListOwnerMakesAdminsAndTransfers() {
        // Admins on every shared list (lead decision P2): the owner of a plain list can make an admin without a trip's AI switch.
        val list = asOwner(trip = false, canMakeAdmins = false)
        assertEquals(
            listOf(Action.SET_EDITOR, Action.SET_VIEWER, Action.MAKE_ADMIN, Action.TRANSFER, Action.REMOVE),
            MembershipRules.actions(editorRow, list),
        )
        assertEquals(
            listOf(Action.SET_EDITOR, Action.SET_VIEWER, Action.MAKE_ADMIN, Action.TRANSFER, Action.REMOVE),
            MembershipRules.actions(viewerRow, list),
        )
    }

    /** On a list in a group `canManageAdmins` and `canTransfer` are false (docs/groups/DESIGN.md §4 §3.31): the owner manages members, and leaving or handing over is the group's. */
    @Test
    fun aListInAGroupLeavesAdminsAndOwnershipToTheGroup() {
        val inGroup = asOwner(trip = false).copy(canManageAdmins = false, canTransfer = false, isInGroup = true)
        assertEquals(listOf(Action.SET_EDITOR, Action.SET_VIEWER, Action.REMOVE), MembershipRules.actions(editorRow, inGroup))
        assertEquals(emptyList(), MembershipRules.actions(adminRow, inGroup), "a grouped list's admins are its group's")
        assertEquals(MembershipRules.Leave.ViaGroup, MembershipRules.leave(inGroup, null))
        // Someone who is not the owner still just leaves, and a plain list's owner is unchanged.
        assertEquals(MembershipRules.Leave.Enabled, MembershipRules.leave(inGroup.copy(me = editor), null))
        assertEquals(MembershipRules.Leave.Enabled, MembershipRules.leave(asOwner(trip = false), admin))
    }

    @Test
    fun memberBeingDeletedOffersOnlyRemove() {
        val going = editorRow.copy(beingDeleted = true)
        assertEquals(listOf(Action.REMOVE), MembershipRules.actions(going, asOwner()))
        assertEquals(listOf(Action.REMOVE), MembershipRules.actions(going, asAdmin()))
        assertEquals(emptyList(), MembershipRules.actions(going, asMember(viewer)))
    }

    @Test
    fun everyoneSeesLeave_ownerOnlyWithASuccessor() {
        for (me in listOf(editor, viewer)) assertEquals(MembershipRules.Leave.Enabled, MembershipRules.leave(asMember(me), null))
        assertEquals(MembershipRules.Leave.Enabled, MembershipRules.leave(asAdmin(), null))
        assertEquals(MembershipRules.Leave.Enabled, MembershipRules.leave(asOwner(), admin))
        // No one to take over: the last person's Leave deletes (the owner's rule), so it is offered, as a delete.
        assertEquals(MembershipRules.Leave.DeletesList, MembershipRules.leave(asOwner(), null))
        // The owner keeps Stop Sharing; nobody else has it.
        assertTrue(MembershipRules.offersStopSharing(asOwner()))
        assertTrue(!MembershipRules.offersStopSharing(asAdmin()) && !MembershipRules.offersStopSharing(asMember(editor)))
    }

    @Test
    fun ownerLeaveConfirmationNamesTheSuccessor() {
        val trip = MembershipRules.ownerLeaveConfirmation("Ada", "Italy", trip = true)
        assertEquals("Leave “Italy”?", trip.title)
        assertEquals(
            "Ada will become the owner and can manage everyone on it. The trip will be removed from your device. " +
                "Invite links you've sent will stop working.",
            trip.message,
        )
        assertEquals("Leave Trip", trip.button)
        val plain = MembershipRules.ownerLeaveConfirmation("Ada", "Party", trip = false)
        assertEquals(
            "Ada will become the owner and can manage everyone on it. The list will be removed from your device. " +
                "Invite links you've sent will stop working.",
            plain.message,
        )
        assertEquals("Leave List", plain.button)
    }

    @Test
    fun transferConfirmationNamesNewOwnerAndSaysOwnerStaysAdmin() {
        val trip = MembershipRules.transferConfirmation("Ada", "Italy", trip = true)
        assertEquals("Make Ada the Owner?", trip.title)
        assertEquals(
            "Ada will own “Italy” and decide who's on it and who's an admin. You'll stay on the trip as an admin, and can step down " +
                "or leave later. Invite links you've sent will stop working.",
            trip.message,
        )
        assertEquals("Transfer Ownership", trip.button)
    }

    @Test
    fun transferConfirmationNamesNewOwnerAndSaysOwnerStaysEditor() {
        val list = MembershipRules.transferConfirmation("Ada", "Party", trip = false)
        assertEquals("Make Ada the Owner?", list.title)
        assertEquals(
            "Ada will own “Party” and decide who's on it. You'll stay on the list as an editor, and can leave later. " +
                "Invite links you've sent will stop working.",
            list.message,
        )
    }

    @Test
    fun withoutProbeOnlyOwnerControlsAsBefore() {
        val owner = Viewer.legacy(owner, isOwner = true, isTrip = true, canMakeAdmins = true)
        // Roles, Make Trip Admin and Remove, as before; no Transfer, whatever the server says.
        assertEquals(
            listOf(Action.SET_EDITOR, Action.SET_VIEWER, Action.MAKE_ADMIN, Action.REMOVE),
            MembershipRules.actions(editorRow, owner),
        )
        assertEquals(
            listOf(Action.SET_EDITOR, Action.SET_VIEWER, Action.REMOVE_ADMIN, Action.REMOVE),
            MembershipRules.actions(adminRow, owner),
        )
        val member = Viewer.legacy(editor, isOwner = false, isTrip = true, canMakeAdmins = false)
        assertEquals(emptyList(), MembershipRules.actions(viewerRow, member))
        // An older server's owner can't leave, and nobody can be told who'd take over.
        assertEquals(MembershipRules.Leave.Hidden, MembershipRules.leave(owner, null))
        assertEquals(MembershipRules.Leave.Enabled, MembershipRules.leave(member, null))
    }

    @Test
    fun lastPersonLeavingMeansDeleting() {
        val trip = MembershipRules.deleteInsteadConfirmation("Spring tour", trip = true)
        assertEquals("Delete “Spring tour”?", trip.title)
        assertEquals("You're the last person on this trip, so leaving deletes it for good.", trip.message)
        assertEquals("Delete Trip", trip.button)
        val list = MembershipRules.deleteInsteadConfirmation("Party", trip = false)
        assertEquals("You're the last person on this list, so leaving deletes it for good.", list.message)
        assertEquals("Delete List", list.button)
        // Only the owner can be the last one; a successor means a plain leave; an older server offers the owner no Leave at all.
        assertEquals(MembershipRules.Leave.Enabled, MembershipRules.leave(asOwner(), admin))
        assertEquals(MembershipRules.Leave.Hidden, MembershipRules.leave(Viewer.legacy(owner, true, true, false), null))
        assertEquals(MembershipRules.Leave.Enabled, MembershipRules.leave(asMember(editor), null))
    }

    /**
     * Admins on every shared list (lead decision P2, docs/groups/DESIGN.md D9): on a plain list or a group the owner makes an editor or a
     * viewer an admin without a trip's AI switch, an admin can step down, and only the owner touches an admin.
     */
    @Test
    fun `admins work on a plain shared list too`() {
        val plain = asOwner(trip = false, canMakeAdmins = false)
        assertTrue(Action.MAKE_ADMIN in MembershipRules.actions(editorRow, plain))
        assertTrue(Action.MAKE_ADMIN in MembershipRules.actions(viewerRow, plain))
        assertTrue(Action.MAKE_ADMIN !in MembershipRules.actions(ownerRow, plain))
        // A trip's still needs its switch.
        assertTrue(Action.MAKE_ADMIN !in MembershipRules.actions(editorRow, asOwner(trip = true, canMakeAdmins = false)))
        // An admin of a plain list steps down; nobody but the owner removes the admin role.
        val asPlainAdmin = asAdmin().copy(isTrip = false)
        assertEquals(listOf(Action.STEP_DOWN), MembershipRules.actions(adminRow, asPlainAdmin))
        assertEquals(emptyList(), MembershipRules.actions(Row(admin, "editor", isAdmin = true), asPlainAdmin.copy(me = editor)))
    }
}
