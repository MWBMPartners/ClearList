package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * The list screen's view model over the real Room store, repository and sync engine (against the engine's scripted
 * server and a fake realtime socket): what it shows and in what order, sorting, the Collected group, budget, viewer
 * rules, the writes (tick with purchase history, reorder, Clear Collected, budget, add) and the realtime channel
 * held while the screen shows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailViewModelTest : ViewModelTestBase() {
    @Test
    fun `aisles follow the store's learned route, then the default order, with collected items apart`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk, bread, apples, eggs))
                    aisleMemoryDao().upsertLayout(LearnedStoreLayout("groceries", listOf("dairy", "produce"), 0.9, 4, t0).toEntity(id(90)))
                }
            val state = screen.vm.state.value
            assertTrue(state.loaded)
            assertFalse(state.isGone)
            assertEquals(
                listOf(AisleCategory.DAIRY, AisleCategory.PRODUCE, AisleCategory.BAKERY),
                screen.content.sections.map { it.category },
            )
            assertEquals(listOf(listOf("Milk"), listOf("Apples"), listOf("Sourdough")), screen.names())
            assertEquals(listOf("Eggs"), screen.content.collected.map { it.name })
            assertFalse(state.isCollectedExpanded)
            screen.vm.setCollectedExpanded(true)
            runCurrent()
            assertTrue(screen.vm.state.value.isCollectedExpanded)
        }

    @Test
    fun `sorting by name or date added, and edit mode only in category order`() =
        runTest {
            val late =
                ListItem(id = id(20), name = "aubergine", category = AisleCategory.PRODUCE, sortOrder = 0, createdAt = t0.plusSeconds(60))
            val early = ListItem(id = id(21), name = "Zucchini", category = AisleCategory.PRODUCE, sortOrder = 1, createdAt = t0)
            val screen = screen { it.insertList(groceries, listOf(late, early)) }
            assertEquals(listOf(listOf("aubergine", "Zucchini")), screen.names())

            screen.vm.setSortOrder(ItemSortOrder.ADDED)
            runCurrent()
            assertEquals(listOf(listOf("Zucchini", "aubergine")), screen.names())
            assertFalse(screen.content.offersReorder)
            screen.vm.setReordering(true)
            runCurrent()
            assertFalse(screen.vm.state.value.isReordering)

            screen.vm.setSortOrder(ItemSortOrder.CATEGORY)
            screen.vm.setReordering(true)
            runCurrent()
            assertTrue(screen.vm.state.value.isReordering)
            // Leaving category order ends edit mode.
            screen.vm.setSortOrder(ItemSortOrder.NAME)
            runCurrent()
            assertFalse(screen.vm.state.value.isReordering)
            assertEquals(listOf(listOf("aubergine", "Zucchini")), screen.names())
        }

    @Test
    fun `ticking writes through the repository and records the purchase, unticking takes it back`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.toggle(milk.id)
            runCurrent()
            assertEquals(listOf("Milk"), screen.content.collected.map { it.name })
            assertTrue(
                screen.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
            val record =
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .single()
            assertEquals("milk", record.itemName)
            assertEquals("Groceries", record.listName)
            assertEquals(now, record.purchasedAt)

            screen.vm.toggle(milk.id)
            runCurrent()
            assertFalse(
                screen.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
            assertTrue(
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `templates and lists that aren't for groceries record no purchases`() =
        runTest {
            val template = groceries.copy(isTemplate = true)
            val todo = groceries.copy(id = id(3), listType = ListType.TODO)
            val screen =
                screen(template) {
                    it.insertList(template, listOf(milk))
                    it.insertList(todo, listOf(bread))
                }
            screen.vm.toggle(milk.id)
            runCurrent()
            assertTrue(
                screen.store
                    .items(template.key)
                    .single()
                    .isChecked,
            )
            assertTrue(
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `a tick on a shared list goes to the server with who ticked it`() =
        runTest {
            val screen = screen(shared) { it.insertList(shared, listOf(milk)) }
            backend.calls.clear()
            screen.vm.toggle(milk.id)
            runCurrent()
            val (patched, fields) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("is_checked", "checked_by", "checked_at"), fields.keys)
            assertEquals("Sam", (fields["checked_by"] as JsonPrimitive).content)
        }

    @Test
    fun `a reorder within an aisle writes the new order the person saw`() =
        runTest {
            val oats = ListItem(id = id(30), name = "Oats", sortOrder = 0, createdAt = t0)
            val rice = ListItem(id = id(31), name = "Rice", sortOrder = 1, createdAt = t0)
            val tea = ListItem(id = id(32), name = "Tea", sortOrder = 2, createdAt = t0)
            val screen = screen { it.insertList(groceries, listOf(oats, rice, tea)) }
            screen.vm.setReordering(true)
            // Tea dragged to the top (iOS onMove from [2] to 0).
            screen.vm.reorder(AisleCategory.OTHER, listOf(oats.id, rice.id, tea.id), 2, 0)
            runCurrent()
            assertEquals(listOf(listOf("Tea", "Oats", "Rice")), screen.names())
            assertEquals(
                listOf(0, 1, 2),
                screen.store
                    .items(groceries.key)
                    .sortedBy { it.sortOrder }
                    .map { it.sortOrder },
            )

            // Not in another order: by name, a drag changes nothing.
            screen.vm.setSortOrder(ItemSortOrder.NAME)
            screen.vm.reorder(AisleCategory.OTHER, listOf(oats.id, rice.id, tea.id), 0, 3)
            runCurrent()
            screen.vm.setSortOrder(ItemSortOrder.CATEGORY)
            runCurrent()
            assertEquals(listOf(listOf("Tea", "Oats", "Rice")), screen.names())
        }

    @Test
    fun `Clear Collected removes the ticked items and closes the group`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, eggs)) }
            screen.vm.setCollectedExpanded(true)
            assertTrue(screen.content.offersClearCollected)
            screen.vm.clearCollected()
            runCurrent()
            assertEquals(listOf("Milk"), screen.store.items(groceries.key).map { it.name })
            assertTrue(screen.content.collected.isEmpty())
            assertFalse(screen.vm.state.value.isCollectedExpanded)
        }

    @Test
    fun `the budget is set from what was typed, removed, and the banner follows`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk.copy(estimatedPrice = 3.0))) }
            assertNull(screen.content.budgetBanner?.budget)
            screen.vm.saveBudget("80,50", Locale.GERMANY)
            runCurrent()
            assertEquals(80.5, screen.store.list(groceries.key)?.budget)
            assertEquals(80.5, screen.content.budgetBanner?.budget)

            screen.vm.saveBudget("0")
            runCurrent()
            assertNull(screen.store.list(groceries.key)?.budget)
            screen.vm.saveBudget("12.00")
            runCurrent()
            screen.vm.removeBudget()
            runCurrent()
            assertNull(screen.store.list(groceries.key)?.budget)
            // The banner stays for the priced item: "Tap to set a budget".
            assertEquals(3.0, screen.content.budgetBanner?.spent)
            assertEquals("GBP", screen.vm.state.value.currencyCode)
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            runCurrent()
            assertEquals("EUR", screen.vm.state.value.currencyCode)
        }

    @Test
    fun `a view-only copy shows its items and takes no tick, reorder, clear, budget or add`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val screen = screen(viewer) { it.insertList(viewer, listOf(milk, eggs)) }
            assertTrue(screen.content.isReadOnly)
            assertEquals(listOf(listOf("Milk")), screen.names())

            screen.vm.toggle(milk.id)
            screen.vm.clearCollected()
            screen.vm.saveBudget("50")
            screen.vm.reorder(AisleCategory.DAIRY, listOf(milk.id), 0, 1)
            assertFalse(screen.vm.addItem("Bread"))
            screen.vm.setReordering(true)
            runCurrent()
            assertFalse(screen.vm.state.value.isReordering)
            val stored = screen.store.items(viewer.key)
            assertEquals(listOf(false, true), stored.sortedBy { it.sortOrder }.map { it.isChecked })
            assertNull(screen.store.list(viewer.key)?.budget)
            assertTrue(backend.patches.isEmpty() && backend.upserted.isEmpty())
            assertTrue(
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `adding uses the remembered emoji, the catalog's aisle and the remembered amount, and says what it added`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk))
                    customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id = id(40), itemName = "bananas", emoji = "🍌"))
                    for (day in 0L..2L) {
                        purchaseHistoryDao().upsert(
                            PurchaseRecord.create("Bananas", 6.0, "each", t0.minusSeconds(day * 86_400), listName = "Groceries").toEntity(),
                        )
                    }
                }
            assertFalse(screen.vm.addItem("   "))
            screen.vm.addedItems.test {
                assertTrue(screen.vm.addItem(" Bananas "))
                runCurrent()
                val added = screen.store.items(groceries.key).single { it.name == "Bananas" }
                assertEquals(added.id, awaitItem())
                assertEquals("🍌", added.emoji)
                assertEquals(AisleCategory.PRODUCE, added.category)
                assertEquals(6.0, added.quantity, 0.0)
                assertEquals(1, added.sortOrder)
                assertEquals(now, added.createdAt)
            }
            assertEquals("🍌", screen.vm.state.value.rememberedEmoji["bananas"])

            // Smart Quantity Suggestions off: one, each.
            settings.set(AppSetting.SMART_SUGGESTIONS, false)
            screen.vm.addItem("Bananas")
            runCurrent()
            assertEquals(
                listOf(6.0, 1.0),
                screen.store
                    .items(groceries.key)
                    .filter {
                        it.name == "Bananas"
                    }.sortedBy { it.sortOrder }
                    .map { it.quantity },
            )
        }

    @Test
    fun `a shared list holds its channel while the screen shows, with its members in the header`() =
        runTest {
            backend.members =
                listOf(
                    ListShareMember("row-me", shared.id.toString(), account, "editor", "Sam"),
                    ListShareMember("row-jo", shared.id.toString(), "user-b", "owner", "Jo"),
                )
            // The server still has the list (a missing row would read as access lost).
            backend.remoteLists[shared.id] =
                RemoteList(
                    id = shared.id.toString(),
                    userId = "user-b",
                    name = "Party",
                    emoji = shared.emoji,
                    listType = "grocery",
                    accentColorHex = shared.accentColorHex,
                    updatedAt = "2026-10-28T09:00:00Z",
                )
            val screen = screen(shared) { it.insertList(shared, listOf(milk)) }
            val topic = CoopChannel.topic(shared.id)
            assertTrue(joins(topic).isEmpty())

            screen.vm.shown()
            runCurrent()
            assertEquals("phx_join", joins(topic).first())
            assertEquals(listOf("Jo"), screen.content.otherNames)

            screen.vm.hidden()
            runCurrent()
            assertEquals("phx_leave", joins(topic).last())
            // Showing it again opens it once more, and only once.
            screen.vm.shown()
            screen.vm.shown()
            runCurrent()
            assertEquals(2, joins(topic).count { it == "phx_join" })
            screen.vm.hidden()
            runCurrent()
        }

    @Test
    fun `a list deleted elsewhere closes the screen, and an id that isn't here is gone at once`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            assertFalse(screen.vm.state.value.isGone)
            screen.store.edit(groceries.key) { deleteList() }
            runCurrent()
            assertTrue(screen.vm.state.value.isGone)
            assertNull(screen.vm.state.value.content)

            val missing = screen(groceries.copy(id = id(99)))
            assertTrue(missing.vm.state.value.loaded)
            assertTrue(missing.vm.state.value.isGone)
            advanceTimeBy(1)
        }
}
