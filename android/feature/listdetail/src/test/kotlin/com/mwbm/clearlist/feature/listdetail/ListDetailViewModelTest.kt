package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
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
    fun `the open list's budget bar counts a linked row at its item's price`() =
        runTest {
            val main = ListItem(id = id(90), name = "Cake", estimatedPrice = 6.0, createdAt = now)
            val screen =
                screen(groceries.copy(budget = 20.0)) {
                    it.insertList(groceries.copy(budget = 20.0), listOf(milk.copy(estimatedPrice = 4.0, sameItemId = null)))
                    it.insertList(ClearList(id = id(91), name = "Party", createdAt = now), listOf(main))
                    it.edit(groceries.key) { _ -> saveItem(ListItem(id = id(92), name = "Cake", sameItemId = main.id, createdAt = now)) }
                }
            assertEquals(10.0, screen.content.stats.estimatedTotal!!, 0.0)
            assertEquals(0.5, screen.content.stats.budgetUsageRatio!!, 0.0)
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

    /**
     * A long aisle's drop after the drag scrolled the list (M12r): its first row taken to the end, iOS onMove from 0
     * to 30, is written last, and the rest keep their order.
     */
    @Test
    fun `a long aisle's first row dropped after the last is written last`() =
        runTest {
            val rows = (1..30).map { ListItem(id = id(100 + it), name = "Item $it", sortOrder = it - 1, createdAt = t0) }
            val screen = screen { it.insertList(groceries, rows) }
            screen.vm.setReordering(true)
            screen.vm.reorder(AisleCategory.OTHER, rows.map { it.id }, 0, 30)
            runCurrent()
            val expected = rows.drop(1).map { it.name } + "Item 1"
            assertEquals(listOf(expected), screen.names())
            assertEquals(
                expected,
                screen.store
                    .items(groceries.key)
                    .sortedBy { it.sortOrder }
                    .map { it.name },
            )
            assertEquals(
                (0 until 30).toList(),
                screen.store
                    .items(groceries.key)
                    .map { it.sortOrder }
                    .sorted(),
            )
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
    fun `Rename in More renames the list, trimmed, and a blank name or a view-only copy changes nothing`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.renameList("  Weekly shop ")
            runCurrent()
            assertEquals("Weekly shop", screen.store.list(groceries.key)?.name)
            assertEquals("Weekly shop", screen.content.list.name)
            screen.vm.renameList("   ")
            runCurrent()
            assertEquals("Weekly shop", screen.store.list(groceries.key)?.name)

            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val viewing = screen(viewer) { it.insertList(viewer, listOf(eggs)) }
            viewing.vm.renameList("Mine now")
            runCurrent()
            assertEquals(viewer.name, viewing.store.list(viewer.key)?.name)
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

    /** F3 §1 (iOS StyleTests.swift `QuickAddTests.compactQuickAddReadsATypedAmount`, the same rule): the add bar's submit. */
    @Test
    fun `an amount typed with the name is the item's quantity`() =
        runTest {
            val shop = screen { it.insertList(groceries, emptyList()) }
            assertTrue(shop.vm.addTyped("2 milk"))
            assertTrue(shop.vm.addTyped("500g mince"))
            runCurrent()
            val items = shop.store.items(groceries.key)
            val milk = items.single { it.name == "milk" }
            assertEquals(2.0, milk.quantity, 0.0)
            assertEquals("each", milk.unit)
            assertEquals(AisleCategory.DAIRY, milk.category)
            val mince = items.single { it.name == "mince" }
            assertEquals(500.0, mince.quantity, 0.0)
            assertEquals("g", mince.unit)
        }

    @Test
    fun `a to-do list keeps a typed number in the name`() =
        runTest {
            val jobs = groceries.copy(id = id(2), name = "Jobs", listType = ListType.TODO)
            val todo = screen(jobs) { it.insertList(jobs, emptyList()) }
            assertTrue(todo.vm.addTyped("2 loads of washing"))
            runCurrent()
            val washing = todo.store.items(jobs.key).single()
            assertEquals("2 loads of washing", washing.name)
            assertEquals(1.0, washing.quantity, 0.0)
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

    @Test
    fun `stopping sharing keeps the screen on the list under its new id, and deleting it then still closes it`() =
        runTest {
            // iOS keeps the same model and gives it new ids (ServicesSharedListSyncEngine.swift:579-580); Android re-keys
            // the row, which M7d's screen read as the list gone.
            val owned = shared.copy(shareRole = ShareRole.OWNER, shareOwnerId = account)
            val screen = screen(owned) { it.insertList(owned, listOf(milk, bread)) }
            screen.vm.shown()
            runCurrent()
            assertEquals(owned.id, screen.content.list.id)

            val newId = screen.engine.stopSharing(owned.id)
            runCurrent()
            val state = screen.vm.state.value
            assertFalse(state.isGone)
            val content = checkNotNull(state.content)
            assertEquals(newId, content.list.id)
            assertFalse(content.list.isSharedRemotely)
            assertEquals(setOf("Milk", "Sourdough"), screen.names().flatten().toSet())

            screen.store.edit(content.list.key) { deleteList() }
            runCurrent()
            assertTrue(screen.vm.state.value.isGone)
            screen.vm.hidden()
            runCurrent()
        }

    @Test
    fun `Save Copy as Template makes an unticked template of the list and says so for two and a half seconds`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, bread, eggs)) }

            screen.vm.saveCopyAsTemplate()
            runCurrent()

            val template =
                screen.store
                    .templates(screen.auth.accountScope)
                    .first()
                    .single()
            assertEquals("Groceries", template.name)
            assertTrue(template.isTemplate)
            val copied = screen.store.items(template.key)
            assertEquals(listOf("Milk", "Sourdough", "Eggs"), copied.map { it.name })
            assertTrue(copied.none { it.isChecked })
            // The list itself stays as it was, Eggs still collected.
            assertTrue(
                screen.store
                    .items(groceries.key)
                    .single { it.name == "Eggs" }
                    .isChecked,
            )
            assertEquals(
                "Groceries",
                screen.vm.state.value.toast
                    ?.listName,
            )
            assertEquals(
                ListToast.Kind.TEMPLATE_SAVED,
                screen.vm.state.value.toast
                    ?.kind,
            )

            // A second save restarts the toast's wait.
            advanceTimeBy(2_000)
            screen.vm.saveCopyAsTemplate()
            runCurrent()
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(
                "Groceries",
                screen.vm.state.value.toast
                    ?.listName,
            )
            advanceTimeBy(600)
            runCurrent()
            assertNull(screen.vm.state.value.toast)
            assertEquals(
                2,
                screen.store
                    .templates(screen.auth.accountScope)
                    .first()
                    .size,
            )
        }

    @Test
    fun `a template, or an empty list, is not saved as a template`() =
        runTest {
            val template = groceries.copy(id = id(3), name = "Weekly", isTemplate = true)
            val empty = groceries.copy(id = id(4), name = "Nothing yet")
            val fromTemplate =
                screen(template) {
                    it.insertList(template, listOf(milk))
                    it.insertList(empty)
                }
            fromTemplate.vm.saveCopyAsTemplate()
            runCurrent()
            assertEquals(
                listOf("Weekly"),
                fromTemplate.store
                    .templates(fromTemplate.auth.accountScope)
                    .first()
                    .map { it.name },
            )
            assertNull(fromTemplate.vm.state.value.toast)

            val fromEmpty = screen(empty) { it.insertList(empty) }
            fromEmpty.vm.saveCopyAsTemplate()
            runCurrent()
            assertTrue(
                fromEmpty.store
                    .templates(fromEmpty.auth.accountScope)
                    .first()
                    .isEmpty(),
            )
        }

    @Test
    fun `a list shows only once its items are read, never as empty before they arrive`() =
        runTest {
            val template = groceries.copy(isTemplate = true)
            val screen =
                screen(template, reads = { room ->
                    object : ListStore by room {
                        override fun observeItems(key: ListKey) = room.observeItems(key).onStart { delay(1_000) }
                    }
                }) { it.insertList(template, listOf(milk)) }

            // The list has been read, its items not yet: nothing to draw (not "empty", nor a Start List that's off).
            assertFalse(screen.vm.state.value.loaded)
            assertNull(screen.vm.state.value.content)
            advanceTimeBy(1_001)
            runCurrent()
            assertTrue(screen.vm.state.value.loaded)
            assertEquals(listOf("Milk"), screen.content.items.map { it.name })
            assertFalse(screen.content.isEmpty)
        }
}
