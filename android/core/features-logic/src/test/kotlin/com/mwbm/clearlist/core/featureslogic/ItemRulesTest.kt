package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.RulesPreset
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The item rules' truth tables (docs/groups/DESIGN.md D20, D32; §5.7 `canRemove` and `canTick`), over role, admin, author,
 * ticked, pending and crossed-out items and the five toggles. Ported from the iOS tests of the same names.
 */
class ItemRulesTest {
    private val me = "00000000-0000-4000-8000-0000000000aa"
    private val other = "00000000-0000-4000-8000-0000000000bb"
    private val editor = ItemActor(me, ShareRole.EDITOR, isAdmin = false)
    private val admin = ItemActor(me, ShareRole.EDITOR, isAdmin = true)
    private val viewer = ItemActor(me, ShareRole.VIEWER, isAdmin = false)
    private val owner = ItemActor.owner(me)

    private fun item(
        by: String? = other,
        ticked: Boolean = false,
        pending: Boolean = false,
        crossed: Boolean = false,
    ) = ListItem(
        name = "Bread",
        addedByUserId = by,
        isChecked = ticked,
        tickPendingBy = if (pending) other else null,
        tickPendingAt = if (pending) Instant.EPOCH else null,
        tickPendingName = if (pending) "Sam" else null,
        crossedOutAt = if (crossed) Instant.EPOCH else null,
    )

    @Test
    fun canRemoveTruthTable() {
        val everyday = ListRules.EVERYDAY
        val chores = ListRules.CHORES
        // Admins and the owner remove anything, under any rules.
        for (rules in listOf(everyday, chores)) {
            for (it in listOf(item(), item(ticked = true), item(pending = true), item(crossed = true), item(by = me))) {
                assertTrue(ItemRules.canRemove(it, admin, rules))
                assertTrue(ItemRules.canRemove(it, owner, rules))
                assertFalse(ItemRules.canRemove(it, viewer, rules), "a viewer never removes")
            }
        }
        // An editor, unticked: only the author, and only when "delete own" is on.
        assertTrue(ItemRules.canRemove(item(by = me), editor, everyday))
        assertFalse(ItemRules.canRemove(item(by = other), editor, everyday))
        assertFalse(ItemRules.canRemove(item(by = me), editor, chores))
        // A pending tick and a crossed-out item are not ticked: the author rule applies.
        assertTrue(ItemRules.canRemove(item(by = me, pending = true), editor, everyday))
        assertFalse(ItemRules.canRemove(item(by = other, pending = true), editor, everyday))
        assertFalse(ItemRules.canRemove(item(by = other, crossed = true), editor, everyday))
        // Ticked: anyone who edits clears it, when clearing is on (a leaver's ticked item too, scope 17).
        assertTrue(ItemRules.canRemove(item(by = other, ticked = true), editor, everyday))
        assertFalse(ItemRules.canRemove(item(by = other, ticked = true), editor, chores))
        assertFalse(ItemRules.canRemove(item(by = me, ticked = true), editor, chores))
        // Each toggle on its own.
        assertFalse(ItemRules.canRemove(item(by = other, ticked = true), editor, everyday.copy(membersClear = false)))
        assertFalse(ItemRules.canRemove(item(by = me), editor, everyday.copy(membersDeleteOwn = false)))
        assertTrue(ItemRules.canRemove(item(by = me), editor, everyday.copy(membersClear = false)))
    }

    @Test
    fun anUnknownAuthorIsOfferedTheDeleteAndTheServerDecides() {
        assertTrue(ItemRules.canRemove(item(by = null), editor, ListRules.EVERYDAY))
        assertFalse(ItemRules.canRemove(item(by = null), editor, ListRules.CHORES))
    }

    @Test
    fun clearingNeedsATickedItem() {
        assertTrue(ItemRules.canClear(item(ticked = true), editor, ListRules.EVERYDAY))
        assertFalse(ItemRules.canClear(item(ticked = false, by = me), editor, ListRules.EVERYDAY))
        assertFalse(ItemRules.canClear(item(pending = true), editor, ListRules.EVERYDAY), "only confirmed ticks are cleared")
        assertTrue(ItemRules.canClearAny(editor, ListRules.EVERYDAY))
        assertFalse(ItemRules.canClearAny(editor, ListRules.CHORES))
        assertTrue(ItemRules.canClearAny(admin, ListRules.CHORES))
    }

    @Test
    fun canTickTruthTable() {
        val everyday = ListRules.EVERYDAY
        assertEquals(TickOutcome.ALLOWED, ItemRules.tick(item(), editor, everyday))
        assertEquals(TickOutcome.REFUSED, ItemRules.tick(item(), viewer, everyday))
        assertEquals(TickOutcome.ALLOWED, ItemRules.tick(item(), admin, ListRules.CHORES))
        // Approval on: an editor's tick waits, on their own item or someone else's.
        assertEquals(TickOutcome.PENDING, ItemRules.tick(item(by = other), editor, ListRules.CHORES))
        assertEquals(TickOutcome.PENDING, ItemRules.tick(item(by = me), editor, ListRules.CHORES))
        // "Members can tick" off: someone else's item is refused, one's own is still ticked.
        val noTick = everyday.copy(membersTick = false)
        assertEquals(TickOutcome.REFUSED, ItemRules.tick(item(by = other), editor, noTick))
        assertEquals(TickOutcome.ALLOWED, ItemRules.tick(item(by = me), editor, noTick))
        assertEquals(TickOutcome.PENDING, ItemRules.tick(item(by = me), editor, noTick.copy(tickApproval = true)))
        assertEquals(TickOutcome.REFUSED, ItemRules.tick(item(by = other), editor, noTick.copy(tickApproval = true)))
    }

    @Test
    fun untickingAndCrossingOutFollowTheTickToggle() {
        val noTick = ListRules.EVERYDAY.copy(membersTick = false)
        assertFalse(ItemRules.canUntick(item(by = other, ticked = true), editor, noTick))
        assertTrue(ItemRules.canUntick(item(by = me, ticked = true), editor, noTick))
        assertTrue(ItemRules.canUntick(item(by = other, ticked = true), admin, noTick))
        // P1: under approval only admins cross out; with ticking off, members cross out only their own.
        assertFalse(ItemRules.canCrossOut(item(by = me), editor, ListRules.CHORES))
        assertTrue(ItemRules.canCrossOut(item(by = me), admin, ListRules.CHORES))
        assertFalse(ItemRules.canCrossOut(item(by = other), editor, noTick))
        assertTrue(ItemRules.canCrossOut(item(by = me), editor, noTick))
        assertTrue(ItemRules.canRestoreCrossOut(item(by = me, crossed = true), editor, noTick))
        assertFalse(ItemRules.canRestoreCrossOut(item(by = other, crossed = true), editor, noTick))
    }

    @Test
    fun addingFollowsTheAddToggle() {
        val noAdd = ListRules.EVERYDAY.copy(membersAdd = false)
        assertTrue(ItemRules.canAdd(editor, ListRules.EVERYDAY))
        assertFalse(ItemRules.canAdd(editor, noAdd))
        assertTrue(ItemRules.canAdd(admin, noAdd))
        assertFalse(ItemRules.canAdd(viewer, ListRules.EVERYDAY))
    }

    @Test
    fun onlyTheTickerWithdrawsAndOnlyAdminsReview() {
        val mineWaiting = item(pending = true).copy(tickPendingBy = me)
        assertTrue(ItemRules.canWithdraw(mineWaiting, editor))
        assertFalse(ItemRules.canWithdraw(item(pending = true), editor))
        assertTrue(ItemRules.canReview(admin))
        assertFalse(ItemRules.canReview(editor))
        assertFalse(ItemRules.canReview(viewer))
    }

    @Test
    fun aMoveBecomesACopyWhenTheItemCantBeRemoved() {
        assertTrue(ItemRules.moveBecomesCopy(item(by = other), editor, ListRules.EVERYDAY))
        assertFalse(ItemRules.moveBecomesCopy(item(by = me), editor, ListRules.EVERYDAY))
        assertFalse(ItemRules.moveBecomesCopy(item(by = other), admin, ListRules.CHORES))
    }

    @Test
    fun theTickReplyIsPendingOrRefusedOrAccepted() {
        assertEquals(TickReply.ACCEPTED, ItemRules.tickReply(sentChecked = true, storedChecked = true, pendingBy = null, me = me))
        assertEquals(TickReply.PENDING, ItemRules.tickReply(sentChecked = true, storedChecked = false, pendingBy = me.uppercase(), me = me))
        assertEquals(TickReply.REFUSED, ItemRules.tickReply(sentChecked = true, storedChecked = false, pendingBy = null, me = me))
        assertEquals(TickReply.REFUSED, ItemRules.tickReply(sentChecked = true, storedChecked = false, pendingBy = other, me = me))
        assertEquals(TickReply.REFUSED, ItemRules.tickReply(sentChecked = false, storedChecked = true, pendingBy = null, me = me))
        assertEquals(TickReply.ACCEPTED, ItemRules.tickReply(sentChecked = false, storedChecked = false, pendingBy = null, me = me))
    }

    @Test
    fun aLiveRowInTheRemovalReplyMeansRefused() {
        assertTrue(ItemRules.removalRefused(null))
        assertFalse(ItemRules.removalRefused("2026-12-18T10:00:00Z"))
    }

    @Test
    fun pendingTicksAreOldestFirst() {
        val a = item(pending = true).copy(id = UUID.randomUUID(), tickPendingAt = Instant.ofEpochSecond(20))
        val b = item(pending = true).copy(id = UUID.randomUUID(), tickPendingAt = Instant.ofEpochSecond(10))
        assertEquals(listOf(b, a), ItemRules.pendingTicks(listOf(a, item(), b)))
    }

    @Test
    fun theFootnoteNamesTheMissingPower() {
        assertEquals(ItemRuleText.ONLY_ADMINS_DELETE, ItemRules.removalFootnote(editor, ListRules.CHORES))
        assertNull(ItemRules.removalFootnote(editor, ListRules.EVERYDAY))
        assertNull(ItemRules.removalFootnote(admin, ListRules.CHORES))
    }

    @Test
    fun presetsAreComputedAndCustomShowsOtherwise() {
        assertEquals(RulesPreset.EVERYDAY, ListRules().preset)
        assertEquals(RulesPreset.CHORES, ListRules(tickApproval = true, membersClear = false, membersDeleteOwn = false).preset)
        assertEquals(RulesPreset.CUSTOM, ListRules(membersAdd = false).preset)
        // Chores with adding turned off is neither preset.
        assertEquals(RulesPreset.CUSTOM, ListRules.CHORES.copy(membersAdd = false).preset)
        assertSame(ListRules.EVERYDAY, RulesPreset.EVERYDAY.rules)
        assertEquals(ListRules.CHORES, RulesPreset.CHORES.rules)
        assertNull(RulesPreset.CUSTOM.rules)
        assertEquals(RulesPreset.CUSTOM, RulesPreset.fromKey("surprise"))
    }

    @Test
    fun groupHomeSplitsGroupsFromPlainLists() {
        val group = ClearList(name = "Holiday", layout = GroupLayout.GROUP)
        val inside = ClearList(name = "Packing", groupId = group.id)
        val plain = ClearList(name = "Groceries")
        val orphan = ClearList(name = "Cleaning", groupId = UUID.randomUUID()) // its group can't be read: a normal list (scope 8)
        val home = GroupLogic.home(listOf(plain, group, inside, orphan))
        assertEquals(listOf(group.id), home.sections.map { it.group.id })
        assertEquals(listOf(inside), home.sections.single().lists)
        assertEquals(listOf(plain, orphan), home.ungrouped)
    }

    @Test
    fun aListShowsInItsGroupIdFolderWhenThatIsHereElseInItsOwn() {
        val server = ClearList(name = "Server", layout = GroupLayout.GROUP)
        val own = ClearList(name = "Own", layout = GroupLayout.GROUP)
        val left = own.copy(id = UUID.randomUUID(), shareRole = ShareRole.REVOKED)
        val folders = GroupLogic.folders(listOf(server, own, left))
        val both = ClearList(name = "A", groupId = server.id, folderId = own.id)
        assertEquals(server.id, GroupLogic.folderOf(both, folders))
        assertEquals(own.id, GroupLogic.folderOf(both.copy(groupId = UUID.randomUUID()), folders))
        assertNull(GroupLogic.folderOf(ClearList(name = "B", folderId = left.id), folders))
        assertNull(GroupLogic.folderOf(ClearList(name = "Stop", parentListId = UUID.randomUUID(), folderId = own.id), folders))
    }

    @Test
    fun theHigherRoleWins() {
        assertEquals(ShareRole.EDITOR, GroupLogic.higher(ShareRole.VIEWER, ShareRole.EDITOR))
        assertEquals(ShareRole.OWNER, GroupLogic.higher(ShareRole.OWNER, null))
        assertNull(GroupLogic.higher(null, ShareRole.REVOKED))
        assertEquals(ShareRole.VIEWER, GroupLogic.higher(ShareRole.VIEWER, null))
    }

    @Test
    fun theAddListsPickerOffersOnlyEligibleLists() {
        val trip = ClearList(name = "Rome", layout = "itinerary")
        val stop = ClearList(name = "Day", parentListId = trip.id)
        val group = ClearList(name = "G", layout = GroupLayout.GROUP)
        val inside = ClearList(name = "In", groupId = group.id)
        val filed = ClearList(name = "Filed", folderId = group.id)
        val billed = ClearList(name = "Bills")
        val plain = ClearList(name = "Plain")
        val theirs = ClearList(name = "Theirs", isSharedRemotely = true, shareRole = ShareRole.VIEWER)
        val all = listOf(trip, stop, inside, filed, group, billed, plain, theirs)
        // Any top-level list in no folder (D46): a trip and someone else's list too.
        assertEquals(listOf(trip, billed, plain, theirs), GroupLogic.eligibleToAdd(all, folderIsShared = false))
        assertEquals(listOf(trip, plain, theirs), GroupLogic.eligibleToAdd(all, folderIsShared = true) { it == billed.id })
        assertTrue(GroupLogic.hasRoom(49))
        assertFalse(GroupLogic.hasRoom(50))
    }
}
