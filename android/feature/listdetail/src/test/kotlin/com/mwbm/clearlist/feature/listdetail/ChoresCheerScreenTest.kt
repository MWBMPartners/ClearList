package com.mwbm.clearlist.feature.listdetail

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.ListType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The chores cheer as the list screen shows it (iOS `showTemplateToast`, ViewsListDetailView.swift:275-278,
 * 1069-1081): iOS's words above the add bar with its tick, announced politely, arriving with the success haptic; a
 * newer cheer replaces it.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ChoresCheerScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val chores = Gallery.state(Gallery.example.copy(listType = ListType.TODO), Gallery.exampleItems, household = Gallery.household)
    private var state: ListDetailState by mutableStateOf(chores)
    private var view: View? = null

    private fun show() {
        compose.setContent {
            view = LocalView.current
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }) { ListDetailScreen(state, ListDetailActions()) }
            }
        }
    }

    private fun announced(text: String) =
        compose
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and hasText(text))
            .assertIsDisplayed()

    /** What the screen's view last played (Robolectric records it). */
    private fun lastHaptic(): Int = shadowOf(checkNotNull(view)).lastHapticFeedbackPerformed()

    @Test
    fun `your last job done says so in iOS's words, politely, with the success haptic`() {
        show()
        assertTrue(compose.onAllNodesWithText("🌟", substring = true).fetchSemanticsNodes().isEmpty())

        state = chores.copy(toast = ListToast(ListToast.Kind.CHORES_DONE_MINE))
        compose.waitForIdle()

        announced("🌟 You finished all your jobs!")
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
    }

    @Test
    fun `someone else's says their name, and replaces the last`() {
        state = chores.copy(toast = ListToast(ListToast.Kind.CHORES_DONE_MINE))
        show()

        state = chores.copy(toast = ListToast(ListToast.Kind.CHORES_DONE, personName = "Sam"))
        compose.waitForIdle()

        announced("🌟 Sam finished every job!")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("🌟 You finished all your jobs!").fetchSemanticsNodes().isEmpty() }
    }
}
