package com.mwbm.clearlist.feature.sharing

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * "Open {group}" on a list in a group (iOS `ViewsShareListSheet.swift:145-151`, :849): on the note that says to leave through
 * the group, and on the "Do it on the group" alert a refused leave or hand-over opens, each opening the group's own People sheet.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class OpenGroupTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val opened = mutableListOf<UUID>()

    private fun show(state: ShareListState) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace()) {
                    ShareListSheet(
                        state,
                        ShareListActions(),
                        onDismiss = {},
                        onLeave = {},
                        onOpenGroup = { opened += it },
                        now = ShareListSamples.now,
                        zone = ShareListSamples.zone,
                        initialDetent = SheetDetent.Large,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    @Test
    fun theLeaveNoteOffersTheGroup() {
        val state = ShareListSamples.inGroupOwner()
        show(state)
        compose.onNodeWithTag("share-open-group").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open Holiday").performClick()
        assertEquals(listOf(state.groupId), opened)
    }

    @Test
    fun theRefusalAlertOpensTheGroup() {
        val state = ShareListSamples.inGroupOwner()
        show(
            state.copy(
                alert =
                    SharingAlert(
                        "This list is in a folder. Leave the folder instead.",
                        step = SharingStep.IN_GROUP,
                        openGroup = state.groupId,
                    ),
            ),
        )
        compose.onNodeWithText("Do it on the folder").assertIsDisplayed()
        compose.onNodeWithText("This list is in a folder. Leave the folder instead.").assertIsDisplayed()
        compose.onNodeWithTag("share-alert-open-group").performClick()
        assertEquals(listOf(state.groupId), opened)
    }
}
