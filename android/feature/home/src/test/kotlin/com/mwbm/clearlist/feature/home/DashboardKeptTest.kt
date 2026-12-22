package com.mwbm.clearlist.feature.home

import android.content.Context
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/** Home's "Kept for later" row (iOS `keptRow`, ViewsDashboardView.swift), and an Ask change this version can't read. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class DashboardKeptTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<UUID>()

    private fun show(kept: KeptRow?) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                DashboardFrame(
                    DashboardState(loaded = true, now = HomeSamples.now),
                    HomeSamples.state(),
                    DashboardActions(openList = { opened += it }),
                    quickAdd = null,
                    tabBar = {},
                    kept = kept,
                )
            }
        }
    }

    @Test
    fun theRowSaysHowManyThingsAreKeptAndOpensTheList() {
        show(KeptRow(UUID(0, 1), "Kept for later", 2))
        compose.onNodeWithText("Private. Things kept: 2").assertExists()
        compose
            .onNodeWithTag("home-kept")
            .performScrollTo()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(listOf(UUID(0, 1)), opened)
    }

    @Test
    fun noRowWithNothingKept() {
        show(null)
        compose.onNodeWithTag("home-kept").assertDoesNotExist()
    }

    @Test
    fun theRowIsTheKeptListOnceSomethingIsInIt() {
        val state = HomeSamples.state()
        val list =
            state.content.lists.first {
                state.content
                    .stats(it)
                    .items
                    .isNotEmpty()
            }
        val unticked =
            state.content
                .stats(list)
                .items
                .count { !it.isChecked }
        assertEquals(KeptRow(list.id, list.name, unticked), KeptRow.of(state) { it.id == list.id })
        assertNull(KeptRow.of(state) { false })
    }

    @Test
    fun anUnknownAskChangeSaysWhatIosSays() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Update ClearList to use it.", askString(context, AskText(AskWord.UPDATE_APP)))
    }
}
