package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.QuickAddChip
import com.mwbm.clearlist.core.catalog.SuggestionBankItem
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.RoomStartupMaintenance
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AmountDefault
import com.mwbm.clearlist.core.featureslogic.BarcodeProduct
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.UserCustomItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The list screen's add panel and item Undo on the view model, over Room and the real engine: autocomplete, the
 * usual amount and receipt names after the pause, the Quick Add chips and their order, chips and More bumping an
 * item still to get, paste detection and Bulk Add, learning "Your Items", frequently bought together, and deleting
 * an item with its four-second Undo (with ports of Round2ListDetailTests `undoToastStopsReadingAnItemDeletedUnderneathIt`
 * and `committingAPendingDeleteSyncsOnlyWhileTheListExists`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AddPanelViewModelTest : ViewModelTestBase() {
    private val todo = groceries.copy(id = id(3), name = "Chores", listType = ListType.TODO)

    private fun bought(
        name: String,
        times: Int,
        quantity: Double = 1.0,
        unit: String = "each",
    ) = List(times) { PurchaseRecord.create(name, quantity, unit, t0.minusSeconds(it * 86_400L), listName = "Groceries") }

    private fun receipt(
        n: Int,
        daysAgo: Long,
        vararg names: String,
    ): Receipt {
        val receiptId = id(500 + n)
        return Receipt(
            id = receiptId,
            storeName = "Tesco",
            receiptDate = now.minusSeconds(daysAgo * 86_400),
            total = names.size.toDouble(),
            items = names.mapIndexed { index, name -> ReceiptItem(id = id(600 + n * 10 + index), name = name, unitPrice = 1.0) },
        )
    }

    private val Screen.panel: AddPanelState get() = vm.addPanel.value

    private suspend fun Screen.stored(): List<ListItem> = store.items(content.list.key).sortedBy { it.sortOrder }

    // Typing

    @Test
    fun `typing offers autocomplete and the remembered emoji at once, then the usual amount and receipt names after a pause`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk))
                    customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id = id(40), itemName = "lamb", emoji = "🐑"))
                    bought("Lamb", 3, 500.0, "g").forEach { record -> purchaseHistoryDao().upsert(record.toEntity()) }
                    val lines = receipt(1, 3, "Lamb Mince 500g", "300g Lamb Leg Steaks", "Milk")
                    receiptDao().save(lines.toEntity(), lines.itemEntities())
                }
            assertNull(screen.vm.typed("", "Lamb"))
            runCurrent()
            assertEquals(ItemCatalog.suggestions("Lamb").map { it.name }, screen.panel.suggestions.map { it.name })
            assertEquals(
                "Lamb",
                screen.panel.suggestions
                    .first()
                    .name,
            )
            assertEquals("🐑", screen.panel.liveEmoji)
            assertNull(screen.panel.quantitySuggestion)

            advanceTimeBy(299)
            assertNull(screen.panel.quantitySuggestion)
            advanceTimeBy(2)
            assertEquals(AmountDefault(500.0, "g"), screen.panel.quantitySuggestion)
            assertTrue(screen.panel.receiptVariants.isEmpty())
            advanceTimeBy(100)
            assertEquals(listOf("Lamb Mince 500g", "300g Lamb Leg Steaks"), screen.panel.receiptVariants)

            // The usual amount belongs to the text it was looked up for.
            screen.vm.typed("Lamb", "Lamb ")
            runCurrent()
            assertNull(screen.panel.quantitySuggestion)
            assertEquals(2, screen.panel.receiptVariants.size)
            screen.vm.typed("Lamb ", "")
            runCurrent()
            assertTrue(screen.panel.suggestions.isEmpty() && screen.panel.receiptVariants.isEmpty())
            assertEquals("", screen.panel.liveEmoji)
            advanceTimeBy(1_000)
            assertNull(screen.panel.quantitySuggestion)

            // Smart Quantity Suggestions off: no usual amount.
            settings.set(AppSetting.SMART_SUGGESTIONS, false)
            screen.vm.typed("", "Lamb")
            advanceTimeBy(1_000)
            assertNull(screen.panel.quantitySuggestion)
            assertFalse(screen.panel.smartSuggestions)
        }

    @Test
    fun `receipt names are for grocery lists, from three characters`() =
        runTest {
            val screen =
                screen(todo) {
                    it.insertList(todo, emptyList())
                    val lines = receipt(1, 3, "Lamb Mince 500g")
                    receiptDao().save(lines.toEntity(), lines.itemEntities())
                }
            screen.vm.typed("", "Lamb")
            advanceTimeBy(1_000)
            assertTrue(screen.panel.receiptVariants.isEmpty())
        }

    @Test
    fun `an autocomplete suggestion keeps its aisle, and the usual amount is used when tapped`() =
        runTest {
            val screen = screen { it.insertList(groceries, emptyList()) }
            assertTrue(screen.vm.addItem("Lamb", AisleCategory.MEAT_SEAFOOD))
            assertTrue(screen.vm.addItem("Rice", amount = AmountDefault(2.0, "kg")))
            assertTrue(screen.vm.addReceiptVariant("Lamb Mince 500g"))
            runCurrent()
            val stored = screen.stored()
            assertEquals(listOf("Lamb", "Rice", "Lamb Mince 500g"), stored.map { it.name })
            assertEquals(AisleCategory.MEAT_SEAFOOD, stored[0].category)
            assertEquals(2.0 to "kg", stored[1].quantity to stored[1].unit)
        }

    // Paste and Bulk Add

    @Test
    fun `a paste of several items opens Bulk Add, which adds the chosen ones in order without learning them`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            // Typed key by key, a comma list is one entry.
            var typed = ""
            for (character in "Bread, milk, c") {
                assertNull(screen.vm.typed(typed, typed + character))
                typed += character
            }
            assertEquals(listOf("Bread", "milk", "eggs"), screen.vm.typed("", "Bread, milk , eggs"))
            assertTrue(screen.panel.suggestions.isEmpty())
            assertEquals(listOf("Oats", "Tahini"), screen.vm.typed("", "Oats\nTahini\n"))

            screen.vm.addBulk(listOf("Tahini", "Za'atar"))
            runCurrent()
            assertEquals(listOf("Milk", "Tahini", "Za'atar"), screen.stored().map { it.name })
            assertTrue(
                screen.db
                    .userCustomItemDao()
                    .all()
                    .isEmpty(),
            )
        }

    // Chips

    @Test
    fun `chips put learned items first, then favourites, then October's seasonal items, then the bank, never what's on the list`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk, eggs))
                    userCustomItemDao().upsert(
                        UserCustomItem(id = "1", name = "Oat Biscuits", listType = ListType.GROCERY, useCount = 3).toEntity(),
                    )
                    userCustomItemDao().upsert(
                        UserCustomItem(id = "2", name = "Seaweed", listType = ListType.GROCERY, useCount = 1).toEntity(),
                    )
                    bought("kombucha", 5).forEach { record -> purchaseHistoryDao().upsert(record.toEntity()) }
                }
            assertEquals(
                listOf("Oat Biscuits", "kombucha", "Pumpkin", "Sweets", "Toffee Apples", "Apples", "Bananas", "Oranges"),
                screen.panel.chips.map { it.name },
            )
            assertTrue(
                screen.panel.chips
                    .filter { it.isSeasonal }
                    .map { it.name } == listOf("Pumpkin", "Sweets", "Toffee Apples"),
            )
            // Items added any way leave the strip, and the next chip moves up.
            screen.vm.addItem("Bananas")
            runCurrent()
            assertEquals(
                "Lemons",
                screen.panel.chips
                    .last()
                    .name,
            )
        }

    @Test
    fun `a chip adds its item in its aisle, ticks for three quarters of a second, then retires for good`() =
        runTest {
            val screen = screen(todo) { it.insertList(todo, emptyList()) }
            val vacuum = screen.panel.chips.first()
            assertEquals("Vacuum", vacuum.name)
            screen.vm.quickAdd(vacuum)
            // A second tap while it's ticked adds nothing more.
            screen.vm.quickAdd(vacuum)
            runCurrent()
            assertEquals(listOf("Vacuum"), screen.stored().map { it.name })
            assertEquals(vacuum.category, screen.stored().single().category)
            assertEquals(setOf("Vacuum"), screen.panel.tappedChips)
            advanceTimeBy(751)
            assertTrue(screen.panel.tappedChips.isEmpty())
            // Gone from the list, it still doesn't come back on this screen.
            screen.store.edit(todo.key) { deleteItem(screen.stored().single().id) }
            runCurrent()
            assertFalse(screen.panel.chips.any { it.name == "Vacuum" })
            // Chips don't learn "Your Items" (and a chip the bank doesn't know adds plainly).
            screen.vm.quickAdd(QuickAddChip("", "Polish the brass", AisleCategory.CLEANING))
            runCurrent()
            assertEquals(AisleCategory.CLEANING, screen.stored().single().category)
            assertTrue(
                screen.db
                    .userCustomItemDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `chips and More rows bump the item still to get, never the collected one`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, eggs)) }
            val bank = SuggestionBankItem.fromCatalog("Milk", "Dairy & Eggs")
            screen.vm.addFromBank(bank)
            runCurrent()
            assertEquals(listOf("Milk" to 2.0, "Eggs" to 1.0), screen.stored().map { it.name to it.quantity })
            // Eggs is collected: a new row to get instead.
            screen.vm.addFromBank(SuggestionBankItem.fromCatalog("Eggs", "Dairy & Eggs"))
            screen.vm.quickAdd(QuickAddChip("", "milk"))
            runCurrent()
            val stored = screen.stored()
            assertEquals(listOf("Milk" to 3.0, "Eggs" to 1.0, "Eggs" to 1.0), stored.map { it.name to it.quantity })
            assertEquals(listOf(true, false), stored.filter { it.name == "Eggs" }.map { it.isChecked })
        }

    // Learning "Your Items"

    @Test
    fun `typed adds teach Your Items, which the More sheet lists first, but not the bank's own items`() =
        runTest {
            val screen = screen { it.insertList(groceries, emptyList()) }
            assertEquals(
                "Seasonal",
                screen.panel.moreSections
                    .first()
                    .subcategory,
            )
            screen.vm.addItem(" Kombucha ")
            screen.vm.addItem("kombucha")
            screen.vm.addItem("Milk")
            runCurrent()
            val learned = screen.db.userCustomItemDao().all()
            assertEquals(listOf("Kombucha" to 2), learned.map { it.name to it.useCount })
            val yours = screen.panel.moreSections.first()
            assertEquals("Your Items", yours.subcategory)
            assertEquals(listOf("Kombucha"), yours.items.map { it.name })
        }

    // The barcode scanner (iOS `addItem(name: result.name, category: result.category)`)

    @Test
    fun `a scanned product is added last in its aisle with the usual amount, not learnt, and offers what's bought with it`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk))
                    bought("Lurpak Butter", 3, quantity = 2.0).forEach { record -> purchaseHistoryDao().upsert(record.toEntity()) }
                    for (shop in listOf(receipt(1, 3, "Lurpak Butter", "Bread"), receipt(2, 10, "Bread", "Lurpak Butter"))) {
                        receiptDao().save(shop.toEntity(), shop.itemEntities())
                    }
                }
            assertTrue(screen.vm.addScanned(BarcodeProduct("Lurpak Butter", "🧈", AisleCategory.DAIRY)))
            runCurrent()
            val added = screen.stored().last()
            assertEquals("Lurpak Butter" to AisleCategory.DAIRY, added.name to added.category)
            assertEquals(milk.sortOrder + 1, added.sortOrder)
            // Its emoji is only one the person chose for the name (iOS `listItemStyle`), not the catalog's.
            assertEquals("", added.emoji)
            assertEquals(2.0, added.quantity, 0.0)
            // Scans don't fill "Your Items".
            assertTrue(
                screen.db
                    .userCustomItemDao()
                    .all()
                    .isEmpty(),
            )
            assertEquals(
                listOf("Bread"),
                screen.panel.boughtTogether
                    ?.items
                    ?.map { it.name },
            )
        }

    @Test
    fun `a view-only copy adds nothing it scans`() =
        runTest {
            val viewing = groceries.copy(isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.VIEWER)
            val screen = screen(viewing) { it.insertList(viewing, listOf(milk)) }
            assertFalse(screen.vm.addScanned(BarcodeProduct("Lurpak Butter", "🧈", AisleCategory.DAIRY)))
            runCurrent()
            assertEquals(listOf("Milk"), screen.stored().map { it.name })
        }

    // Frequently bought together

    @Test
    fun `an add on a grocery list offers what's bought with it until the next item is typed, and a chosen one leaves`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk))
                    for (receipt in listOf(
                        receipt(1, 3, "Pasta", "Parmesan", "Basil"),
                        receipt(2, 10, "Pasta", "Basil", "Parmesan", "Milk"),
                    )) {
                        receiptDao().save(receipt.toEntity(), receipt.itemEntities())
                    }
                    // Over a year old: not counted.
                    val old = receipt(3, 400, "Pasta", "Anchovies")
                    receiptDao().save(old.toEntity(), old.itemEntities())
                }
            screen.vm.addItem("Pasta")
            runCurrent()
            val offer = checkNotNull(screen.panel.boughtTogether)
            assertEquals("Pasta", offer.sourceName)
            // Milk is on the list already.
            assertEquals(listOf("Basil", "Parmesan"), offer.items.map { it.name })

            assertTrue(screen.vm.addBoughtTogether(offer.items.last()))
            runCurrent()
            assertEquals(listOf("Milk", "Pasta", "Parmesan"), screen.stored().map { it.name })
            // Parmesan's own: Basil (Pasta is on the list now).
            assertEquals(
                "Parmesan" to listOf("Basil"),
                screen.panel.boughtTogether?.let {
                    it.sourceName to
                        it.items.map { item -> item.name }
                },
            )

            screen.vm.typed("", "B")
            runCurrent()
            assertNull(screen.panel.boughtTogether)
            screen.vm.typed("B", "")
            screen.vm.addItem("Pasta")
            runCurrent()
            assertEquals(
                listOf("Basil"),
                screen.panel.boughtTogether
                    ?.items
                    ?.map { it.name },
            )
            screen.vm.dismissBoughtTogether()
            runCurrent()
            assertNull(screen.panel.boughtTogether)

            // A chosen item with nothing of its own to offer leaves the offer, which goes once it's empty.
            screen.vm.addItem("Pasta")
            runCurrent()
            val basil = checkNotNull(screen.panel.boughtTogether).items.single()
            assertTrue(screen.vm.addBoughtTogether(basil))
            runCurrent()
            assertNull(screen.panel.boughtTogether)
            assertEquals(1, screen.stored().count { it.name == "Basil" })
            // Bought-together adds don't learn: only Pasta was typed.
            assertTrue(
                screen.db
                    .userCustomItemDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `lists that aren't for groceries offer nothing bought together`() =
        runTest {
            val screen =
                screen(todo) {
                    it.insertList(todo, emptyList())
                    val receipt = receipt(1, 3, "Pasta", "Parmesan")
                    receiptDao().save(receipt.toEntity(), receipt.itemEntities())
                    receiptDao().save(receipt(2, 4, "Pasta", "Parmesan").toEntity(), receipt(2, 4, "Pasta", "Parmesan").itemEntities())
                }
            screen.vm.addItem("Pasta")
            runCurrent()
            assertNull(screen.panel.boughtTogether)
        }

    // Deleting with Undo

    @Test
    fun `a deleted item goes at once and waits four seconds for Undo, recorded in case the app dies`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, bread)) }
            assertTrue(screen.vm.deleteItem(milk))
            runCurrent()
            assertEquals(listOf(listOf("Sourdough")), screen.names())
            assertEquals(
                milk.id,
                screen.vm.state.value.pendingDelete
                    ?.id,
            )
            assertEquals(milk.id.toString().uppercase(), prefs.getString(PendingItemDelete.KEY))
            assertEquals(listOf("Milk", "Sourdough"), screen.stored().map { it.name })

            advanceTimeBy(3_999)
            assertEquals(2, screen.stored().size)
            advanceTimeBy(2)
            assertEquals(listOf("Sourdough"), screen.stored().map { it.name })
            assertNull(screen.vm.state.value.pendingDelete)
            assertNull(prefs.getString(PendingItemDelete.KEY))
        }

    @Test
    fun `Undo brings the item back, and a second delete finishes the first`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, bread)) }
            screen.vm.deleteItem(milk)
            runCurrent()
            screen.vm.undoDelete()
            runCurrent()
            assertEquals(setOf("Milk", "Sourdough"), screen.names().flatten().toSet())
            assertNull(screen.vm.state.value.pendingDelete)
            assertNull(prefs.getString(PendingItemDelete.KEY))
            advanceTimeBy(5_000)
            assertEquals(2, screen.stored().size)

            screen.vm.deleteItem(milk)
            screen.vm.deleteItem(bread)
            runCurrent()
            assertEquals(listOf("Sourdough"), screen.stored().map { it.name })
            assertEquals(
                bread.id,
                screen.vm.state.value.pendingDelete
                    ?.id,
            )
            assertTrue(screen.content.isEmpty)
        }

    @Test
    fun `undo toast stops reading an item deleted underneath it`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.deleteItem(milk)
            runCurrent()
            // A remote delete lands first: the toast goes, with nothing left to do.
            screen.store.edit(groceries.key) { deleteItem(milk.id) }
            runCurrent()
            assertNull(screen.vm.state.value.pendingDelete)
            assertNull(prefs.getString(PendingItemDelete.KEY))
            screen.vm.undoDelete()
            advanceTimeBy(5_000)
            assertTrue(screen.stored().isEmpty())
        }

    @Test
    fun `committing a pending delete syncs only while the list exists`() =
        runTest {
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
            val screen = screen(shared) { it.insertList(shared, listOf(milk, bread)) }
            backend.calls.clear()
            screen.vm.deleteItem(milk)
            advanceTimeBy(4_001)
            assertEquals(1, backend.calls.count { it == "delete" })
            assertEquals(listOf("Sourdough"), screen.stored().map { it.name })

            // The list goes during the window: nothing is sent, and the item went with it.
            screen.vm.deleteItem(bread)
            runCurrent()
            screen.store.edit(shared.key) { deleteList() }
            advanceTimeBy(4_001)
            assertEquals(1, backend.calls.count { it == "delete" })
            assertNull(screen.vm.state.value.pendingDelete)
            assertTrue(screen.store.items(shared.key).isEmpty())
        }

    @Test
    fun `leaving the screen finishes a waiting delete, and one the app died during finishes at the next launch`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, bread)) }
            screen.vm.deleteItem(milk)
            runCurrent()
            screen.vm.hidden()
            runCurrent()
            assertEquals(listOf("Sourdough"), screen.stored().map { it.name })

            screen.vm.shown()
            screen.vm.deleteItem(bread)
            runCurrent()
            // The app dies before the window ends: the next launch deletes what was asked for.
            val maintenance =
                RoomStartupMaintenance(
                    screen.db,
                    RoomSharedListStore(screen.db),
                    settings,
                    prefs,
                    screen.engine,
                    screen.auth,
                    PendingItemDelete(prefs),
                )
            maintenance.finishInterruptedItemDelete()
            assertTrue(screen.store.items(groceries.key).isEmpty())
            assertNull(prefs.getString(PendingItemDelete.KEY))
        }

    @Test
    fun `Clear Collected first finishes a waiting delete`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, bread, eggs)) }
            screen.vm.deleteItem(milk)
            runCurrent()
            screen.vm.clearCollected()
            runCurrent()
            // Milk (still to get) went with its window ended; Eggs (collected) was cleared.
            assertEquals(listOf("Sourdough"), screen.stored().map { it.name })
            assertNull(screen.vm.state.value.pendingDelete)
            assertNull(prefs.getString(PendingItemDelete.KEY))
        }

    @Test
    fun `a view-only copy deletes nothing and its add panel adds nothing`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val screen = screen(viewer) { it.insertList(viewer, listOf(milk)) }
            assertFalse(screen.vm.deleteItem(milk))
            assertFalse(screen.vm.addItem("Bread"))
            screen.vm.quickAdd(QuickAddChip("", "Bananas"))
            screen.vm.addFromBank(SuggestionBankItem.fromCatalog("Milk", "Dairy & Eggs"))
            screen.vm.addBulk(listOf("Oats"))
            runCurrent()
            assertEquals(listOf("Milk" to 1.0), screen.store.items(viewer.key).map { it.name to it.quantity })
            assertNull(screen.vm.state.value.pendingDelete)
            assertNull(prefs.getString(PendingItemDelete.KEY))
        }
}
