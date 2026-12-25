package com.mwbm.clearlist

import android.app.Application
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.SensorBuilder
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensorManager
import java.time.Duration
import javax.inject.Inject

/**
 * Shake to suggest on the app's Hilt graph (M12m), with Android's accelerometer (Robolectric's): shaking the phone on
 * the starter Groceries opens "Forgotten something?" with the commonly forgotten, a chip adds its item, Done closes it
 * and the shake's time is kept for the cooldown; with Shake to Suggest off, a shake does nothing.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ShakeFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var store: ListStore

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val sensors by lazy { context.getSystemService(SensorManager::class.java) }
    private val accelerometer = SensorBuilder.newBuilder().setType(Sensor.TYPE_ACCELEROMETER).build()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
        shadowOf(sensors).addSensor(accelerometer)
    }

    @After
    fun reset() {
        ShadowSensorManager.reset()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            MainLooper.idleFor(Duration.ofMillis(50))
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** The phone shaken to and fro, [atMillis] after boot: two swings past 2.7 g an eighth of a second apart. */
    private fun shake(atMillis: Long) {
        for ((millis, x) in listOf(atMillis to 30f, atMillis + 20 to 0f, atMillis + 125 to -30f, atMillis + 145 to 0f)) {
            scenario!!.onActivity {
                shadowOf(sensors).sendSensorEventToListeners(
                    SensorEventBuilder
                        .newBuilder(accelerometer, floatArrayOf(x, SensorManager.STANDARD_GRAVITY, 0f))
                        .setTimestamp(millis * 1_000_000)
                        .build(),
                )
            }
        }
    }

    private fun openGroceries() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries = runBlocking { lists.allLists() }.single().toDomain()
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries.id}"))) }
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() && shadowOf(sensors).listeners.isNotEmpty() }
    }

    @Test
    fun `shaking on Groceries suggests the commonly forgotten, and a chip adds its item`() {
        openGroceries()
        shake(1_000)
        waitFor { shows("Forgotten something? 🤔") }
        assertTrue(shows("Common items people forget"))
        assertTrue(settings[AppSetting.SHAKE_LAST_TRIGGER] > 0)

        compose.onNodeWithText("Olive Oil").performClick()
        waitFor { shows("Done · 1 added") }
        val groceries = runBlocking { lists.allLists() }.single().toDomain()
        waitFor { runBlocking { store.items(groceries.key) }.any { it.name == "Olive Oil" } }

        compose.onNodeWithText("Done · 1 added").performClick()
        waitFor { !shows("Forgotten something? 🤔") }
        assertEquals(0, settings[AppSetting.SHAKE_DISMISS_NO_ADD])
        // Shaking again at once: inside the 10 s cooldown, nothing opens.
        shake(3_000)
        repeat(10) { MainLooper.idleFor(Duration.ofMillis(50)) }
        assertTrue(!shows("Forgotten something? 🤔"))
    }

    /**
     * iOS reads no shake while anything is over the list (`isPresentingSomething`, ViewsListDetailView.swift:113-122):
     * Import Recipe, Scan Receipt and a template's Start List prompt among them.
     */
    @Test
    fun `no shake is read while Import Recipe, Scan Receipt or a template's prompt is over the list`() {
        openGroceries()
        val listening = { shadowOf(sensors).listeners.isNotEmpty() }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNode(hasText("Import Recipe…") and hasAnyAncestor(isPopup())).performClick()
        waitFor { shows("Its ingredients are read from the page, and you choose which go on Groceries.") }
        waitFor { !listening() }
        compose.onNodeWithText("Cancel").performClick()
        waitFor { !shows("Its ingredients are read from the page, and you choose which go on Groceries.") && listening() }

        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNode(hasText("Scan Receipt…") and hasAnyAncestor(isPopup())).performClick()
        waitFor { shows("Add Receipt") }
        waitFor { !listening() }
        compose.onNodeWithText("Cancel").performClick()
        waitFor { !shows("Add Receipt") && listening() }

        // A grocery template reads shakes too, until its Start List asks for a name.
        val template = ClearList(name = "Weekly basics", listType = ListType.GROCERY, isTemplate = true)
        runBlocking { store.insertList(template, listOf(ListItem(name = "Milk"))) }
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${template.id}"))) }
        waitFor { shows("Weekly basics") && listening() }
        // The banner's Start List (More doesn't repeat it).
        waitFor { compose.onAllNodesWithText("Start List").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Start List").performClick()
        // The prompt is titled Start List, as the banner's button reads: wait for its own words.
        waitFor { shows("Creates a new list with every item from Weekly basics, ready to tick off.") }
        waitFor { !listening() }
    }

    @Test
    fun `with Shake to Suggest off the phone's motion isn't read`() {
        runBlocking { settings.set(AppSetting.SHAKE_ENABLED, false) }
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries = runBlocking { lists.allLists() }.single().toDomain()
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries.id}"))) }
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(shadowOf(sensors).listeners.isEmpty())
    }
}
