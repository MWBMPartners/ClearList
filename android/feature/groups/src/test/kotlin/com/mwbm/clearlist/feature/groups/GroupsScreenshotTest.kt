package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.UndoBar
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * Every group screen and state in each of the five styles, light and dark
 * (src/test/screenshots/groups/<screen>-<style>-<mode>.png): the group page, the share choice, List Rules (the three presets, a grouped
 * list following the group and customised, and read-only), pending ticks (the row with the banner, the admin's review sheet and a
 * member's), the history (an admin's and a member's, and Empty history asking), New Group, Add Lists, Move to Group (and its
 * confirmations), the group's people, and the bulk-clear undo. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class GroupsScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun shoot(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalPromptWindow provides InPlacePrompts) {
                    // An iPhone 17 Pro's status bar and home indicator, as the other goldens leave them.
                    Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                        Spacer(Modifier.height(62.dp))
                        Box(Modifier.weight(1f)) { content() }
                        Spacer(Modifier.height(34.dp))
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/groups/$name-${style.raw}-$mode.png")
    }

    private val none = {}

    @Test
    fun groupsHome() =
        shoot("groups-home") {
            GroupsHomeFrame(
                GroupsHomeState(
                    groups =
                        listOf(
                            GroupsHomeRow(UUID(0, 1), "Holiday", "🏖️", 3, 12, listOf("Packing", "Tickets", "Food"), people = 3),
                            GroupsHomeRow(UUID(0, 2), "Home", "🏠", 0, 0, emptyList(), people = null),
                        ),
                    loaded = true,
                ),
                onOpenGroup = {},
                onNewGroup = {},
                tabBar = {},
            )
        }

    @Test
    fun groupsHomeEmpty() = shoot("groups-home-empty") { GroupsHomeFrame(GroupsHomeState(loaded = true), {}, {}, {}) }

    @Test
    fun groupPage() =
        shoot("group-page") {
            GroupPage(GroupsSamples.pageWithOwnLists, none, none, none, none, none, none)
        }

    @Test
    fun groupPageOtherItems() =
        shoot("group-page-other-items") {
            GroupPage(GroupsSamples.pageWithOtherItems, none, none, none, none, none, none)
        }

    @Test
    fun shareChoice() = shoot("share-choice") { ShareChoice("Holiday", "Packing", none, none, none) }

    @Test
    fun rulesEveryday() = shoot("rules-everyday") { ListRulesPage(GroupsSamples.everyday, none, {}, { _, _ -> }, none, none) }

    @Test
    fun rulesChores() = shoot("rules-chores") { ListRulesPage(GroupsSamples.chores, none, {}, { _, _ -> }, none, none) }

    @Test
    fun rulesCustom() = shoot("rules-custom") { ListRulesPage(GroupsSamples.custom, none, {}, { _, _ -> }, none, none) }

    @Test
    fun rulesFollowingGroup() =
        shoot("rules-following-group") {
            ListRulesPage(GroupsSamples.followingGroup, none, {}, { _, _ -> }, none, none)
        }

    @Test
    fun rulesCustomised() = shoot("rules-customised") { ListRulesPage(GroupsSamples.customised, none, {}, { _, _ -> }, none, none) }

    @Test
    fun rulesReadOnly() = shoot("rules-read-only") { ListRulesPage(GroupsSamples.readOnly, none, {}, { _, _ -> }, none, none) }

    @Test
    fun pendingTick() =
        shoot("pending-tick") {
            Column(Modifier.padding(top = 12.dp)) {
                PendingTicksBanner(2, none)
                PendingTickRow(GroupsSamples.waiting[0])
                PendingTickRow(GroupsSamples.waiting[1].copy(tickerName = null))
            }
        }

    @Test
    fun pendingReviewAdmin() =
        shoot("pending-review-admin") {
            PendingTicksSheet(GroupsSamples.waiting, canReview = true, onApprove = {
            }, onReject = {}, onWithdraw = {}, onApproveAll = none, onDone = none)
        }

    @Test
    fun pendingReviewMember() =
        shoot("pending-review-member") {
            PendingTicksSheet(GroupsSamples.waiting, canReview = false, onApprove = {
            }, onReject = {}, onWithdraw = {}, onApproveAll = none, onDone = none)
        }

    @Test
    fun historyAdmin() = shoot("history-admin") { HistoryPage(GroupsSamples.history, none, {}, none) }

    @Test
    fun historyMember() = shoot("history-member") { HistoryPage(GroupsSamples.historyMember, none, {}, none) }

    @Test
    fun historyEmptyAsking() = shoot("history-empty-asking") { HistoryPage(GroupsSamples.history, none, {}, none, confirmingEmpty = true) }

    @Test
    fun newGroup() = shoot("new-group") { NewGroupSheet(NewGroupState("Holiday", "🏖️", "#FF9500"), {}, {}, {}, none, none) }

    @Test
    fun newGroupEmpty() = shoot("new-group-empty") { NewGroupSheet(NewGroupState("", "📁", "#007AFF"), {}, {}, {}, none, none) }

    @Test
    fun addLists() = shoot("add-lists") { AddListsPicker(GroupsSamples.addChoices, setOf(GroupsSamples.addChoices[0].id), {}, none, none) }

    @Test
    fun moveToGroup() = shoot("move-to-group") { MoveToGroupPicker("Packing", none, GroupsSamples.moveTargets, {}, none) }

    @Test
    fun moveConfirmation() =
        shoot("move-confirmation") {
            MoveToGroupPicker("Packing", none, GroupsSamples.moveTargets, {}, none)
            MoveConfirmation(MoveConfirmKind.JOIN_OWNER_CHANGES, "Holiday", "Sam", none, none)
        }

    @Test
    fun removeConfirmation() =
        shoot("remove-confirmation") {
            MoveToGroupPicker("Packing", none, emptyList(), {}, none)
            MoveConfirmation(MoveConfirmKind.LEAVE, "Holiday", null, none, none)
        }

    @Test
    fun groupPeople() =
        shoot("group-people") {
            Column { GroupPeopleSection(GroupsSamples.people, "Holiday") }
        }

    @Test
    fun listOnlyPeople() =
        shoot("list-only-people") {
            Column { GroupPeopleSection(GroupsSamples.people, null) }
        }

    @Test
    fun clearToast() =
        shoot("clear-toast") {
            Box(Modifier.fillMaxSize().padding(16.dp)) {
                Box(Modifier.fillMaxWidth().align(androidx.compose.ui.Alignment.BottomCenter)) {
                    UndoBar(pluralStringResource(R.plurals.cleared_toast, 6, 6), onUndo = {})
                }
            }
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
