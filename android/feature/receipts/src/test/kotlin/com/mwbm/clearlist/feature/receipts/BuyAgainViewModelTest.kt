package com.mwbm.clearlist.feature.receipts

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Buy Again's view model (iOS `BuyAgainSheet`) over Room, the repository and the sync engine: what each way of opening
 * it offers and where it adds, the choices, Add and what it stores and sends, and the sheet closing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class BuyAgainViewModelTest : BuyAgainTestBase() {
    private val groceries = BuyAgainSamples.groceries
    private val home = BuyAgainRequest.FromHome(groceries.id)

    private suspend fun Seeding.gallery() = lists.insertList(groceries, BuyAgainSamples.groceryItems)

    private fun Sheet.line(name: String): ReceiptItem = state.form.availableItems.single { it.name == name }

    private suspend fun TestScope.addAndSettle(sheet: Sheet) {
        sheet.vm.add()
        runCurrent()
    }

    // From Home

    @Test
    fun `from Home it offers the five newest receipts, the newest chosen with every new line ticked`() =
        runTest {
            val sheet =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.cornerShop, BuyAgainSamples.tesco, BuyAgainSamples.sainsburys)
                }
            val state = sheet.state
            assertTrue(state.loaded)
            assertEquals(groceries.id, state.target?.id)
            assertFalse(state.accentAsStored)
            assertEquals(listOf("Tesco", "Sainsbury's", "Corner Shop"), state.form.receipts.map { it.storeName })
            assertTrue(state.form.showsPicker)
            assertEquals(BuyAgainSamples.tesco.id, state.form.selectedReceiptId)
            // Bananas are on Groceries (collected, still on it) and the Clubcard Price is a saving.
            assertEquals(BuyAgainSamples.tescoNew, state.form.availableItems.map { it.name })
            assertEquals(5, state.form.addCount)
            assertFalse(state.hasNoList)
        }

    @Test
    fun `from Home the picker offers at most five receipts`() =
        runTest {
            val older =
                (1..5).map { n ->
                    BuyAgainSamples.cornerShop.copy(
                        id = BuyAgainSamples.id(200 + n),
                        storeName = "Shop $n",
                        receiptDate = BuyAgainSamples.cornerShop.receiptDate.minusSeconds(n * 86_400L),
                        items = emptyList(),
                    )
                }
            val sheet =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.tesco, *older.toTypedArray())
                }
            assertEquals(
                listOf("Tesco", "Shop 1", "Shop 2", "Shop 3", "Shop 4"),
                sheet.state.form.receipts
                    .map { it.storeName },
            )
        }

    @Test
    fun `choosing another receipt shows its lines, all ticked`() =
        runTest {
            val sheet =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.tesco, BuyAgainSamples.sainsburys)
                }
            sheet.vm.toggle(sheet.line("Mature Cheddar"))
            sheet.vm.choose(BuyAgainSamples.sainsburys)
            assertEquals(
                listOf("Whole Milk", "Penne Pasta", "Cherry Tomatoes"),
                sheet.state.form.availableItems
                    .map { it.name },
            )
            assertEquals(3, sheet.state.form.addCount)
            sheet.vm.choose(BuyAgainSamples.tesco)
            assertEquals(5, sheet.state.form.addCount)
        }

    @Test
    fun `Add puts the ticked lines on the list with the person's emoji, the line's amount of each and its aisle, after the last item`() =
        runTest {
            val sheet =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.tesco)
                    emoji.save("Sourdough Bread", "🥖")
                }
            sheet.vm.toggle(sheet.line("Mature Cheddar"))
            sheet.vm.toggle(sheet.line("Greek Yoghurt"))
            assertEquals(3, sheet.state.form.addCount)
            addAndSettle(sheet)
            val added = sheet.store.items(groceries.key).drop(BuyAgainSamples.groceryItems.size)
            assertEquals(listOf("Semi Skimmed Milk", "Sourdough Bread", "Free Range Eggs"), added.map { it.name })
            assertEquals(listOf("", "🥖", ""), added.map { it.emoji })
            assertEquals(listOf(1.0, 1.0, 2.0), added.map { it.quantity })
            assertEquals(listOf("each", "each", "each"), added.map { it.unit })
            assertEquals(listOf(AisleCategory.OTHER, AisleCategory.OTHER, AisleCategory.OTHER), added.map { it.category })
            assertEquals(listOf(4, 5, 6), added.map { it.sortOrder })
            assertTrue(added.none { it.isChecked })
            assertEquals(BuyAgainSamples.now, sheet.store.list(groceries.key)?.updatedAt)
            // "3 items added", nothing ticked, then the sheet goes a second later.
            val state = sheet.state
            assertTrue(state.isAdded)
            assertEquals(3, state.form.addedCount)
            assertEquals(0, state.form.addCount)
            assertFalse(state.isFinished)
            advanceTimeBy(999)
            runCurrent()
            assertFalse(sheet.state.isFinished)
            advanceTimeBy(1)
            runCurrent()
            assertTrue(sheet.state.isFinished)
        }

    @Test
    fun `Add adds once however often it's tapped, and nothing with no line ticked`() =
        runTest {
            val sheet =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.sainsburys)
                }
            sheet.vm.add()
            sheet.vm.add()
            runCurrent()
            sheet.vm.add()
            runCurrent()
            assertEquals(BuyAgainSamples.groceryItems.size + 3, sheet.store.items(groceries.key).size)

            val untouched =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.sainsburys)
                }
            untouched.state.form.availableItems
                .forEach(untouched.vm::toggle)
            addAndSettle(untouched)
            assertEquals(BuyAgainSamples.groceryItems.size, untouched.store.items(groceries.key).size)
            assertFalse(untouched.state.isAdded)
        }

    @Test
    fun `on a shared list the added lines are sent at once, each with added in its feed`() =
        runTest {
            val flat = BuyAgainSamples.flat
            serverHas(flat)
            val sheet =
                sheet(BuyAgainRequest.FromHome(flat.id)) {
                    lists.insertList(flat, listOf(ListItem(id = BuyAgainSamples.id(30), name = "Oat Milk", sortOrder = 0)))
                    receipts(BuyAgainSamples.cornerShop)
                }
            addAndSettle(sheet)
            assertEquals(
                listOf("Butter", "Apples"),
                sheet.store
                    .items(flat.key)
                    .drop(1)
                    .map { it.name },
            )
            assertEquals(listOf("Butter", "Apples"), backend.upserted.map { it.getValue("name").jsonPrimitive.content })
            assertEquals(listOf(Logged(ActivityAction.ADDED, "Butter"), Logged(ActivityAction.ADDED, "Apples")), backend.activity)
        }

    @Test
    fun `a line put on the list meanwhile leaves the sheet`() =
        runTest {
            val sheet =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.tesco)
                }
            sheet.repository.addItem(groceries, ListItem(name = "Free Range Eggs", sortOrder = 9))
            runCurrent()
            assertEquals(
                listOf("Semi Skimmed Milk", "Sourdough Bread", "Mature Cheddar", "Greek Yoghurt"),
                sheet.state.form.availableItems
                    .map { it.name },
            )
            addAndSettle(sheet)
            assertEquals(1, sheet.store.items(groceries.key).count { it.name == "Free Range Eggs" })
        }

    @Test
    fun `a newer receipt keeps the one chosen, and the picker offers it`() =
        runTest {
            val sheet =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.sainsburys)
                }
            sheet.receipts.save(BuyAgainSamples.tesco)
            runCurrent()
            assertEquals(
                listOf("Tesco", "Sainsbury's"),
                sheet.state.form.receipts
                    .map { it.storeName },
            )
            assertEquals(BuyAgainSamples.sainsburys.id, sheet.state.form.selectedReceiptId)
            assertEquals(
                listOf("Whole Milk", "Penne Pasta", "Cherry Tomatoes"),
                sheet.state.form.availableItems
                    .map { it.name },
            )
        }

    @Test
    fun `with no receipts it says so, and with every line on the list it says that`() =
        runTest {
            val none = sheet(home) { gallery() }
            assertTrue(none.state.loaded)
            assertTrue(none.state.form.hasNoReceipts)

            val onList =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.coop)
                }
            assertTrue(onList.state.form.allOnList)
            assertFalse(onList.state.form.showsPicker)
        }

    @Test
    fun `Home's list deleted while the sheet shows closes it, and nothing is added`() =
        runTest {
            val sheet =
                sheet(home) {
                    gallery()
                    receipts(BuyAgainSamples.tesco)
                }
            sheet.repository.deleteList(groceries)
            runCurrent()
            assertTrue(sheet.state.isFinished)
            sheet.vm.add()
            runCurrent()
            assertNull(sheet.store.list(groceries.key))
        }

    @Test
    fun `from Home a list gone before the sheet opens closes it at once`() =
        runTest {
            val sheet = sheet(home) { receipts(BuyAgainSamples.tesco) }
            assertTrue(sheet.state.isFinished)
            assertFalse(sheet.state.hasNoList)
        }

    @Test
    fun `nothing is added to a list that has become view-only`() =
        runTest {
            val flat = BuyAgainSamples.flat
            serverHas(flat)
            val sheet =
                sheet(BuyAgainRequest.FromHome(flat.id)) {
                    lists.insertList(flat)
                    receipts(BuyAgainSamples.cornerShop)
                }
            sheet.store.edit(flat.key) { saveList(it.copy(shareRole = ShareRole.VIEWER)) }
            runCurrent()
            addAndSettle(sheet)
            assertTrue(sheet.store.items(flat.key).isEmpty())
            assertFalse(sheet.state.isAdded)
            assertTrue(backend.upserted.isEmpty())
        }

    // From a receipt

    @Test
    fun `from a receipt it offers just that one, no picker, and adds to the newest editable grocery list in its stored colour`() =
        runTest {
            val older = groceries.copy(id = BuyAgainSamples.id(4), name = "Big Shop", updatedAt = groceries.updatedAt.minusSeconds(3600))
            val sheet =
                sheet(BuyAgainRequest.FromReceipt(BuyAgainSamples.sainsburys.id)) {
                    gallery()
                    lists.insertList(older)
                    lists.insertList(BuyAgainSamples.party)
                    receipts(BuyAgainSamples.tesco, BuyAgainSamples.sainsburys)
                }
            val state = sheet.state
            assertEquals(groceries.id, state.target?.id)
            assertTrue(state.accentAsStored)
            assertEquals(listOf("Sainsbury's"), state.form.receipts.map { it.storeName })
            assertFalse(state.form.showsPicker)
            assertEquals(listOf("Whole Milk", "Penne Pasta", "Cherry Tomatoes"), state.form.availableItems.map { it.name })
            addAndSettle(sheet)
            assertEquals(BuyAgainSamples.groceryItems.size + 3, sheet.store.items(groceries.key).size)
            assertTrue(sheet.store.items(older.key).isEmpty())
        }

    @Test
    fun `from a receipt with no list to add to it says so, until there is one`() =
        runTest {
            val viewer =
                BuyAgainSamples.flat.copy(shareRole = ShareRole.VIEWER)
            serverHas(viewer)
            val sheet =
                sheet(BuyAgainRequest.FromReceipt(BuyAgainSamples.tesco.id)) {
                    lists.insertList(viewer)
                    lists.insertList(ClearList(id = BuyAgainSamples.id(5), name = "Weekly", listType = ListType.GROCERY, isTemplate = true))
                    receipts(BuyAgainSamples.tesco)
                }
            assertTrue(sheet.state.hasNoList)
            sheet.repository.createList(ClearList(id = BuyAgainSamples.id(6), name = "New Shop", listType = ListType.GROCERY))
            runCurrent()
            assertFalse(sheet.state.hasNoList)
            assertEquals("New Shop", sheet.state.target?.name)
            // An empty list: the bananas are new to it too.
            assertEquals(6, sheet.state.form.addCount)
        }

    @Test
    fun `from a receipt deleted while the sheet shows it, there's nothing to offer`() =
        runTest {
            val sheet =
                sheet(BuyAgainRequest.FromReceipt(BuyAgainSamples.tesco.id)) {
                    gallery()
                    receipts(BuyAgainSamples.tesco)
                }
            assertEquals(5, sheet.state.form.availableItems.size)
            sheet.db.receiptDao().delete(BuyAgainSamples.tesco.id)
            runCurrent()
            assertTrue(sheet.state.form.hasNoReceipts)
            assertFalse(sheet.state.isFinished)
        }

    // Keeping the request

    @Test
    fun `the request is kept across Activity recreation`() {
        val saver = BuyAgainRequest.Saver
        val scope =
            androidx.compose.runtime.saveable
                .SaverScope { true }
        for (request in listOf(home, BuyAgainRequest.FromReceipt(BuyAgainSamples.tesco.id))) {
            assertEquals(request, saver.restore(with(saver) { scope.save(request) }!!))
        }
        assertNull(saver.restore("home:not-an-id"))
    }
}
