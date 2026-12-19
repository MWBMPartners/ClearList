package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ItemActor
import com.mwbm.clearlist.core.featureslogic.ItemNameSplitting
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.wear.WatchActor
import com.mwbm.clearlist.core.wear.WatchItemNames
import com.mwbm.clearlist.core.wear.WatchRuleSet
import com.mwbm.clearlist.core.wear.WatchRules
import kotlin.test.Test
import kotlin.test.assertEquals

/** The standalone watch's rules are the phone's (docs/widgets/DESIGN.md W10, W42): the whole truth table through both. */
class WatchRulesParityTest {
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val sam = "aaaaaaaa-0000-4000-8000-000000000002"

    @Test
    fun `canAdd, widgetTick and canReview agree for every role, rule set, author and state`() {
        var cases = 0
        for (role in listOf("owner", "editor", "viewer")) {
            for (admin in listOf(true, false)) {
                for (bits in 0 until 32) {
                    val rules = ListRules(bits and 1 != 0, bits and 2 != 0, bits and 4 != 0, bits and 8 != 0, bits and 16 != 0)
                    val watchRules =
                        WatchRuleSet(rules.membersAdd, rules.membersTick, rules.tickApproval, rules.membersClear, rules.membersDeleteOwn)
                    val shareRole = ShareRole.entries.first { it.raw == role }
                    val actor = ItemActor(me, shareRole, admin)
                    val watchActor = WatchActor(me, role, admin)
                    assertEquals(ItemRules.canAdd(actor, rules), WatchRules.canAdd(watchActor, watchRules), "canAdd $role $admin $bits")
                    assertEquals(ItemRules.canReview(actor), WatchRules.canReview(watchActor), "canReview $role $admin $bits")
                    for (author in listOf(me, sam, null)) {
                        for (checked in listOf(true, false)) {
                            val item = ListItem(name = "x", isChecked = checked, addedByUserId = author)
                            assertEquals(
                                ItemRules.widgetTick(item, actor, rules),
                                WatchRules.widgetTick(checked, author, watchActor, watchRules),
                                "tick $role admin=$admin rules=$bits author=$author checked=$checked",
                            )
                            cases++
                        }
                    }
                }
            }
        }
        assertEquals(3 * 2 * 32 * 3 * 2, cases)
    }

    @Test
    fun `item names split alike`() {
        for (text in listOf(
            "milk and eggs, bread; also butter",
            "one\ntwo",
            "salt AND pepper also oil",
            "  ",
            "a,b,,c",
            "rice and also beans",
        )) {
            assertEquals(ItemNameSplitting.names(text), WatchItemNames.names(text), text)
        }
    }
}
