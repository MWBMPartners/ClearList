package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.GroupActionRules.Action.ARCHIVE
import com.mwbm.clearlist.core.featureslogic.GroupActionRules.Action.COLOUR
import com.mwbm.clearlist.core.featureslogic.GroupActionRules.Action.DELETE
import com.mwbm.clearlist.core.featureslogic.GroupActionRules.Action.LEAVE
import com.mwbm.clearlist.core.featureslogic.GroupActionRules.Action.PEOPLE
import com.mwbm.clearlist.core.featureslogic.GroupActionRules.Action.RENAME
import com.mwbm.clearlist.core.model.ShareRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Groups tab's actions, finding Insights by search and what dictation puts in quick add (iOS `GroupActionTests`). */
class GroupActionRulesTest {
    private fun actions(
        shared: Boolean,
        role: ShareRole?,
        admin: Boolean = false,
        available: Boolean? = true,
    ) = GroupActionRules.actions(shared, role, admin, available)

    @Test
    fun `permissions are V1's`() {
        assertEquals(listOf(COLOUR, RENAME, PEOPLE, ARCHIVE, DELETE), actions(false, null, admin = true))
        assertEquals(listOf(COLOUR, RENAME, PEOPLE, ARCHIVE, LEAVE, DELETE), actions(true, ShareRole.OWNER, admin = true))
        // An owner can't leave a server without ownership hand-over.
        assertEquals(listOf(COLOUR, RENAME, PEOPLE, ARCHIVE, DELETE), actions(true, ShareRole.OWNER, admin = true, available = false))
        assertEquals(listOf(COLOUR, RENAME, PEOPLE, ARCHIVE, LEAVE), actions(true, ShareRole.EDITOR, admin = true))
        assertEquals(listOf(COLOUR, RENAME, ARCHIVE, LEAVE), actions(true, ShareRole.EDITOR))
        assertEquals(listOf(LEAVE), actions(true, ShareRole.VIEWER))
        assertEquals(listOf(ARCHIVE), actions(true, ShareRole.REVOKED))
    }

    @Test
    fun `archiving says who it is for`() {
        assertTrue("come back" in GroupActionRules.archiveMessage(false))
        assertTrue("only for you" in GroupActionRules.archiveMessage(true))
    }

    @Test
    fun `the words that find Insights`() {
        for (query in listOf("ins", "Insights", " analytics ", "spend", "budget", "receipts", "price")) {
            assertTrue(InsightsSearch.matches(query), query)
        }
        for (query in listOf("", "in", "milk", "insightful", "my budget")) assertFalse(InsightsSearch.matches(query), query)
    }

    @Test
    fun `what is heard follows what was there`() {
        assertEquals("milk and eggs", DictationText.join("", " milk and eggs "))
        assertEquals("bread, milk", DictationText.join("bread", "milk"))
        assertEquals("bread", DictationText.join("bread ", ""))
    }
}
