package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AiDataExport
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAnalyticsStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomNutritionCacheStore
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.OffSearchResult
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset

/**
 * AI Shortcuts Pack's Share Data for AI (iOS `GetFullAnalyticsExportIntent` reading `AIExportService`'s blob) over the
 * app's database: the export made now, with the account's open lists and the receipts' parts, only with AI & Automation,
 * Read Lists and Read Spending & Analytics on; otherwise iOS's words for what's off.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AiShortcutsViewModelTest {
    private val now = Instant.parse("2026-10-30T12:00:00Z")
    private val settings = InMemoryAppSettings()
    private val viewModels = ViewModelStore()
    private lateinit var db: ClearlistDatabase

    @After
    fun tearDown() {
        viewModels.clear()
        if (::db.isInitialized) db.close()
        Dispatchers.resetMain()
    }

    private suspend fun TestScope.page(): AiShortcutsViewModel {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        db =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
        val lists = RoomListStore(db)
        lists.insertList(
            ClearList(name = "Groceries", listType = ListType.GROCERY, emoji = "🛒"),
            listOf(ListItem(name = "Milk", emoji = "🥛", quantity = 2.0), ListItem(name = "Eggs", isChecked = true)),
        )
        lists.insertList(ClearList(name = "Old trip", isArchived = true))
        val receipt =
            Receipt(
                storeName = "Tesco",
                receiptDate = Instant.parse("2026-10-28T09:30:00Z"),
                total = 12.8,
                items = listOf(ReceiptItem(name = "Milk", normalizedName = "milk", unitPrice = 1.45)),
            )
        db.receiptDao().save(receipt.toEntity(), receipt.itemEntities())
        val prefs =
            InMemoryPreferenceStore().apply {
                putString(
                    NutritionRepository.CACHE_VERSION_KEY,
                    "${NutritionRepository.CACHE_VERSION}",
                )
            }
        val nutrition = NutritionRepository({ OffSearchResult.Failed }, RoomNutritionCacheStore(db), prefs) { now }
        val export =
            AiDataExport(
                AiSettings(settings),
                settings,
                lists,
                RoomAnalyticsStore(db),
                nutrition,
                { ClearList.GUEST_SCOPE },
                { now },
                { AnalyticsCalendar(ZoneOffset.UTC, DayOfWeek.MONDAY) },
            )
        val factory = viewModelFactory { initializer { AiShortcutsViewModel(export) } }
        return ViewModelProvider.create(viewModels, factory)[AiShortcutsViewModel::class]
    }

    private fun TestScope.share(page: AiShortcutsViewModel) {
        page.shareData()
        repeat(20) { runCurrent() }
    }

    @Test
    fun `Share Data for AI makes the export now, the open lists and the receipts in it`() =
        runTest {
            settings.set(AppSetting.AI_ENABLED, true)
            val page = page()
            share(page)
            val json = Json.parseToJsonElement(page.state.value.sharing!!).jsonObject
            assertEquals(
                listOf("lists", "spending", "nutrition", "recentPurchases", "itemPriceHistories", "exportedAt"),
                json.keys.toList(),
            )
            val list =
                json
                    .getValue("lists")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals("Groceries", list.getValue("name").jsonPrimitive.content)
            assertEquals("2", list.getValue("totalItems").jsonPrimitive.content)
            assertEquals("1", list.getValue("checkedItems").jsonPrimitive.content)
            val spending = json.getValue("spending").jsonObject
            assertEquals(
                12.8,
                spending
                    .getValue("thisMonthTotal")
                    .jsonPrimitive.content
                    .toDouble(),
                0.0,
            )
            assertEquals("GBP", spending.getValue("currency").jsonPrimitive.content)
            assertEquals(
                "Tesco",
                json
                    .getValue("recentPurchases")
                    .jsonArray
                    .single()
                    .jsonObject
                    .getValue("store")
                    .jsonPrimitive.content,
            )
            assertTrue("milk" in json.getValue("itemPriceHistories").jsonObject)
            // Foundation's seconds since 2001.
            assertEquals(
                815_054_400.0,
                json
                    .getValue("exportedAt")
                    .jsonPrimitive.content
                    .toDouble(),
                0.0,
            )
            page.shared()
            assertNull(page.state.value.sharing)
        }

    @Test
    fun `with AI & Automation off it says so in iOS's words`() =
        runTest {
            val page = page()
            share(page)
            assertNull(page.state.value.sharing)
            assertEquals("AI & Automation is turned off. Enable it in Clearlist Settings → AI & Automation.", page.state.value.error)
            page.errorShown()
            assertNull(page.state.value.error)
        }

    @Test
    fun `without Read Lists or Read Spending, a full export is refused`() =
        runTest {
            settings.set(AppSetting.AI_ENABLED, true)
            settings.set(AppSetting.AI_READING_LISTS, false)
            val page = page()
            share(page)
            assertEquals("Full data export is turned off. Enable it in Clearlist Settings → AI & Automation.", page.state.value.error)
            settings.set(AppSetting.AI_READING_LISTS, true)
            settings.set(AppSetting.AI_READING_SPENDING, false)
            page.errorShown()
            share(page)
            assertEquals("Full data export is turned off. Enable it in Clearlist Settings → AI & Automation.", page.state.value.error)
            assertNull(page.state.value.sharing)
        }
}
