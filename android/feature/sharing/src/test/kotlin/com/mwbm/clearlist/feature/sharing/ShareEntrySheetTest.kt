package com.mwbm.clearlist.feature.sharing

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/** "Share {group}" or "Share this list only" before Share List (iOS `ShareEntrySheet`, ViewsGroupPage.swift). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ShareEntrySheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val group = UUID(0, 2)

    /** What the sheet was opened for: a group's id, or null for the list itself. */
    private val opened = mutableSetOf<UUID?>()
    private var dismissed = 0

    private fun show(entry: ShareEntry?) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace()) {
                    ShareEntrySheet(entry, onDismiss = { dismissed++ }) { opened += it }
                }
            }
        }
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    private val choice = ShareEntry(ShareGroupChoice(group, "Holiday", "Packing"))

    @Test
    fun theChoiceSaysBothInIosWords() {
        show(choice)
        compose.onNodeWithText("Share Holiday").assertHasClickAction()
        compose.onNodeWithText("Everyone you invite gets every list in the folder, now and later.").assertExists()
        compose.onNodeWithText("Share this list only").assertHasClickAction()
        compose.onNodeWithText("They see Packing and nothing else in the folder.").assertExists()
        assertEquals(emptySet<UUID?>(), opened)
    }

    @Test
    fun shareTheGroupOpensTheGroupsSheet() {
        show(choice)
        compose.onNodeWithTag("share-choice-group").performClick()
        settle()
        assertEquals(setOf<UUID?>(group), opened)
    }

    @Test
    fun shareThisListOnlyOpensTheListsSheet() {
        show(choice)
        compose.onNodeWithTag("share-choice-list").performClick()
        settle()
        assertEquals(setOf<UUID?>(null), opened)
    }

    @Test
    fun cancelDismisses() {
        show(choice)
        compose.onNodeWithText("Cancel").performClick()
        settle()
        assertEquals(1, dismissed)
        assertEquals(emptySet<UUID?>(), opened)
    }

    @Test
    fun nothingToChooseGoesStraightToTheList() {
        show(ShareEntry())
        assertEquals(setOf<UUID?>(null), opened)
    }

    @Test
    fun nothingShowsUntilTheListIsRead() {
        show(null)
        compose.onNodeWithTag("share-choice").assertDoesNotExist()
        assertEquals(emptySet<UUID?>(), opened)
    }
}
