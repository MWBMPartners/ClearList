package com.mwbm.clearlist.feature.listdetail

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.ShakeSuggest
import com.mwbm.clearlist.core.model.AisleCategory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorBuilder
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensorManager

/**
 * Shake to suggest on the screen, under touch and TalkBack (iOS `ShakeSuggestSheet`, ViewsShakeSuggestSheet.swift, and
 * `.onShake`): a shake of the phone reaches the screen with whether there's typing to undo, never while a sheet is
 * over the list; "Forgotten something?" with its subtitle, its chips read as buttons, selected once added, and
 * "Dismiss" becoming "Done · 1 added".
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class ShakeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val accelerometer = SensorBuilder.newBuilder().setType(Sensor.TYPE_ACCELEROMETER).build()
    private val calls = mutableListOf<String>()
    private val actions =
        ListDetailActions(
            shaken = { busy, presenting ->
                calls += "shaken busy=$busy presenting=$presenting"
                true
            },
            addShakeSuggestion = {
                calls += "add $it"
                true
            },
            dismissShake = { calls += "dismiss" },
            typed = { _, _ -> null },
        )
    private var sheet by mutableStateOf<ShakeSuggest.Sheet?>(null)
    private val common =
        ShakeSuggest.Sheet(
            listOf(
                ShakeSuggest.Suggestion("Butter", "🧈", AisleCategory.DAIRY),
                ShakeSuggest.Suggestion("Salt", "🧂", AisleCategory.SPICES_CONDIMENTS),
                ShakeSuggest.Suggestion("Toilet Paper", "🧻", AisleCategory.HOUSEHOLD),
            ),
            isPersonalized = false,
        )

    @After
    fun reset() {
        ShadowSensorManager.reset()
    }

    private fun show(listening: Boolean = true) {
        shadowOf(sensors).addSensor(accelerometer)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides inPlaceSheetWindow()) {
                    ListDetailScreen(
                        Gallery.state(Gallery.groceries, Gallery.groceryItems),
                        actions,
                        panel = Gallery.panel(Gallery.groceries, Gallery.groceryItems),
                        shakeSheet = sheet,
                        listensForShakes = listening,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** The phone shaken to and fro: two swings past 2.7 g an eighth of a second apart. */
    private fun shake(atMillis: Long) {
        compose.runOnUiThread {
            for ((millis, x) in listOf(atMillis to 30f, atMillis + 20 to 0f, atMillis + 125 to -30f, atMillis + 145 to 0f)) {
                shadowOf(sensors).sendSensorEventToListeners(
                    SensorEventBuilder
                        .newBuilder(accelerometer, floatArrayOf(x, SensorManager.STANDARD_GRAVITY, 0f))
                        .setTimestamp(millis * 1_000_000)
                        .build(),
                )
            }
        }
        compose.waitForIdle()
    }

    private val listening get() = shadowOf(sensors).listeners.isNotEmpty()

    @Test
    fun `a shake reaches the list, with whether there's typing to undo, and never while a sheet is over it`() {
        show()
        shake(1_000)
        assertEquals(listOf("shaken busy=false presenting=false"), calls)

        compose.onNodeWithTag("add-item").performClick()
        compose.onNodeWithTag("add-item").performTextInput("Mil")
        shake(3_000)
        assertEquals("shaken busy=true presenting=false", calls.last())

        sheet = common
        compose.waitForIdle()
        assertTrue("no shakes read while the sheet is up", !listening)
    }

    @Test
    fun `no shakes are read while Icon & Colour is over the list`() {
        // iOS counts `showLookSheet` as something over the list (ViewsListDetailView.swift:113-122).
        shadowOf(sensors).addSensor(accelerometer)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides inPlaceSheetWindow()) {
                    ListDetailScreen(
                        Gallery.state(Gallery.groceries, Gallery.groceryItems),
                        ListDetailActions(shaken = { _, _ -> true }, setListKind = {}, setListColour = {}, typed = { _, _ -> null }),
                        panel = Gallery.panel(Gallery.groceries, Gallery.groceryItems),
                        listensForShakes = true,
                        initialLookSheet = true,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Icon & Colour").assertIsDisplayed()
        assertTrue("no shakes read while Icon & Colour is up", !listening)
    }

    @Test
    fun `nothing reads the phone's motion where shakes don't apply`() {
        show(listening = false)
        assertTrue(!listening)
        shake(1_000)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `the sheet offers the commonly forgotten as buttons, and Dismiss says what was added`() {
        sheet = common
        show()
        compose.onNodeWithText("Forgotten something? 🤔").assertIsDisplayed()
        compose.onNodeWithText("Common items people forget").assertIsDisplayed()
        val butter =
            compose.onNode(
                hasText("Butter") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
                useUnmergedTree = false,
            )
        // No state until added: iOS says nothing, and TalkBack read "Not selected" before each one (M14a device check).
        butter.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        compose.onNodeWithText("Dismiss").assertIsDisplayed()

        compose.onNodeWithText("Salt").performClick()
        assertEquals(listOf("add 1"), calls)
        sheet = checkNotNull(sheet).markingAdded(1)?.first
        compose.waitForIdle()
        compose.onNode(hasText("Salt") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).assertIsSelected()
        compose.onNodeWithText("Done · 1 added").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Dismiss").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithText("Done · 1 added").performClick()
        compose.waitForIdle()
        assertEquals("dismiss", calls.last())
    }

    @Test
    fun `from purchase history it says so`() {
        sheet = common.copy(isPersonalized = true)
        show()
        compose.onNodeWithText("Based on your past purchases").assertIsDisplayed()
        compose.onNode(hasText("Toilet Paper")).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }
}
