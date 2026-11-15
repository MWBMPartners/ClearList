package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * A row's words that read the clock follow it on their own, a minute at a time, with nothing else on the screen
 * changing: "Added 4 min. ago" becomes "5 min.", and "Due today" becomes "Overdue" once the date has passed. A shared
 * Groceries at 09:41: Milk due at 09:41:30, Sourdough added at 09:37, Eggs collected. Each row asks [LocalZone] once as
 * it composes, so counting the asks counts the rows drawn again.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ItemRowClockTest {
    @get:Rule
    val compose = createComposeRule()

    private val start: Instant = Gallery.NOW
    private var startMillis = 0L

    /** The screen's clock: [start] plus the test clock's time since the screen was set. */
    private val clock: () -> Instant = { start.plusMillis(compose.mainClock.currentTime - startMillis) }

    private var composed = 0
    private val zone: () -> ZoneId = {
        composed++
        ZoneOffset.UTC
    }

    private val actions = ListDetailActions()
    private val shared = Gallery.groceries.copy(isSharedRemotely = true, sharedAccountScope = "account", shareRole = ShareRole.EDITOR)
    private val items =
        listOf(
            ListItem(
                id = testId(10),
                name = "Milk",
                category = AisleCategory.DAIRY,
                dueDate = start.plusSeconds(30),
                createdAt = start.minusSeconds(240),
            ),
            ListItem(
                id = testId(11),
                name = "Sourdough",
                category = AisleCategory.BAKERY,
                sortOrder = 1,
                createdAt = start.minusSeconds(240),
            ),
            ListItem(
                id = testId(12),
                name = "Eggs",
                category = AisleCategory.DAIRY,
                sortOrder = 2,
                isChecked = true,
                checkedAt = start.minusSeconds(60),
                createdAt = start.minusSeconds(600),
            ),
        )
    private val state = Gallery.state(shared, items, expanded = true)

    @Test
    fun `a row's age and due date follow the clock a minute at a time, with nothing else changing`() {
        startMillis = compose.mainClock.currentTime
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides clock, LocalZone provides zone) {
                    ListDetailScreen(state, actions)
                }
            }
        }
        compose.onNodeWithText("Due today", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Added 4 min", substring = true).assertIsDisplayed()
        compose.waitForIdle()
        composed = 0

        // A minute on, past Milk's due time: the state is the same.
        compose.mainClock.advanceTimeBy(60_000)
        compose.onNodeWithText("Overdue", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Added 5 min", substring = true).assertIsDisplayed()
        // Milk and Sourdough, whose words read the clock, were drawn again; collected Eggs, which says nothing of it, wasn't.
        assertEquals(2, composed)
    }

    @Test
    fun `a list left open while the phone slept shows the right times as soon as it starts again`() {
        startMillis = compose.mainClock.currentTime
        var slept = 0L
        val wall: () -> Instant = { clock().plusMillis(slept) }
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
                override val lifecycle: Lifecycle get() = registry
            }
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides wall, LocalZone provides zone, LocalLifecycleOwner provides owner) {
                    ListDetailScreen(state, actions)
                }
            }
        }
        compose.onNodeWithText("Due today", substring = true).assertIsDisplayed()

        // The screen stops, and two hours pass in deep sleep, where `delay` doesn't count: the test clock stands still.
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        slept = 2 * 60 * 60 * 1000L
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }

        // Started again, before any minute has ticked: Milk is overdue at once.
        compose.onNodeWithText("Overdue", substring = true).assertIsDisplayed()
    }
}
