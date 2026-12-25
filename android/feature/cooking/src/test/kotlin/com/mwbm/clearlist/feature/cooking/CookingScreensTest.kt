package com.mwbm.clearlist.feature.cooking

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
