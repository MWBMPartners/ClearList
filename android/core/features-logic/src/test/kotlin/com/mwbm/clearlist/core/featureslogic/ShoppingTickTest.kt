package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Whether the ongoing shopping notice offers a row's tick (iOS `ListItem.liveActivityCanTick`, docs/widgets/DESIGN.md §6.1):
 * the same rule the widgets use, so a row the List Rules would refuse is text, not a button.
 */
class ShoppingTickTest {
    private val me = "00000000-0000-4000-8000-0000000000aa"
    private val other = "00000000-0000-4000-8000-0000000000bb"
    private val editor = ItemActor(me, ShareRole.EDITOR, isAdmin = false)
    private val admin = ItemActor(me, ShareRole.EDITOR, isAdmin = true)
    private val viewer = ItemActor(me, ShareRole.VIEWER, isAdmin = false)

    private fun shared(rules: ListRules = ListRules.EVERYDAY) =
        ClearList(name = "Shop", listType = ListType.GROCERY, isSharedRemotely = true, shareRole = ShareRole.EDITOR, rules = rules)

    private val theirs = ListItem(name = "Milk", category = AisleCategory.DAIRY, addedByUserId = other)
    private val mine = ListItem(name = "Eggs", category = AisleCategory.DAIRY, addedByUserId = me)
    private val noMembersTick = ListRules(membersTick = false)

    @Test
    fun `a personal list is always tickable`() {
        val personal = ClearList(name = "Mine", listType = ListType.GROCERY)
        assertTrue(ShoppingTick.canTick(theirs, personal, viewer))
        val content = ShoppingModeContent.of(personal, listOf(theirs))
        assertTrue(
            content
                .liveState(actor = viewer)
                .currentAisleItems
                .orEmpty()
                .all { it.isTickable },
        )
    }

    @Test
    fun `a shared list refuses a viewer and a member the rules stop`() {
        assertFalse(ShoppingTick.canTick(theirs, shared(), viewer))
        assertTrue(ShoppingTick.canTick(theirs, shared(), editor))
        assertFalse(ShoppingTick.canTick(theirs, shared(noMembersTick), editor), "someone else's item with members-tick off")
        assertTrue(ShoppingTick.canTick(mine, shared(noMembersTick), editor), "their own item is still theirs to tick")
        assertTrue(ShoppingTick.canTick(theirs, shared(noMembersTick), admin))
        assertTrue(ShoppingTick.canTick(theirs, shared(ListRules.CHORES), editor), "a pending tick is accepted, not refused")
    }

    @Test
    fun `a solo notice draws the refused rows as text and keeps the others`() {
        val list = shared(noMembersTick)
        val content = ShoppingModeContent.of(list, listOf(theirs, mine))
        val rows = content.liveState(actor = editor).currentAisleItems.orEmpty()
        assertEquals(mapOf("Milk" to false, "Eggs" to true), rows.associate { it.name to it.isTickable })
        // Without an actor (nothing known yet) every row reads as tickable, as before.
        assertTrue(
            content
                .liveState()
                .currentAisleItems
                .orEmpty()
                .all { it.isTickable },
        )
    }

    @Test
    fun `a combined notice follows the source a tap would toggle`() {
        val list = shared(noMembersTick)
        val snap = ShoppingSnapshot(listOf(list), mapOf(list.id to listOf(theirs, mine)))
        val session = CombinedShoppingSession(snap.lists, snap.items)
        val content = checkNotNull(CombinedShoppingContent.of(session, snap))
        val rows = content.liveState(actor = { editor }).currentAisleItems.orEmpty()
        assertEquals(mapOf("Milk" to false, "Eggs" to true), rows.associate { it.name to it.isTickable })
        assertTrue(
            content
                .liveState(actor = { viewer })
                .currentAisleItems
                .orEmpty()
                .none { it.isTickable },
        )
        assertTrue(
            content
                .liveState()
                .currentAisleItems
                .orEmpty()
                .all { it.isTickable },
        )
    }
}
