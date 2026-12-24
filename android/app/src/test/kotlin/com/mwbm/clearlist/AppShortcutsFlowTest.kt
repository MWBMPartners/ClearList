package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppIntent
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.AppShortcuts
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.shortcuts.LauncherShortcuts
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowShortcutManager
import org.robolectric.shadows.ShadowToast
import javax.inject.Inject

/**
 * Launcher shortcuts and App Actions on the app's Hilt graph (M13c; iOS's App Shortcuts and App Intents): a link
 * `clearlist://shortcut/…` opening the app runs its intent over Room as iOS's `perform()` does, the reply shows in an
 * alert (or a toast for Start Shopping, which opens the grocery list), AI & Automation refuses in iOS's words, a web
 * page can't run one, Export Analytics Data opens the share sheet, and the launcher's shortcuts follow AI & Automation.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class, shadows = [RecordingShortcutManager::class])
@RunWith(AndroidJUnit4::class)
class AppShortcutsFlowTest {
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

    @Inject lateinit var ai: AiSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var items: ListItemDao

    @Inject lateinit var launcher: LauncherShortcuts

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        RecordingShortcutManager.disabled.clear()
        hilt.inject()
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun homeLists(): List<ClearList> = runBlocking { lists.allLists().map { it.toDomain() } }

    /** The app at Home with its starter Groceries. */
    private fun launch(): ClearList {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor { homeLists().isNotEmpty() }
        return homeLists().single()
    }

    /** A link arriving as a launcher shortcut or Google Assistant sends it (no browser's mark), or as a web page's. */
    private fun open(
        link: String,
        fromBrowser: Boolean = false,
        confirm: Boolean = false,
    ) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link), context, MainActivity::class.java)
        if (fromBrowser) intent.addCategory(Intent.CATEGORY_BROWSABLE)
        scenario!!.onActivity { it.onNewIntent(intent) }
        compose.waitForIdle()
        if (confirm) {
            compose.waitUntil(5_000) { shows("Run shortcut") }
            compose.onNodeWithText("Run shortcut").performClick()
            compose.waitForIdle()
        }
    }

    private fun aiOn() = runBlocking { ai.set(AiSettings.MASTER, true) }

    private fun names(list: ClearList) = runBlocking { items.items("", list.id).map { it.name } }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `add to grocery list adds the items said to Groceries, and the reply shows under the intent's title`() {
        aiOn()
        val groceries = launch()
        open(AppIntent.ADD_TO_GROCERY_LIST.link(mapOf("itemNames" to "milk and eggs")), confirm = true)
        waitFor { names(groceries) == listOf("milk", "eggs") }
        // As a shared item arrives: the catalog's aisle.
        assertEquals(AisleCategory.DAIRY, runBlocking { items.items("", groceries.id) }.first().toDomain().category)
        waitFor { ShadowToast.getTextOfLatestToast() == "Added 2 items to 🛒 Groceries." }
        assertFalse(shows("OK"))
        // The launcher ranks the shortcut used.
        assertEquals(listOf("AddToGroceryList"), shadowOf(context.getSystemService(ShortcutManager::class.java)).reportedShortcutsUsed)
    }

    @Test
    fun `read grocery list says what's left, joined as the phone's language joins a list`() {
        aiOn()
        launch()
        open(AppIntent.ADD_TO_GROCERY_LIST.link(mapOf("itemNames" to "milk, eggs, bread")), confirm = true)
        waitFor { ShadowToast.getTextOfLatestToast() == "Added 3 items to 🛒 Groceries." }
        open(AppIntent.READ_GROCERY_LIST.link())
        waitFor { ShadowToast.getTextOfLatestToast() == "You have 3 items: milk, eggs, and bread." }
        assertFalse(shows("OK"))
    }

    @Test
    fun `check off item ticks the best match and says so`() {
        aiOn()
        val groceries = launch()
        open(AppIntent.ADD_TO_GROCERY_LIST.link(mapOf("itemNames" to "Oat milk")), confirm = true)
        waitFor { names(groceries) == listOf("Oat milk") }
        open(AppIntent.CHECK_OFF_ITEM.link(mapOf("itemName" to "oat")), confirm = true)
        waitFor { runBlocking { items.items("", groceries.id) }.single().isChecked }
        waitFor { ShadowToast.getTextOfLatestToast() == "Checked off  Oat milk." }
        assertFalse(shows("OK"))
    }

    @Test
    fun `create list and generate packing list make their lists`() {
        aiOn()
        launch()
        open(AppIntent.CREATE_LIST.link(mapOf("listName" to "Chores", "listType" to "To-do", "items" to "hoover and bins")), confirm = true)
        waitFor { homeLists().any { it.name == "Chores" } }
        val chores = homeLists().single { it.name == "Chores" }
        assertEquals(ListType.TODO, chores.listType)
        assertEquals("✅", chores.emoji)
        assertEquals(listOf("hoover", "bins"), names(chores))
        waitFor { ShadowToast.getTextOfLatestToast() == "Creating Chores with 2 items. Open ClearList to see it." }
        open(AppIntent.GENERATE_PACKING_LIST.link(mapOf("destination" to "Lisbon", "days" to "3", "tripType" to "Beach")), confirm = true)
        waitFor { homeLists().any { it.name == "Trip to Lisbon" } }
        val trip = homeLists().single { it.name == "Trip to Lisbon" }
        assertEquals(ListType.PACKING, trip.listType)
        assertTrue(names(trip).isNotEmpty())
        waitFor { ShadowToast.getTextOfLatestToast() == "Generating a 3-day packing list for Lisbon. Open ClearList to see it." }
        assertFalse(shows("OK"))
    }

    /** Home lists [name] (once its list opens, Home is under it). */
    private fun homeShows(name: String) = compose.onAllNodesWithTag("list-$name").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `start shopping opens the grocery list with a toast, with AI and Automation off`() {
        launch()
        waitFor { homeShows("Groceries") }
        open(AppIntent.START_SHOPPING.link())
        // Home opened it and cleared the request.
        waitFor { settings[AppSetting.OPEN_LIST_ID].isEmpty() && !homeShows("Groceries") }
        waitFor { ShadowToast.getTextOfLatestToast() == "Opening 🛒 Groceries. Tap Start Shopping to begin!" }
        // No alert to dismiss: the list is the answer.
        assertFalse(shows("OK"))
    }

    @Test
    fun `with AI and Automation off an intent is refused in iOS's words and changes nothing`() {
        val groceries = launch()
        open(AppIntent.ADD_TO_GROCERY_LIST.link(mapOf("itemNames" to "milk")))
        compose.waitUntil(5_000) { shows("Run shortcut") }
        assertTrue(names(groceries).isEmpty())
        assertFalse(shows("AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation."))
        compose.onNodeWithText("Run shortcut").performClick()
        waitFor {
            ShadowToast.getTextOfLatestToast() ==
                "AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation."
        }
        assertTrue(names(groceries).isEmpty())
        assertFalse(shows("OK"))
        aiOn()
        runBlocking { ai.set(AppSetting.AI_READING_LISTS, false) }
        open(AppIntent.READ_LIST.link(mapOf("listName" to "Groceries")))
        waitFor {
            ShadowToast.getTextOfLatestToast() ==
                "Reading lists is turned off. Enable it in ClearList Settings → AI & Automation."
        }
    }

    @Test
    fun `a web page's shortcut link runs nothing`() {
        aiOn()
        val groceries = launch()
        waitFor { homeShows("Groceries") }
        open(AppIntent.ADD_TO_GROCERY_LIST.link(mapOf("itemNames" to "milk")), fromBrowser = true)
        open(AppIntent.START_SHOPPING.link(), fromBrowser = true)
        compose.waitForIdle()
        assertTrue(homeShows("Groceries"))
        // An ordinary link from a page still opens its list.
        open("clearlist://list?id=${groceries.id}", fromBrowser = true)
        waitFor { !homeShows("Groceries") }
        assertTrue(names(groceries).isEmpty())
        assertNull(ShadowToast.getTextOfLatestToast())
        assertFalse(shows("Added milk to 🛒 Groceries."))
        assertTrue(shadowOf(context.getSystemService(ShortcutManager::class.java)).reportedShortcutsUsed.isEmpty())
    }

    @Test
    fun `export analytics data hands the AI export to the share sheet`() {
        aiOn()
        launch()
        open(AppIntent.GET_FULL_ANALYTICS_EXPORT.link())
        compose.waitUntil(5_000) { shows("Export your analytics data") }
        compose.onNodeWithText("Export").performClick()
        compose.waitForIdle()
        var chooser: Intent? = null
        waitFor {
            scenario!!.onActivity { chooser = chooser ?: shadowOf(it).nextStartedActivity }
            chooser != null
        }
        val shown = checkNotNull(chooser)
        assertEquals(Intent.ACTION_CHOOSER, shown.action)
        @Suppress("DEPRECATION")
        val send = checkNotNull(shown.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals("text/plain", send.type)
        val json = send.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue(json, json.contains("\"lists\"") && json.contains("\"Groceries\"") && json.contains("\"exportedAt\""))
        assertFalse(shows("Export Analytics Data"))
    }

    @Test
    fun `cancelling an analytics export opens no share sheet`() {
        aiOn()
        launch()
        open(AppIntent.GET_FULL_ANALYTICS_EXPORT.link())
        compose.waitUntil(5_000) { shows("Export") }
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        scenario!!.onActivity { assertNull(shadowOf(it).nextStartedActivity) }
    }

    // The launcher

    private val shortcuts get() = context.getSystemService(ShortcutManager::class.java)

    private fun publishNow() = launcher.publish(runBlocking { AppShortcuts.refusals(ai).first() })

    private fun dynamic(): List<ShortcutInfo> = shortcuts.dynamicShortcuts.sortedBy { it.rank }

    /** The shortcuts AI & Automation decides: all but "Show today", which is everyone's and first. */
    private fun automated(): List<ShortcutInfo> {
        assertEquals(LauncherShortcuts.TODAY_ID, dynamic().first().id)
        return dynamic().drop(1)
    }

    @Test
    fun `the launcher's shortcuts follow AI and Automation, each with iOS's labels, opening its intent`() {
        publishNow()
        assertTrue(automated().isEmpty())
        aiOn()
        publishNow()
        assertEquals(listOf("ReadGroceryList", "GroceryCount", "GrocerySpending"), automated().map { it.id })
        assertEquals(listOf("Read Grocery List", "Grocery Count", "Grocery Spending"), automated().map { it.shortLabel.toString() })
        assertEquals(listOf("Read Grocery List", "Grocery List Count", "Grocery Spending"), automated().map { it.longLabel.toString() })
        val read = automated().first().intent!!
        assertEquals(Intent.ACTION_VIEW, read.action)
        assertEquals("clearlist://shortcut/ReadGroceryList", read.dataString)
        assertEquals(MainActivity::class.java.name, read.component?.className)
        // Reading lists off: its two go.
        runBlocking { ai.set(AppSetting.AI_READING_LISTS, false) }
        publishNow()
        assertEquals(listOf("GrocerySpending"), automated().map { it.id })
        runBlocking { ai.set(AppSetting.AI_READING_LISTS, true) }
        publishNow()
        assertEquals(listOf("ReadGroceryList", "GroceryCount", "GrocerySpending"), automated().map { it.id })
        // AI & Automation off: all go.
        runBlocking { ai.set(AiSettings.MASTER, false) }
        publishNow()
        assertTrue(automated().isEmpty())
    }

    @Test
    fun `a shortcut pinned to the home screen is greyed out while it may not run, saying why in iOS's words`() {
        aiOn()
        publishNow()
        shadowOf(shortcuts).setIsRequestPinShortcutSupported(true)
        shortcuts.requestPinShortcut(dynamic().first { it.id == "GrocerySpending" }, null)
        runBlocking { ai.set(AppSetting.AI_READING_SPENDING, false) }
        publishNow()
        assertTrue(shortcuts.pinnedShortcuts.any { it.id == "GrocerySpending" })
        assertEquals(
            mapOf("GrocerySpending" to "Reading spending data is turned off. Enable it in ClearList Settings → AI & Automation."),
            RecordingShortcutManager.disabled,
        )
        runBlocking { ai.set(AiSettings.MASTER, false) }
        publishNow()
        val off = "AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation."
        assertEquals(mapOf("ReadGroceryList" to off, "GroceryCount" to off, "GrocerySpending" to off), RecordingShortcutManager.disabled)
        // Allowed again: the pinned copy works again.
        aiOn()
        runBlocking { ai.set(AppSetting.AI_READING_SPENDING, true) }
        publishNow()
        assertTrue(RecordingShortcutManager.disabled.isEmpty())
    }

    @Test
    fun `each launcher shortcut's labels are its intent's from iOS`() {
        for ((intent, look) in LauncherShortcuts.LOOKS) {
            assertEquals(intent.shortTitle, context.getString(look.shortLabel))
            assertEquals(intent.title, context.getString(look.longLabel))
        }
        assertEquals((AppShortcuts.STATIC + AppShortcuts.DYNAMIC).toSet(), LauncherShortcuts.LOOKS.keys)
    }
}

/**
 * Robolectric's ShortcutManager, remembering which shortcuts are off and the message each shows: Robolectric keeps a
 * pinned shortcut's ShortcutInfo as it was, where Android marks it disabled with the message.
 */
@Implements(ShortcutManager::class)
class RecordingShortcutManager : ShadowShortcutManager() {
    @Implementation
    override fun disableShortcuts(
        shortcutIds: List<String>,
        disabledMessage: CharSequence,
    ) {
        shortcutIds.forEach { disabled[it] = disabledMessage.toString() }
        super.disableShortcuts(shortcutIds, disabledMessage)
    }

    @Implementation
    override fun enableShortcuts(shortcutIds: List<String>) {
        shortcutIds.forEach(disabled::remove)
        super.enableShortcuts(shortcutIds)
    }

    companion object {
        val disabled: MutableMap<String, String> = mutableMapOf()
    }
}
