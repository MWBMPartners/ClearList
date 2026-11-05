package com.mwbm.clearlist

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.WidgetLists
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.widget.ClearlistWidget
import com.mwbm.clearlist.widget.ClearlistWidgetReceiver
import com.mwbm.clearlist.widget.SelectListActivity
import com.mwbm.clearlist.widget.ToggleItemAction
import com.mwbm.clearlist.widget.WidgetEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * The home-screen widget on the app's Hilt graph (M13a; iOS's ClearlistWidget): a widget placed on the launcher
 * composes the app's lists from Room, a large widget's row ticks its item through the app's graph (as the shopping
 * notification's rows do), and Select List saves the list a widget shows.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class WidgetFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Inject lateinit var store: ListStore

    @Inject lateinit var widgetLists: WidgetLists

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val now = Instant.now()
    private val groceries =
        ClearList(
            id = UUID.randomUUID(),
            name = "Groceries",
            emoji = "🛒",
            listType = ListType.GROCERY,
            isPinned = true,
            createdAt = now,
            updatedAt = now,
        )
    private val party = ClearList(id = UUID.randomUUID(), name = "Party", emoji = "🎉", createdAt = now, updatedAt = now.minusSeconds(60))
    private val milk = ListItem(name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = now)
    private val bread = ListItem(name = "Sourdough", category = AisleCategory.BAKERY, sortOrder = 1, createdAt = now)

    @Before
    fun setUp() {
        hilt.inject()
        // Glance runs a widget's session as work, on the main thread (its `SessionWorker` brings its own dispatcher),
        // so WorkManager's executor is never used here: a synchronous one, with no thread to outlive the test.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        runBlocking {
            store.insertList(groceries, listOf(milk, bread))
            store.insertList(party)
        }
    }

    /**
     * Ends the widget sessions this test started. Glance keeps a session's work running for up to 45 seconds after
     * it starts, and the next test makes a WorkManager of its own, so nothing would ever stop the old one's session.
     */
    @After
    fun tearDown() {
        val work = WorkManager.getInstance(context)
        work.cancelAllWork().result.get(10, TimeUnit.SECONDS)
        // A cancelled session finishes on the main thread.
        shadowOf(Looper.getMainLooper()).idle()
        val left =
            work
                .getWorkInfos(WorkQuery.fromStates(WorkInfo.State.entries))
                .get(10, TimeUnit.SECONDS)
                .filterNot { it.state.isFinished }
        assertEquals("work left running", emptyList<WorkInfo>(), left)
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    private fun waitFor(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun View.texts(): List<String> =
        when (this) {
            is TextView -> listOf(text.toString())
            is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).texts() }
            else -> emptyList()
        }

    /**
     * A widget placed on the launcher, as Android binds one (Robolectric's `createWidget` calls the receiver's
     * `onUpdate` outside a broadcast, which Glance's receiver can't take).
     */
    private fun place(): Int {
        val provider = ComponentName(context, ClearlistWidgetReceiver::class.java)
        val info = AppWidgetProviderInfo().apply { this.provider = provider }
        val widgetId = 7
        shadowOf(AppWidgetManager.getInstance(context)).apply {
            addInstalledProvider(info)
            addBoundWidget(widgetId, info)
        }
        return widgetId
    }

    @Test
    fun `the graph gives the widget the account's lists, its rows' tick and the clock`() {
        val graph = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java)
        val data = runBlocking { graph.widgetLists().data.first() }
        assertEquals(listOf("Groceries", "Party"), data.lists.map { it.name })
        assertEquals(listOf("Milk", "Sourdough"), data.lists[0].items.map { it.name })
        assertTrue(data.lists.all { it.allowsChanges })
    }

    /** What the widget draws at the large size now, as the launcher would show it. */
    private fun drawn(glanceId: GlanceId): List<String> {
        val views = runBlocking { ClearlistWidget().compose(context, glanceId, size = DpSize(364.dp, 382.dp)) }
        return views.apply(context, FrameLayout(context)).texts()
    }

    @Test
    fun `a placed widget shows the primary list from Room, and a row's tap ticks its item`() {
        val glanceId = GlanceAppWidgetManager(context).getGlanceIdBy(place())
        drawn(glanceId).let {
            assertTrue(it.toString(), it.containsAll(listOf("Groceries", "0 / 2", "Milk", "Sourdough")))
        }

        val data = runBlocking { widgetLists.data.first() }
        val row =
            data.lists
                .first { it.name == "Groceries" }
                .items
                .first { it.name == "Milk" }
        // Glance runs the tap off the main thread, which the sync engine's work returns to (pumped while waiting).
        val tap =
            CoroutineScope(Dispatchers.Default).async {
                ToggleItemAction().onAction(
                    context,
                    glanceId,
                    actionParametersOf(
                        ToggleItemAction.LIST_ID to groceries.id.toString(),
                        ToggleItemAction.ITEM_ID to row.id,
                        ToggleItemAction.IS_CHECKED to false,
                        ToggleItemAction.ACCOUNT_SCOPE to checkNotNull(data.lists[0].accountScope),
                    ),
                )
            }
        waitFor("the tap handled") { tap.isCompleted }
        runBlocking { tap.await() }
        waitFor("Milk ticked") { runBlocking { store.items(groceries.key) }.first { it.name == "Milk" }.isChecked }
        drawn(glanceId).let {
            assertTrue(it.toString(), it.containsAll(listOf("1 / 2", "Sourdough")))
            assertFalse(it.toString(), "Milk" in it)
        }
    }

    @Test
    fun `select list saves the list a widget shows, and leaving without a choice places nothing`() {
        val widgetId = place()
        val glanceId = GlanceAppWidgetManager(context).getGlanceIdBy(widgetId)
        val intent =
            Intent(context, SelectListActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        ActivityScenario.launchActivityForResult<SelectListActivity>(intent).use { scenario ->
            compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("🎉 Party").fetchSemanticsNode() }.isSuccess }
            compose.onNodeWithText("Select List").fetchSemanticsNode()
            compose.onNodeWithText("Choose which list to display in the widget.").fetchSemanticsNode()
            // The primary list is ticked until another is chosen.
            compose.onNodeWithTag("widget-list-${party.id}").performClick()
            waitFor("the choice saved") { chosen(glanceId) != null }
            assertEquals(party.id.toString(), chosen(glanceId))
            waitFor("Select List closing") { closing(scenario) }
            assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
            assertEquals(widgetId, scenario.result.resultData.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
        }
        // The widget now draws the chosen list.
        assertTrue(drawn(glanceId).contains("Party"))

        // Opened again and left without a choice: cancelled, and the widget keeps its list.
        ActivityScenario.launchActivityForResult<SelectListActivity>(intent).use { scenario ->
            scenario.onActivity { it.finish() }
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
        assertEquals(party.id.toString(), chosen(glanceId))
    }

    /** Whether the Activity has finished (gone already, or finishing). */
    private fun closing(scenario: ActivityScenario<SelectListActivity>): Boolean {
        if (scenario.state == Lifecycle.State.DESTROYED) return true
        var finishing = false
        scenario.onActivity { finishing = it.isFinishing }
        return finishing
    }

    private fun chosen(glanceId: GlanceId): String? =
        runBlocking { getAppWidgetState<Preferences>(context, PreferencesGlanceStateDefinition, glanceId) }[ClearlistWidget.LIST_ID]
}
