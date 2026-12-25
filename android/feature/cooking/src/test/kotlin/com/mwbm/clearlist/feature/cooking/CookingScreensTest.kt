package com.mwbm.clearlist.feature.cooking

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mwbm.clearlist.core.data.cooking.CookingAlerts
import com.mwbm.clearlist.core.data.cooking.CookingEngine
import com.mwbm.clearlist.core.data.cooking.CookingStore
import com.mwbm.clearlist.core.data.cooking.CookingTransport
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.featureslogic.CookAlert
import com.mwbm.clearlist.core.featureslogic.CookClock
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookReply
import com.mwbm.clearlist.core.featureslogic.CookSessionState
import com.mwbm.clearlist.core.model.Recipe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/** The cooking screens over the real engine: cook, time, leave and come back, finish; and a shared session. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class CookingScreensTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private var clock = CookClock(CookingSamples.NOW, 500, "a")
    private val armed = mutableMapOf<String, Long>()

    private val alerts =
        object : CookingAlerts {
            override fun arm(
                id: String,
                seconds: Long,
            ) {
                armed[id] = seconds
            }

            override fun cancel(id: String) {
                armed.remove(id)
            }

            override fun post(alert: CookAlert) = Unit
        }

    private val noServer =
        object : CookingTransport {
            override suspend fun start(
                project: String,
                plan: String,
                cooks: List<String>,
            ): CookReply = error("alone")

            override suspend fun sync(
                project: String,
                session: String?,
                after: Int,
                events: JsonArray,
            ): CookReply = error("alone")

            override suspend fun end(
                project: String,
                session: String,
            ) = error("alone")
        }

    private fun engine() =
        CookingEngine(
            CookingStore(folder.root),
            { clock },
            alerts,
            noServer,
            { "guest" },
            { true },
            CoroutineScope(Dispatchers.Unconfined),
        ).also { it.restore() }

    @Composable
    private fun Themed(content: @Composable () -> Unit) {
        ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
            CompositionLocalProvider(LocalPromptWindow provides InPlacePrompts) { content() }
        }
    }

    @Composable
    private fun Page(
        state: CookSessionState,
        engine: CookingEngine?,
        taps: MutableList<Pair<CookPlan.EventKind, String>> = mutableListOf(),
    ) {
        CookingPage(
            state = state,
            now = engine?.now ?: CookingSamples.NOW,
            isOffline = false,
            notice = null,
            isAnother = false,
            onClose = {},
            onRanOut = {},
            actions =
                CookingActions(
                    tap = { kind, step ->
                        taps.add(kind to step)
                        engine?.tap(kind, step) ?: false
                    },
                    setServingTime = {},
                    end = {},
                    leave = {},
                    dismissNotice = {},
                ),
        )
    }

    @Test
    fun cookTimeComeBackAndFinish() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        var engine = engine()
        engine.startAlone(CookPayload.make(listOf(CookingSamples.pasta), serveAt = CookingSamples.NOW + 3600))
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            Themed {
                val snapshot by engine.snapshot.collectAsState()
                snapshot.state?.let { Page(it, engine) }
            }
        }
        compose.onNodeWithTag("cooking-primary").performClick()
        assertEquals(mapOf("clearlist.cook.a/s2" to 600L), armed)
        compose.onNodeWithTag("cooking-timer", useUnmergedTree = true).assert(hasContentDescription("Timer, about 10 minutes left"))
        compose.onNodeWithText("10:00", useUnmergedTree = true).assertDoesNotExist()

        // Killed and opened again five minutes on.
        clock = clock.copy(wall = clock.wall + 300, mono = clock.mono + 300)
        engine = engine()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("cooking-timer", useUnmergedTree = true).assert(hasContentDescription("Timer, about 5 minutes left"))
        assertEquals(mapOf("clearlist.cook.a/s2" to 300L), armed)

        compose.onNodeWithTag("cooking-primary").performClick()
        assertTrue(armed.isEmpty())
        compose.onNodeWithTag("cooking-undo").performScrollTo().assertIsDisplayed()
        // The second step, then every step is done and no button is left.
        compose.onNodeWithTag("cooking-secondary").performClick()
        compose.onNodeWithText("Every step is marked done.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("cooking-primary").assertDoesNotExist()

        compose.onNodeWithTag("cooking-more").performClick()
        compose.onNodeWithTag("cooking-end").performClick()
        compose.onNodeWithText("End cooking?").assertIsDisplayed()
    }

    @Composable
    private fun Steps(
        engine: CookingEngine,
        ended: () -> Unit = {},
    ) {
        val snapshot by engine.snapshot.collectAsState()
        val state = snapshot.state ?: return
        CookingStepsPage(
            state = state,
            now = engine.now,
            isAnother = false,
            onClose = {},
            onSetTime = null,
            onRanOut = {},
            actions =
                StepActions(
                    show = engine::show,
                    tap = { kind, step -> engine.tap(kind, step) },
                    setTimer = engine::setTimer,
                    restart = { step, minutes -> engine.restart(step, minutes) },
                    end = ended,
                ),
        )
    }

    private fun label(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    @Test
    fun aTimerGoesOnWhenTheCookMovesOnAndIsNamedUntilDealtWith() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val engine = engine()
        engine.startAlone(CookPayload.stepByStep(listOf(CookingSamples.soup)))
        var ended = 0
        compose.setContent { Themed { Steps(engine) { ended++ } } }
        compose.onNodeWithText("Step 1 of 5").assertIsDisplayed()
        // A step with no time is done with by going on; a timer is offered for it.
        label("cooking-add-timer").assertExists()
        compose.onNodeWithTag("cooking-forward").performClick()
        compose.onNodeWithText("Start 10 Min Timer").assertExists()
        label("cooking-timer").assert(hasContentDescription("Timer, 10 minutes, not started"))
        compose.onNodeWithTag("cooking-timer-button").performScrollTo().performClick()
        assertEquals(mapOf("clearlist.cook.a/s2" to 600L), armed)

        compose.onNodeWithTag("cooking-forward").performClick()
        compose.onNodeWithText("Step 3 of 5").performScrollTo().assertIsDisplayed()
        compose
            .onNodeWithTag("cooking-strip-1")
            .assert(hasContentDescription("Simmer the tomatoes, about 10 minutes left"))
        assertEquals(setOf("clearlist.cook.a/s2"), armed.keys)

        // To the last step, then finishing asks while that timer runs.
        compose.onNodeWithTag("cooking-step-4").performScrollTo().performClick()
        compose.onNodeWithTag("cooking-forward").performClick()
        compose.onNodeWithText("A timer is still running").assertIsDisplayed()
        compose.onNodeWithText("Simmer the tomatoes: 10:00 left").assertIsDisplayed()
        compose.onNodeWithText("Keep Cooking").performClick()
        assertEquals(0, ended)
        compose.onNodeWithTag("cooking-forward").performClick()
        compose.onNodeWithTag("cooking-finish-anyway").performClick()
        assertEquals(1, ended)
    }

    @Test
    fun aTimerThatIsUpCanBeMarkedDoneFromItsStripOrGivenAMinute() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val engine = engine()
        engine.startAlone(CookPayload.stepByStep(listOf(CookingSamples.soup)))
        engine.show("a/s2")
        engine.tap(CookPlan.EventKind.STARTED, "a/s2")
        clock = clock.copy(wall = clock.wall + 700, mono = clock.mono + 700)
        compose.setContent { Themed { Steps(engine) } }
        label("cooking-timer").assert(hasContentDescription("Time's up. Check the food."))
        compose.onNodeWithTag("cooking-plus").performScrollTo().performClick()
        assertEquals(mapOf("clearlist.cook.a/s2" to 60L), armed)

        clock = clock.copy(wall = clock.wall + 100, mono = clock.mono + 100)
        // Back leaves the step as it is; going on would have marked it done.
        compose.onNodeWithTag("cooking-back").performClick()
        compose.onNodeWithTag("cooking-strip-1").assert(hasContentDescription("Time's up: Simmer the tomatoes for 10 minutes"))
        compose.onNodeWithTag("cooking-strip-done-1").performClick()
        compose.onNodeWithTag("cooking-strip-1").assertDoesNotExist()
    }

    @Test
    fun aTimeCanBeChangedAndAStepWithTwoTimesOffersBoth() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val engine = engine()
        engine.startAlone(CookPayload.stepByStep(listOf(CookingSamples.soup)))
        engine.show("a/s2")
        compose.setContent { Themed { Steps(engine) } }
        compose.onNodeWithTag("cooking-plus").performScrollTo().performClick()
        compose.onNodeWithText("Start 11 Min Timer").assertExists()
        compose.onNodeWithTag("cooking-minus").performClick()
        compose.onNodeWithTag("cooking-minus").performClick()
        compose.onNodeWithText("Start 9 Min Timer").assertExists()
    }

    @Test
    fun theChooserAsksWhatIsCookingOrSaysThereIsNothing() {
        var recipes by mutableStateOf(listOf(Recipe(name = "Green Curry")))
        var chosen: Recipe? = null
        compose.setContent { Themed { CookingChooser(recipes, { chosen = it }, {}) } }
        compose.onNodeWithText("What are you cooking?").assertIsDisplayed()
        compose.onNodeWithTag("cooking-choose-Green Curry").performClick()
        assertEquals("Green Curry", chosen?.name)
        recipes = emptyList()
        compose.onNodeWithText("No recipes yet").assertIsDisplayed()
    }

    @Test
    fun aSharedSessionShowsWhoHasWhatAndAsksBeforeTakingOver() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val taps = mutableListOf<Pair<CookPlan.EventKind, String>>()
        compose.setContent { Themed { Page(CookingSamples.together(), null, taps) } }
        compose.onNodeWithText("Cooking Together").assertIsDisplayed()
        compose.onNodeWithText("Sam").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Doing: Leave it to rest. · 0 done").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("cooking-step-menu-1").performScrollTo().performClick()
        compose.onNode(hasText("Done") and hasAnyAncestor(isPopup()), useUnmergedTree = true).performClick()
        compose.onNodeWithText("Sam has this step. Change it?").assertIsDisplayed()
        assertTrue(taps.isEmpty())
        compose.onNodeWithTag("cooking-confirm").performClick()
        assertEquals(listOf(CookPlan.EventKind.FINISHED to "a/s3"), taps)
    }

    @Test
    fun aViewerCannotTap() {
        compose.setContent { Themed { Page(CookingSamples.together(canTap = false), null) } }
        compose.onNodeWithTag("cooking-primary").assertDoesNotExist()
        compose.onNodeWithTag("cooking-secondary").assertDoesNotExist()
        compose.onNodeWithTag("cooking-step-menu-0").assertDoesNotExist()
        compose.onNodeWithText("You're watching. Only people who can edit the project can tap.").assertIsDisplayed()
    }

    @Test
    fun aStoppedSessionSaysWhy() {
        compose.setContent { Themed { CookingStopped("This cooking session has ended.") {} } }
        compose.onNodeWithText("Cooking Stopped").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("cooking-primary").fetchSemanticsNodes().size)
    }
}
