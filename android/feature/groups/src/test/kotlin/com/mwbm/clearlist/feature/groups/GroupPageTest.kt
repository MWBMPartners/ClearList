package com.mwbm.clearlist.feature.groups

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/** The group page's long press and "Activity" (iOS `GroupPage`, ViewsGroupPage.swift). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class GroupPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val removed = mutableListOf<UUID>()
    private val openedLists = mutableListOf<UUID>()
    private var activity = 0
    private val first =
        GroupsSamples.pageOwner.lists
            .first()
            .id

    private fun show(state: GroupPageState) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                GroupPage(
                    state,
                    onDone = {},
                    onOpenList = { openedLists += it },
                    onNewList = {},
                    onAddLists = {},
                    onRemoveList = { removed += it },
                    onPeople = {},
                    onRules = {},
                    onShare = {},
                    onActivity = { activity++ },
                )
            }
        }
    }

    @Test
    fun longPressRemovesAListFromTheGroup() {
        show(GroupsSamples.pageOwner)
        compose.onNodeWithTag("group-list-$first").assertHeightIsAtLeast(48.dp).performTouchInput { longClick() }
        compose.onNodeWithText("Remove from Group").performClick()
        assertEquals(listOf(first), removed)
        assertEquals(emptyList<UUID>(), openedLists)
    }

    @Test
    fun someoneWhoCannotManageHasNoLongPressMenu() {
        show(GroupsSamples.pageOwner.copy(canManage = false))
        compose.onNodeWithTag("group-list-$first").performTouchInput { longClick() }
        compose.onNodeWithText("Remove from Group").assertDoesNotExist()
    }

    @Test
    fun onlySomeoneWhoCanManageIsOfferedShare() {
        show(GroupsSamples.pageOwner.copy(canManage = false))
        compose.onNodeWithTag("group-people").assertExists()
        compose.onNodeWithTag("group-share").assertDoesNotExist()
    }

    @Test
    fun aRefusedChangeSaysWhy() {
        show(GroupsSamples.pageOwner.copy(problem = "Only admins can do that."))
        compose.onNodeWithTag("group-problem").assertExists()
        compose.onNodeWithText("Only admins can do that.").assertExists()
    }

    @Test
    fun aPersonalGroupCanBeShared() {
        show(GroupsSamples.pageOwner.copy(isShared = false))
        compose.onNodeWithTag("group-share").assertExists()
    }

    @Test
    fun aSharedGroupHasItsActivity() {
        show(GroupsSamples.pageOwner)
        compose.onNodeWithTag("group-activity").performScrollTo().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Activity").performClick()
        assertEquals(1, activity)
    }

    @Test
    fun aPersonalGroupHasNone() {
        show(GroupsSamples.pageOwner.copy(isShared = false))
        compose.onNodeWithTag("group-activity").assertDoesNotExist()
    }
}
