package com.mwbm.clearlist.feature.groups

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

/** The folder page's sections and "Activity" (iOS `GroupPage`, ViewsGroupPage.swift). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class GroupPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val asked = mutableListOf<List<UUID>>()
    private var activity = 0

    private fun show(state: GroupPageState) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                GroupPage(
                    state,
                    onDone = {},
                    onNewList = {},
                    onAddLists = {},
                    onPeople = {},
                    onRules = {},
                    onShare = {},
                    onActivity = { activity++ },
                    listRows = { asked += it },
                )
            }
        }
    }

    @Test
    fun theRowsAreAskedForTheFoldersListsThenTheOnesOnlyYouSee() {
        show(GroupsSamples.pageWithOwnLists)
        assertEquals(listOf(GroupsSamples.lists, GroupsSamples.pageWithOwnLists.own), asked.distinct())
        compose.onNodeWithText("Only You See These Here", ignoreCase = true).assertExists()
        compose.onNodeWithText("People in this folder can't see these. Share a list itself to let them in.").assertExists()
    }

    @Test
    fun withNothingOfYourOwnThereIsNoSuchSection() {
        show(GroupsSamples.pageOwner)
        compose.onNodeWithTag("group-own-lists").assertDoesNotExist()
    }

    @Test
    fun someoneWhoCannotManageIsOfferedNoNewList() {
        show(GroupsSamples.pageOwner.copy(canManage = false))
        compose.onNodeWithTag("group-new-list").assertDoesNotExist()
        compose.onNodeWithTag("group-add-lists").assertDoesNotExist()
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
