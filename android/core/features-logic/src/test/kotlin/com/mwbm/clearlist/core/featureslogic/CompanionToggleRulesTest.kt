package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Companion writes obey the List Rules on the phone (docs/widgets/DESIGN.md W11, W16; iOS bug 1.54): a queued widget, watch or
 * Live Activity tick is refused, held for approval or applied as an in-app tick would be. A port of iOS `CompanionRulesTests`,
 * name for name, but for the intent's tap guard, which is `ListWidgetModel.tapIsOffered` (`WidgetTest`); the repository's half (the tick that waits is sent as an in-app tick is) is `CompanionToggleRulesRoomTest`.
 */
class CompanionToggleRulesTest {
    private val alex = "00000000-0000-4000-a000-000000000001"
    private val sam = "00000000-0000-4000-a000-000000000002"
    private val at = Instant.parse("2027-01-15T08:00:00Z")
    private val editor = ItemActor(sam, ShareRole.EDITOR, isAdmin = false)
    private val admin = ItemActor(alex, ShareRole.EDITOR, isAdmin = true)
    private val viewer = ItemActor(sam, ShareRole.VIEWER, isAdmin = false)

    private fun list(
        rules: ListRules,
        shared: Boolean = true,
    ) = ClearList(
        id = UUID.fromString("00000000-0000-4000-8000-0000000000a1"),
        name = "Chores",
        isSharedRemotely = shared,
        shareRole = if (shared) ShareRole.EDITOR else null,
        sharedAccountScope = if (shared) "acct" else null,
        rules = rules,
    )

    private fun item(
        by: String? = alex,
        checked: Boolean = false,
        pendingBy: String? = null,
    ) = ListItem(
        id = UUID.fromString("00000000-0000-4000-8000-0000000000b1"),
        name = "Milk",
        addedByUserId = by,
        isChecked = checked,
        tickPendingBy = pendingBy,
    )

    private fun toggle(
        list: ClearList,
        item: ListItem,
        checked: Boolean,
    ) = ToggleRequest(list.id.toString(), item.id.toString(), checked, at)

    private fun apply(
        list: ClearList,
        item: ListItem,
        checked: Boolean,
        actor: ItemActor?,
    ) = CompanionToggle.apply(toggle(list, item, checked), item, list, "Sam", at, actor)

    @Test
    fun `a refused tick leaves the item alone`() {
        val list = list(ListRules(membersTick = false))
        assertNull(apply(list, item(), true, editor))
        assertEquals(TickOutcome.REFUSED, CompanionToggle.tickOutcome(toggle(list, item(), true), item(), list, editor))
    }

    @Test
    fun `a tick under approval waits like an in-app tick`() {
        val list = list(ListRules(tickApproval = true))
        val held = item()
        assertEquals(TickOutcome.PENDING, CompanionToggle.tickOutcome(toggle(list, held, true), held, list, editor))
        val (updated, _) = assertNotNull(apply(list, held, true, editor))
        // Ticked locally and signed, as an in-app tick is, until the server's reply settles it.
        assertTrue(updated.isChecked)
        assertEquals("Sam", updated.checkedBy)
    }

    @Test
    fun `a second tap on a waiting item changes nothing`() {
        val list = list(ListRules(tickApproval = true))
        assertNull(apply(list, item(pendingBy = sam), true, editor))
    }

    @Test
    fun `an admin's tick stands even under approval`() {
        val list = list(ListRules(tickApproval = true))
        val milk = item()
        assertEquals(TickOutcome.ALLOWED, CompanionToggle.tickOutcome(toggle(list, milk, true), milk, list, admin))
        assertTrue(assertNotNull(apply(list, milk, true, admin)).first.isChecked)
    }

    @Test
    fun `an allowed tick stands`() {
        val list = list(ListRules())
        assertTrue(assertNotNull(apply(list, item(), true, editor)).first.isChecked)
    }

    @Test
    fun `a member may tick their own item when members may not`() {
        val list = list(ListRules(membersTick = false))
        assertTrue(assertNotNull(apply(list, item(by = sam), true, editor)).first.isChecked)
    }

    @Test
    fun `an untick the rules refuse leaves the item ticked`() {
        val list = list(ListRules(membersTick = false))
        val ticked = item(checked = true)
        assertNull(apply(list, ticked, false, editor))
        // The author may take their own tick back.
        val mine = item(by = sam, checked = true)
        assertEquals(false, assertNotNull(apply(list, mine, false, editor)).first.isChecked)
    }

    @Test
    fun `a viewer changes nothing`() {
        val list = list(ListRules()).copy(shareRole = ShareRole.VIEWER)
        assertNull(apply(list, item(), true, viewer))
    }

    @Test
    fun `a personal list is never held`() {
        val list = list(ListRules(tickApproval = true, membersTick = false), shared = false)
        val owner = ItemActor.owner(sam)
        assertTrue(assertNotNull(apply(list, item(), true, owner)).first.isChecked)
        assertNull(CompanionToggle.tickOutcome(toggle(list, item(), true), item(), list, owner))
    }

    @Test
    fun `without an actor the tap is applied as it always was`() {
        val list = list(ListRules(membersTick = false))
        assertTrue(assertNotNull(apply(list, item(), true, actor = null)).first.isChecked)
    }
}
