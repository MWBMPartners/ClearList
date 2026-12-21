package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AiExport
import com.mwbm.clearlist.core.featureslogic.TravelImport
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.network.DeepLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A shortcut link run as iOS's Siri runs an intent (the reply in an alert, or for a moment when the intent opened a
 * list; a refusal in iOS's words; the AI export to the share sheet), and the launcher's shortcuts following AI &
 * Automation as iOS's intents do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppShortcutsTest {
    private val settings = InMemoryAppSettings()
    private val ai = AiSettings(settings)
    private val groceries =
        WidgetListSnapshot(
            id = "G",
            name = "Groceries",
            emoji = "🛒",
            accentColorHex = "#34C759",
            isPinned = true,
            items = listOf(WidgetItemSnapshot("1", "Milk", "🥛", 1.0, "each", isChecked = false)),
            accountScope = "alice",
            isReadOnly = false,
        )

    private val data =
        object : IntentData {
            override suspend fun lists() = WidgetData(listOf(groceries), "G")

            override suspend fun spendingSummary(): AiExport.SpendingSummary? = null

            override suspend fun receiptSections(): AiExport.ReceiptSections? = null

            override suspend fun aiExport() = """{"exportedAt":0}"""
        }

    private val opened = mutableListOf<String>()
    private val api =
        object : ClearlistLocalApi {
            override suspend fun addItems(
                list: WidgetListSnapshot,
                names: List<String>,
                recipeSource: String?,
            ) = Unit

            override suspend fun createList(
                name: String,
                type: String,
                items: List<String>,
            ) = Unit

            override suspend fun checkOff(
                names: List<String>,
                list: WidgetListSnapshot,
            ): List<WidgetItemSnapshot?> = names.map { null }

            override suspend fun generatePackingList(trip: TravelImport) = Unit

            override suspend fun openList(id: String) {
                opened += id
            }
        }

    private val runner = ShortcutRunner(ClearlistIntents(ai, data, api, { "GBP" }))

    @Test
    fun `a shortcut's reply shows under its intent's title until it's read`() =
        runTest {
            ai.set(AiSettings.MASTER, true)
            runner.run(DeepLink.Shortcut("ReadGroceryList", emptyMap()))
            assertEquals(ShortcutReply("Read Grocery List", "You have 1 item: Milk.", isBrief = true), runner.reply.value)
            runner.replyShown()
            assertNull(runner.reply.value)
        }

    @Test
    fun `start shopping's reply is brief, as the list it opens is the answer`() =
        runTest {
            runner.run(DeepLink.Shortcut("StartShopping", emptyMap()))
            assertEquals(
                ShortcutReply("Start Shopping", "Opening 🛒 Groceries. Tap Start Shopping to begin!", isBrief = true),
                runner.reply.value,
            )
            assertEquals(listOf("G"), opened)
        }

    @Test
    fun `a refusal shows in iOS's words, under the intent's title`() =
        runTest {
            runner.run(DeepLink.Shortcut("GrocerySpending", emptyMap()))
            assertEquals(
                ShortcutReply(
                    "Grocery Spending",
                    "AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation.",
                    isBrief = true,
                ),
                runner.reply.value,
            )
            ai.set(AiSettings.MASTER, true)
            ai.set(AppSetting.AI_ADDING_ITEMS, false)
            runner.run(DeepLink.Shortcut("AddToGroceryList", mapOf("itemNames" to "milk")))
            assertEquals(
                ShortcutReply(
                    "Add to Grocery List",
                    "Adding items is turned off. Enable it in ClearList Settings → AI & Automation.",
                    isBrief = true,
                ),
                runner.reply.value,
            )
            // An intent's own refusal too.
            ai.set(AppSetting.AI_ADDING_ITEMS, true)
            runner.run(DeepLink.Shortcut("AddToGroceryList", mapOf("itemNames" to ";")))
            assertEquals(ShortcutReply("Add to Grocery List", "No item names were provided.", isBrief = true), runner.reply.value)
        }

    @Test
    fun `the AI export goes to the share sheet, not an alert`() =
        runTest {
            ai.set(AiSettings.MASTER, true)
            runner.run(DeepLink.Shortcut("GetFullAnalyticsExport", emptyMap()))
            assertEquals("""{"exportedAt":0}""", runner.export.value)
            assertNull(runner.reply.value)
            runner.exportShared()
            assertNull(runner.export.value)
        }

    @Test
    fun `a link naming no intent, or missing what its intent needs, does nothing`() =
        runTest {
            ai.set(AiSettings.MASTER, true)
            runner.run(DeepLink.Shortcut("ToggleItem", emptyMap()))
            runner.run(DeepLink.Shortcut("CheckOffItem", emptyMap()))
            runner.run(DeepLink.Shortcut("Settings", emptyMap()))
            assertNull(runner.reply.value)
            assertNull(runner.export.value)
        }

    @Test
    fun `the launcher has Start Shopping always and iOS's other wordless App Shortcuts`() {
        assertEquals(listOf(AppIntent.START_SHOPPING), AppShortcuts.STATIC)
        assertEquals(listOf(AppIntent.READ_GROCERY_LIST, AppIntent.GROCERY_COUNT, AppIntent.GROCERY_SPENDING), AppShortcuts.DYNAMIC)
        // Each needs nothing said, and has an App Shortcut title on iOS.
        assertTrue((AppShortcuts.STATIC + AppShortcuts.DYNAMIC).all { it.required.isEmpty() && it.shortTitle != null })
        assertTrue(AppShortcuts.STATIC.all { it.permissions.isEmpty() })
    }

    @Test
    fun `the launcher's shortcuts follow AI and Automation, each saying why it's off`() =
        runTest {
            val seen = mutableListOf<Map<AppIntent, String?>>()
            backgroundScope.launch { AppShortcuts.refusals(ai).toList(seen) }
            runCurrent()
            val off = "AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation."
            assertEquals(AppShortcuts.DYNAMIC.associateWith { off }, seen.last())
            ai.set(AiSettings.MASTER, true)
            runCurrent()
            assertEquals(AppShortcuts.DYNAMIC.associateWith { null }, seen.last())
            ai.set(AppSetting.AI_READING_LISTS, false)
            runCurrent()
            val reading = "Reading lists is turned off. Enable it in ClearList Settings → AI & Automation."
            assertEquals(
                mapOf(AppIntent.READ_GROCERY_LIST to reading, AppIntent.GROCERY_COUNT to reading, AppIntent.GROCERY_SPENDING to null),
                seen.last(),
            )
            // A switch the shortcuts don't read changes nothing.
            val count = seen.size
            ai.set(AppSetting.AI_CHECKING_OFF, false)
            runCurrent()
            assertEquals(count, seen.size)
        }

    @Test
    fun `without settings to read, every shortcut is off`() =
        runTest {
            val none = AiSettings(null)
            assertTrue(
                AppShortcuts
                    .refusals(none)
                    .first()
                    .values
                    .all { it == AiPermissionException.AiDisabled().message },
            )
            assertEquals(null, none.refusalFlow(emptyList(), "Nothing").first())
        }
}
