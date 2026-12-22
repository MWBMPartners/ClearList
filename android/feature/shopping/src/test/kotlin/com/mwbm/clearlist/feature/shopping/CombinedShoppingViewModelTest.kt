package com.mwbm.clearlist.feature.shopping

import com.mwbm.clearlist.core.featureslogic.ShoppingChoice
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId
import java.util.Locale

/**
 * Combined shopping mode (iOS `CombinedShoppingModeView` on a `CombinedShoppingSession`) and the Start Shopping
 * sheet's Combine With (iOS `CombineShoppingSheet`), over Room, the repository and the real sync engine with its
 * scripted server and a fake realtime socket: rows merged across lists, a swipe ticking every list's item, the
 * session following items added and deleted, a list deleted, removed from or made view-only mid-shop, Finish over
 * every list (permanent ones archived and cleared), the shared lists' channels, and what the ongoing notification
 * would show.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class CombinedShoppingViewModelTest : ShoppingTestBase() {
    private val partyMilk =
        ListItem(id = id(20), name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = t0, estimatedPrice = 1.20)
    private val crisps = ListItem(id = id(21), name = "Crisps", category = AisleCategory.SNACKS, sortOrder = 1, createdAt = t0)
    private val lemonade = ListItem(id = id(22), name = "Lemonade", category = AisleCategory.BEVERAGES, sortOrder = 2, createdAt = t0)
    private val partyItems = listOf(partyMilk, crisps, lemonade)
    private val groceryItems get() = listOf(milk, bread, bananas, eggs)

    /** The merged Milk row's id (its name and unit). */
    private val milkRow = "4:milkeach"

    private val CombinedShoppingViewModel.content get() = checkNotNull(state.value.content)

    /** The aisles shown, each with its rows' names. */
    private fun CombinedShoppingViewModel.aisles() = content.sections.map { section -> section.category to section.items.map { it.name } }

    private fun CombinedShoppingViewModel.row(name: String) = content.rows.first { it.name == name }

    private suspend fun World.stored(
        list: ClearList,
        item: ListItem,
    ) = store.items(list.key).firstOrNull { it.id == item.id }

    /** The server has each of [lists], with this account and Jo as its members. */
    private fun serverHasAll(vararg lists: ClearList) {
        backend.members =
            lists.flatMap { list ->
                listOf(
                    ListShareMember("me-${list.id}", list.id.toString(), account, "editor", "Sam"),
                    ListShareMember("jo-${list.id}", list.id.toString(), "user-b", "owner", "Jo"),
                )
            }
        for (list in lists) {
            backend.remoteLists[list.id] =
                RemoteList(
                    id = list.id.toString(),
                    userId = "user-b",
                    name = list.name,
                    emoji = list.emoji,
                    listType = "grocery",
                    accentColorHex = list.accentColorHex,
                    updatedAt = "2026-10-28T18:00:00Z",
                )
        }
    }

    private suspend fun TestScope.shopTogether(): Pair<World, CombinedShoppingViewModel> {
        val world =
            world {
                it.insertList(groceries, groceryItems)
                it.insertList(shared, partyItems)
            }
        return world to combinedShop(world, listOf(groceries, shared))
    }

    private fun change(
        list: ClearList,
        table: String,
        type: String,
        record: String = "{}",
        old: String = "{}",
    ) = """{"topic":"${CoopChannel.topic(list.id)}","event":"postgres_changes",""" +
        """"payload":{"data":{"type":"$type","table":"$table","record":$record,"old_record":$old}}}"""

    // The merged rows

    @Test
    fun `rows merge the same name across lists, naming their lists and adding their amounts, in the store's order`() =
        runTest {
            val (_, vm) = shopTogether()
            assertTrue(vm.state.value.loaded)
            assertEquals(
                listOf(
                    AisleCategory.PRODUCE to listOf("Bananas"),
                    AisleCategory.BAKERY to listOf("Sourdough"),
                    AisleCategory.DAIRY to listOf("Milk"),
                    AisleCategory.SNACKS to listOf("Crisps"),
                    AisleCategory.BEVERAGES to listOf("Lemonade"),
                ),
                vm.aisles(),
            )
            val milkRow = vm.row("Milk")
            assertEquals(this@CombinedShoppingViewModelTest.milkRow, milkRow.id)
            assertEquals("Groceries, Party", milkRow.shoppingSubtitle)
            assertEquals("2 each", milkRow.quantityText(Locale.UK))
            assertNull(vm.row("Crisps").shoppingSubtitle)
            // Eggs were collected before the shop: not part of it.
            assertEquals(0 to 5, vm.content.checkedCount to vm.content.totalCount)
            assertTrue(vm.content.collected.isEmpty())
            assertEquals(listOf(groceries.id, shared.id), vm.content.sourceLists.map { it.id })
            assertNull(vm.content.singleListName)
            assertEquals("🛒", vm.content.displayEmoji)
        }

    @Test
    fun `the aisles follow the route learned for the primary list's store`() =
        runTest {
            val route = LearnedStoreLayout("groceries", listOf("beverages", "snacks", "dairy", "bakery", "produce"), 0.9, 4, t0)
            val world =
                world {
                    aisleMemoryDao().upsertLayout(route.toEntity())
                    it.insertList(groceries, groceryItems)
                    it.insertList(shared, partyItems)
                }
            val vm = combinedShop(world, listOf(groceries, shared))
            assertEquals(
                listOf(AisleCategory.BEVERAGES, AisleCategory.SNACKS, AisleCategory.DAIRY, AisleCategory.BAKERY, AisleCategory.PRODUCE),
                vm.aisles().map { it.first },
            )
        }

    // Collecting across lists

    @Test
    fun `collecting a merged row ticks it on every list, signed by Sam, records each purchase, and sends the shared one`() =
        runTest {
            serverHasAll(shared)
            val (world, vm) = shopTogether()

            vm.collect(milkRow)
            runCurrent()

            for ((list, item) in listOf(groceries to milk, shared to partyMilk)) {
                val stored = checkNotNull(world.stored(list, item))
                assertTrue(stored.isChecked)
                // iOS signs every source's tick, a personal list's too.
                assertEquals("Sam", stored.checkedBy)
                assertEquals(now, stored.checkedAt)
            }
            assertEquals(listOf("milk", "milk"), world.purchases.all().map { it.itemName })
            assertEquals(
                setOf("Groceries", "Party"),
                world.purchases
                    .all()
                    .map { it.listName }
                    .toSet(),
            )
            val (patched, tick) = backend.patches.single()
            assertEquals(partyMilk.id, patched)
            assertEquals(JsonPrimitive(true), tick["is_checked"])
            assertEquals("Sam", tick.getValue("checked_by").jsonPrimitive.content)

            // It stays on screen, washed green, for half a second.
            assertEquals(setOf(milkRow), vm.content.flashing)
            assertTrue("Milk" in vm.aisles().flatMap { it.second })
            assertEquals(listOf("Milk"), vm.content.collected.map { it.name })
            advanceTimeBy(CombinedShoppingViewModel.FLASH_MILLIS + 1)
            assertTrue(vm.content.flashing.isEmpty())
            assertFalse("Milk" in vm.aisles().flatMap { it.second })
            assertEquals(1 to 5, vm.content.checkedCount to vm.content.totalCount)
        }

    @Test
    fun `uncollecting puts every list's item back and takes each purchase back`() =
        runTest {
            val (world, vm) = shopTogether()
            vm.collect(milkRow)
            advanceTimeBy(CombinedShoppingViewModel.FLASH_MILLIS + 1)

            vm.uncollect(milkRow)
            runCurrent()

            assertFalse(world.stored(groceries, milk)!!.isChecked)
            assertFalse(world.stored(shared, partyMilk)!!.isChecked)
            assertNull(world.stored(groceries, milk)!!.checkedBy)
            assertTrue(world.purchases.all().isEmpty())
            assertTrue("Milk" in vm.aisles().flatMap { it.second })
            assertTrue(vm.content.collected.isEmpty())
        }

    @Test
    fun `a row a collaborator ticked on one list stays to get until every list has it, and a swipe ticks only the rest`() =
        runTest {
            val (world, vm) = shopTogether()
            world.store.edit(shared.key) { saveItem(partyMilk.copy(isChecked = true, checkedBy = "Jo", checkedAt = t0)) }
            runCurrent()
            assertTrue("Milk" in vm.aisles().flatMap { it.second })
            assertFalse(vm.row("Milk").isChecked)

            vm.collect(milkRow)
            runCurrent()

            assertEquals("Sam", world.stored(groceries, milk)!!.checkedBy)
            // Jo's tick is kept as it was.
            assertEquals("Jo", world.stored(shared, partyMilk)!!.checkedBy)
            assertEquals(t0, world.stored(shared, partyMilk)!!.checkedAt)
            assertEquals(listOf("Groceries"), world.purchases.all().map { it.listName })
            assertTrue(vm.row("Milk").isChecked)
        }

    @Test
    fun `a collected row can't be collected again, and an unknown row does nothing`() =
        runTest {
            val (world, vm) = shopTogether()
            vm.collect(milkRow)
            advanceTimeBy(CombinedShoppingViewModel.FLASH_MILLIS + 1)
            backend.calls.clear()

            vm.collect(milkRow)
            vm.collect("6:nobodyeach")
            vm.uncollect("6:crisps")
            runCurrent()

            assertTrue(vm.content.flashing.isEmpty())
            assertEquals(now, world.stored(groceries, milk)!!.checkedAt)
            assertEquals(2, world.purchases.all().size)
        }

    // The session follows the lists

    @Test
    fun `an item added mid-shop joins, one deleted leaves, and the merged amount follows`() =
        runTest {
            val (world, vm) = shopTogether()
            val apples = ListItem(id = id(23), name = "Apples", category = AisleCategory.PRODUCE, sortOrder = 3, createdAt = now)
            world.store.edit(shared.key) {
                saveItem(apples)
                deleteItem(partyMilk.id)
            }
            runCurrent()

            assertEquals(AisleCategory.PRODUCE to listOf("Apples", "Bananas"), vm.aisles().first())
            val milkRow = vm.row("Milk")
            assertNull(milkRow.shoppingSubtitle)
            assertEquals("", milkRow.quantityText(Locale.UK))
            assertEquals(listOf(milk.id), milkRow.sources.map { it.first.id })
            assertEquals(6, vm.content.totalCount)

            // Apples joined the shop: a collaborator collecting it leaves it collected, not gone.
            world.store.edit(shared.key) { saveItem(apples.copy(isChecked = true, checkedBy = "Jo", checkedAt = now)) }
            runCurrent()
            assertEquals(listOf("Apples"), vm.content.collected.map { it.name })
            assertEquals(6, vm.content.totalCount)
        }

    @Test
    fun `an item collected before the shop joins once a collaborator unticks it, and stays when they tick it again`() =
        runTest {
            val (world, vm) = shopTogether()
            assertFalse("Eggs" in vm.content.rows.map { it.name })

            world.store.edit(groceries.key) { saveItem(eggs.copy(isChecked = false, checkedAt = null)) }
            runCurrent()
            assertTrue("Eggs" in vm.aisles().flatMap { it.second })

            world.store.edit(groceries.key) { saveItem(eggs.copy(isChecked = true, checkedBy = "Jo", checkedAt = now)) }
            runCurrent()
            assertEquals(listOf("Eggs"), vm.content.collected.map { it.name })
            assertEquals(1 to 6, vm.content.checkedCount to vm.content.totalCount)
        }

    @Test
    fun `a list deleted mid-shop drops out, and once every list has gone shopping mode closes`() =
        runTest {
            val (world, vm) = shopTogether()
            vm.collect(milkRow)
            advanceTimeBy(CombinedShoppingViewModel.FLASH_MILLIS + 1)

            world.store.edit(shared.key) { deleteList() }
            runCurrent()
            assertFalse(vm.state.value.isGone)
            assertEquals(listOf(groceries.id), vm.content.sourceLists.map { it.id })
            assertEquals("Groceries", vm.content.singleListName)
            assertEquals(listOf("Sourdough", "Milk", "Bananas"), vm.content.rows.map { it.name })
            // Milk, collected on Groceries during the shop, stays collected.
            assertEquals(listOf("Milk"), vm.content.collected.map { it.name })
            assertNull(vm.row("Milk").shoppingSubtitle)

            world.store.edit(groceries.key) { deleteList() }
            runCurrent()
            assertTrue(vm.state.value.isGone)
            assertNull(vm.state.value.content)
            assertNull(vm.liveState.value)
        }

    @Test
    fun `lists gone before the shop starts, or none chosen, close shopping mode at once`() =
        runTest {
            val world = world { it.insertList(groceries, groceryItems) }
            val gone = combinedShop(world, listOf(shared))
            assertTrue(gone.state.value.isGone)
            assertNull(gone.state.value.content)
            val none = combinedShop(world, emptyList())
            assertTrue(none.state.value.isGone)
        }

    @Test
    fun `removed from a shared list mid-shop, its rows leave and nothing more is sent for it`() =
        runTest {
            serverHasAll(shared)
            val (world, vm) = shopTogether()
            vm.shown()
            runCurrent()
            acceptJoin(shared)

            // The owner removed us: our row goes, and the member list no longer has us.
            backend.members = backend.members.filter { it.userId != account }
            receive(change(shared, "list_shares", "DELETE", old = """{"id":"me-${shared.id}"}"""))

            val copy = checkNotNull(world.store.list(shared.key))
            assertEquals(ShareRole.REVOKED, copy.shareRole)
            assertTrue(copy.isArchived)
            assertEquals(listOf(groceries.id), vm.content.sourceLists.map { it.id })
            assertEquals(listOf("Sourdough", "Milk", "Bananas"), vm.content.rows.map { it.name })

            backend.calls.clear()
            vm.collect(milkRow)
            runCurrent()
            assertTrue(world.stored(groceries, milk)!!.isChecked)
            assertFalse(world.stored(shared, partyMilk)!!.isChecked)
            assertTrue(backend.patches.isEmpty())
            vm.hidden()
            runCurrent()
        }

    @Test
    fun `made a viewer of a shared list mid-shop, it leaves the shop`() =
        runTest {
            serverHasAll(shared)
            val (_, vm) = shopTogether()
            vm.shown()
            runCurrent()
            acceptJoin(shared)

            backend.members = backend.members.map { if (it.userId == account) it.copy(role = "viewer") else it }
            receive(
                change(
                    shared,
                    "list_shares",
                    "UPDATE",
                    record = """{"id":"me-${shared.id}","list_id":"${shared.id}","role":"viewer"}""",
                ),
            )

            assertEquals(listOf(groceries.id), vm.content.sourceLists.map { it.id })
            assertFalse("Crisps" in vm.content.rows.map { it.name })
            vm.hidden()
            runCurrent()
        }

    // Done and Finish

    /**
     * iOS Cycle1ShoppingReceiptTests (ShoppingTripTests) `finishArchivesEveryPermanentListAndRecordsThePrimaryRoute`,
     * through combined shopping mode: Weekly (permanent) with Milk and Eggs and Party with Crisps, Milk and Crisps
     * collected; Finish records dairy then snacks for Weekly's store, archives Weekly's Milk and clears it, and
     * leaves Party as it is.
     */
    @Test
    fun `finishArchivesEveryPermanentListAndRecordsThePrimaryRoute`() =
        runTest {
            val weekly = groceries.copy(name = "Weekly", isPermanent = true)
            val party = shared.copy(isSharedRemotely = false, sharedAccountScope = null, shareRole = null)
            val weeklyEggs = eggs.copy(isChecked = false, checkedAt = null)
            val world =
                world {
                    it.insertList(weekly, listOf(milk, weeklyEggs))
                    it.insertList(party, listOf(crisps))
                }
            val vm = combinedShop(world, listOf(weekly, party))
            vm.collect(milkRow)
            runCurrent()
            vm.collect(vm.row("Crisps").id)
            advanceTimeBy(CombinedShoppingViewModel.FLASH_MILLIS + 1)

            vm.done()
            runCurrent()
            assertTrue(vm.state.value.showsSummary)
            assertTrue(vm.content.clearsCollected)
            assertEquals(2 to 3, vm.content.checkedCount to vm.content.totalCount)
            assertEquals(2, vm.content.sourceLists.size)

            vm.finish(Locale.UK)
            runCurrent()
            assertTrue(vm.state.value.isFinished)
            assertEquals(listOf("Eggs"), world.store.items(weekly.key).map { it.name })
            assertEquals(listOf("Crisps"), world.store.items(party.key).map { it.name })
            val archived =
                world.db
                    .clearListDao()
                    .allLists()
                    .filter { it.isArchived }
                    .map { it.toDomain() }
            assertEquals(listOf("Weekly · 28 Oct 2026"), archived.map { it.name })
            assertEquals(listOf("Milk"), world.store.items(archived.single().key).map { it.name })
            val path =
                world.db
                    .aisleMemoryDao()
                    .paths("weekly")
                    .single()
                    .toDomain()
            assertEquals(listOf("dairy", "snacks"), path.categorySequence)
            assertEquals(3, path.itemCount)

            // Once only.
            vm.finish(Locale.UK)
            runCurrent()
            assertEquals(
                1,
                world.db
                    .aisleMemoryDao()
                    .paths("weekly")
                    .size,
            )
            assertEquals(
                1,
                world.db
                    .clearListDao()
                    .allLists()
                    .count { it.isArchived },
            )
        }

    /**
     * F3 §17 (iOS `checkItem`): a collaborator ticking the last row (a remote change) leaves the shop on screen; the shopper's
     * own swipe on the last row still to get opens the summary at once, and Keep Shopping goes back.
     */
    @Test
    fun `collecting the last row still to get opens the summary at once, and a collaborator's tick of it doesn't`() =
        runTest {
            val party = shared.copy(isSharedRemotely = false, sharedAccountScope = null, shareRole = null)
            val world =
                world {
                    it.insertList(groceries, listOf(milk, bread))
                    it.insertList(party, listOf(partyMilk, crisps))
                }
            val vm = combinedShop(world, listOf(groceries, party))
            vm.collect(vm.row("Sourdough").id)
            runCurrent()
            vm.collect(milkRow)
            runCurrent()
            assertFalse("Crisps are still to get", vm.state.value.showsSummary)

            world.store.edit(party.key) { saveItem(crisps.copy(isChecked = true, checkedBy = "Jo", checkedAt = now)) }
            advanceTimeBy(CombinedShoppingViewModel.FLASH_MILLIS + 1)
            assertEquals(3 to 3, vm.content.checkedCount to vm.content.totalCount)
            assertFalse(vm.state.value.showsSummary)

            vm.uncollect(vm.row("Sourdough").id)
            runCurrent()
            vm.collect(vm.row("Sourdough").id)
            runCurrent()
            assertTrue(vm.state.value.showsSummary)
            assertEquals(3 to 3, vm.content.checkedCount to vm.content.totalCount)
            assertNull(vm.liveState.value)

            vm.keepShopping()
            runCurrent()
            assertFalse(vm.state.value.showsSummary)
            assertEquals(3, vm.liveState.value?.checkedCount)
        }

    @Test
    fun `Done shows the summary over the shop as it is, Keep Shopping goes back, and a non-grocery primary teaches no route`() =
        runTest {
            val chores = groceries.copy(name = "Chores", listType = ListType.TODO)
            val world =
                world {
                    it.insertList(chores, groceryItems)
                    it.insertList(shared, partyItems)
                }
            val vm = combinedShop(world, listOf(chores, shared))
            vm.collect(vm.row("Bananas").id)
            runCurrent()
            vm.collect(milkRow)
            runCurrent()

            vm.done()
            runCurrent()
            assertTrue(vm.state.value.showsSummary)
            assertFalse(vm.content.clearsCollected)
            vm.keepShopping()
            runCurrent()
            assertFalse(vm.state.value.showsSummary)
            assertFalse(vm.state.value.isFinished)

            vm.finish()
            runCurrent()
            assertTrue(vm.state.value.isFinished)
            assertTrue(
                world.db
                    .aisleMemoryDao()
                    .paths("chores")
                    .isEmpty(),
            )
            // Only grocery lists record purchases: Party's Milk, not Chores'.
            assertEquals(listOf("Party"), world.purchases.all().map { it.listName })
        }

    // Shared lists

    @Test
    fun `while shown every shared list's channel is held, without showing Sam shopping, and hidden lets them go`() =
        runTest {
            val flat = shared.copy(id = id(3), name = "Flat")
            serverHasAll(shared, flat)
            val world =
                world {
                    it.insertList(groceries, groceryItems)
                    it.insertList(shared, partyItems)
                    it.insertList(flat, listOf(lemonade.copy(id = id(30))))
                }
            val vm = combinedShop(world, listOf(groceries, shared, flat))
            assertTrue(sent.isEmpty())

            vm.shown()
            runCurrent()
            for (list in listOf(shared, flat)) {
                assertEquals("phx_join", events(list).first())
                acceptJoin(list)
                // iOS's combined shop only subscribes: everyone else sees Sam online, not shopping.
                assertTrue(presence(list).isNotEmpty())
                assertTrue(presence(list).all { it["shopping"] == JsonPrimitive(false) })
            }
            assertTrue(sent.none { it.getValue("topic").jsonPrimitive.content == CoopChannel.topic(groceries.id) })

            // Shown again (a configuration change) holds each channel once.
            vm.hidden()
            vm.shown()
            runCurrent()
            vm.hidden()
            runCurrent()
            for (list in listOf(shared, flat)) assertEquals("phx_leave", events(list).last())
        }

    @Test
    fun `the list screen's channel stays open when shopping mode lets go of it`() =
        runTest {
            serverHasAll(shared)
            val (world, vm) = shopTogether()
            world.engine.subscribe(shared)
            runCurrent()
            acceptJoin(shared)

            vm.shown()
            runCurrent()
            vm.hidden()
            runCurrent()

            assertEquals(1, events(shared).count { it == "phx_join" })
            assertFalse("phx_leave" in events(shared))
        }

    // The ongoing notification (M10c draws it) and the screen

    @Test
    fun `the ongoing notification follows the merged shop, and rests while the summary is up`() =
        runTest {
            val (_, vm) = shopTogether()
            val start = checkNotNull(vm.liveState.value)
            assertEquals(0, start.checkedCount)
            assertEquals(5, start.totalItems)
            assertEquals(listOf("Bananas"), start.currentAisleItems?.map { it.name })

            vm.collect(vm.row("Bananas").id)
            runCurrent()
            vm.collect(vm.row("Sourdough").id)
            runCurrent()
            val dairy = checkNotNull(vm.liveState.value)
            assertEquals(2, dairy.checkedCount)
            assertEquals("${AisleCategory.DAIRY.emoji} ${AisleCategory.DAIRY.displayName}", dairy.currentAisle)
            // A tap on the merged row ticks Groceries' Milk first.
            assertEquals(
                listOf(milk.id.toString().uppercase() to groceries.id.toString().uppercase()),
                dairy.currentAisleItems?.map { it.id to it.listId },
            )

            vm.done()
            runCurrent()
            assertNull(vm.liveState.value)
            vm.keepShopping()
            runCurrent()
            assertEquals(2, vm.liveState.value?.checkedCount)
        }

    @Test
    fun `Keep Screen On follows the setting`() =
        runTest {
            val (_, vm) = shopTogether()
            assertTrue(vm.state.value.keepScreenOn)
            settings.set(AppSetting.KEEP_SCREEN_ON, false)
            runCurrent()
            assertFalse(vm.state.value.keepScreenOn)
        }

    // The Start Shopping sheet's Combine With

    @Test
    fun `the sheet offers the other grocery lists to combine, and its summary counts what's chosen`() =
        runTest {
            val chores = groceries.copy(id = id(4), name = "Chores", listType = ListType.TODO, updatedAt = now)
            val theirs = shared.copy(id = id(5), name = "Theirs", shareRole = ShareRole.VIEWER, updatedAt = now)
            val done = groceries.copy(id = id(6), name = "Done", updatedAt = now)
            val weekly = groceries.copy(id = id(7), name = "Weekly", updatedAt = t0.minusSeconds(3600))
            val world =
                world {
                    it.insertList(groceries, groceryItems)
                    it.insertList(shared.copy(updatedAt = now), partyItems)
                    it.insertList(chores, listOf(milk.copy(id = id(40))))
                    it.insertList(theirs, listOf(milk.copy(id = id(41))))
                    it.insertList(done, listOf(eggs.copy(id = id(42))))
                    it.insertList(weekly, listOf(milk.copy(id = id(43)), bread.copy(id = id(44))))
                }
            val sheet = StartShoppingViewModel(groceries.id, world.store, world.engine, world.auth)
            runCurrent()

            val state = sheet.state.value
            assertEquals(listOf("Party", "Weekly"), state.combinable.map { it.list.name })
            assertEquals(listOf(3, 2), state.combinable.map { it.uncheckedCount })
            assertEquals(setOf(groceries.id), state.selectedIds)
            assertFalse(state.isCombining)

            sheet.toggle(shared.id)
            sheet.toggle(weekly.id)
            // The current list stays chosen.
            sheet.toggle(groceries.id)
            runCurrent()
            val chosen = sheet.state.value
            assertTrue(chosen.isCombining)
            assertEquals(listOf(groceries.id, shared.id, weekly.id), chosen.selectedLists.map { it.list.id })
            assertEquals(8, chosen.totalUnchecked)
            assertTrue(chosen.canStartCombined)

            sheet.toggle(weekly.id)
            runCurrent()
            assertEquals(6, sheet.state.value.totalUnchecked)
        }

    @Test
    fun `a chosen list that goes or has nothing left to get leaves the sheet`() =
        runTest {
            val weekly = groceries.copy(id = id(7), name = "Weekly", updatedAt = t0)
            val world =
                world {
                    it.insertList(groceries, groceryItems)
                    it.insertList(shared, partyItems)
                    it.insertList(weekly, listOf(milk.copy(id = id(43))))
                }
            val sheet = StartShoppingViewModel(groceries.id, world.store, world.engine, world.auth)
            runCurrent()
            sheet.toggle(shared.id)
            sheet.toggle(weekly.id)
            runCurrent()
            assertEquals(3, sheet.state.value.selectedLists.size)

            world.store.edit(shared.key) { deleteList() }
            world.repository.setChecked(weekly, id(43), checked = true)
            runCurrent()

            val state = sheet.state.value
            assertTrue(state.combinable.isEmpty())
            assertEquals(listOf(groceries.id), state.selectedLists.map { it.list.id })
            assertFalse(state.isCombining)
            assertNotNull(state.list)
        }

    /** The archive's day is the phone's (Auckland: 29 October), not the UTC clock's (the 28th). */
    @Test
    fun `the archived trip is dated in the phone's zone, not the clock's`() =
        runTest {
            phoneZone = ZoneId.of("Pacific/Auckland")
            val weekly = groceries.copy(name = "Weekly", isPermanent = true)
            val world = world { it.insertList(weekly, listOf(milk, eggs.copy(isChecked = false, checkedAt = null))) }
            val vm = combinedShop(world, listOf(weekly))
            vm.collect(vm.row("Milk").id)
            runCurrent()
            vm.done()
            runCurrent()
            vm.finish(Locale.UK)
            runCurrent()
            val archived =
                world.db
                    .clearListDao()
                    .allLists()
                    .filter { it.isArchived }
                    .map { it.toDomain() }
            assertEquals(listOf("Weekly · 29 Oct 2026"), archived.map { it.name })
        }

    @Test
    fun `an item in two chosen lists is counted once on Start Combined`() {
        val shop = ClearList(name = "Shop")
        val party = ClearList(name = "Party")
        val lemons = ListItem(name = "Lemons")
        val items = mapOf(shop.key to listOf(lemons), party.key to listOf(ListItem(name = "Lemons", sameItemId = lemons.id)))
        val state =
            StartShoppingState(
                loaded = true,
                list = shop,
                items = items.getValue(shop.key),
                isGone = false,
                combinable = listOf(ShoppingChoice(party, 1)),
                selectedIds = setOf(shop.id, party.id),
                everyItem = items,
            )
        assertEquals(1, state.totalUnchecked)
    }
}

