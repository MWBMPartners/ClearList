package com.mwbm.clearlist.feature.shopping

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.GeoPoint
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.ShoppingSummary
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.StoreLocation
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import java.io.IOException
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * Solo shopping mode (iOS `ShoppingModeView`) over Room, the repository and the real sync engine: the route, collecting
 * and uncollecting, the basket, Done and Finish (the route recorded, a permanent list archived), learning a store's
 * route over trips, presence and "Tell everyone" on shared lists, and what the ongoing notification would show.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ShoppingModeViewModelTest : ShoppingTestBase() {
    private val shopItems get() = listOf(milk, bread, bananas, eggs)

    // The route

    @Test
    fun `aisles follow the default store order until a route is learned, rows the list's order`() =
        runTest {
            val yogurt = ListItem(id = id(14), name = "Yogurt", category = AisleCategory.DAIRY, sortOrder = 9, createdAt = t0)
            val shop = shop { it.insertList(groceries, listOf(yogurt, milk, bread, bananas)) }
            assertEquals(
                listOf(
                    AisleCategory.PRODUCE to listOf("Bananas"),
                    AisleCategory.BAKERY to listOf("Sourdough"),
                    AisleCategory.DAIRY to listOf("Milk", "Yogurt"),
                ),
                shop.aisles(),
            )
            assertFalse(shop.content.showsLearnedRoute)
        }

    @Test
    fun `a confident route learned for the list's store orders the aisles, and says so`() =
        runTest {
            val route = LearnedStoreLayout("groceries", listOf("dairy", "bakery", "produce"), 0.9, 4, t0)
            val shop =
                shop {
                    aisleMemoryDao().upsertLayout(route.toEntity())
                    it.insertList(groceries, listOf(milk, bread, bananas))
                }
            assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BAKERY, AisleCategory.PRODUCE), shop.aisles().map { it.first })
            assertTrue(shop.content.showsLearnedRoute)
        }

    @Test
    fun `the person filter shops for their items, while the header counts the whole list as iOS does`() =
        runTest {
            val mine = milk.copy(assignedTo = "Jo")
            val filter = PersonFilter.Person(checkNotNull(mine.assigneeKey))
            val shop = shop(filter = filter) { it.insertList(groceries, listOf(mine, bread, eggs)) }
            assertEquals(listOf(AisleCategory.DAIRY to listOf("Milk")), shop.aisles())
            assertEquals(0, shop.content.checkedCount)
            assertEquals(3, shop.content.totalCount)
        }

    // Collecting

    @Test
    fun `collecting stores it, keeps it on screen washed green for half a second, and records a purchase`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }

            shop.vm.collect(milk.id)
            runCurrent()

            assertTrue(
                shop.store
                    .items(groceries.key)
                    .first { it.id == milk.id }
                    .isChecked,
            )
            assertEquals(setOf(milk.id), shop.content.flashing)
            assertTrue("Milk" in shop.aisles().flatMap { it.second })
            assertEquals(listOf("Milk", "Eggs"), shop.content.collected.map { it.name })
            assertEquals(listOf("milk"), shop.purchases.all().map { it.itemName })

            advanceTimeBy(ShoppingModeViewModel.FLASH_MILLIS + 1)
            assertTrue(shop.content.flashing.isEmpty())
            assertFalse("Milk" in shop.aisles().flatMap { it.second })
        }

    @Test
    fun `uncollecting puts it back and takes the purchase back`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.collect(bread.id)
            advanceTimeBy(ShoppingModeViewModel.FLASH_MILLIS + 1)

            shop.vm.uncollect(bread.id)
            runCurrent()

            assertFalse(
                shop.store
                    .items(groceries.key)
                    .first { it.id == bread.id }
                    .isChecked,
            )
            assertEquals(listOf("Eggs"), shop.content.collected.map { it.name })
            assertTrue("Sourdough" in shop.aisles().flatMap { it.second })
            assertTrue(shop.purchases.all().isEmpty())
        }

    @Test
    fun `only a grocery list records purchases`() =
        runTest {
            val todo = groceries.copy(listType = ListType.TODO)
            val shop = shop(todo) { it.insertList(todo, shopItems) }
            shop.vm.collect(milk.id)
            runCurrent()
            assertTrue(
                shop.store
                    .items(todo.key)
                    .first { it.id == milk.id }
                    .isChecked,
            )
            assertTrue(shop.purchases.all().isEmpty())
        }

    @Test
    fun `an item already collected can't be collected again, and a view-only copy takes nothing`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.collect(eggs.id)
            shop.vm.uncollect(milk.id)
            runCurrent()
            assertTrue(shop.content.flashing.isEmpty())
            assertEquals(
                eggs.checkedAt,
                shop.store
                    .items(groceries.key)
                    .first { it.id == eggs.id }
                    .checkedAt,
            )

            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            serverHas(viewer)
            val viewing = shop(viewer) { it.insertList(viewer, shopItems) }
            assertFalse(viewing.content.canEdit)
            viewing.vm.collect(milk.id)
            viewing.vm.uncollect(eggs.id)
            runCurrent()
            assertTrue(viewing.content.flashing.isEmpty())
            assertEquals(
                listOf(false, true),
                viewing.store
                    .items(viewer.key)
                    .filter {
                        it.id == milk.id || it.id == eggs.id
                    }.sortedBy { it.sortOrder }
                    .map { it.isChecked },
            )
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `a collection on a shared list goes to the server saying who collected it`() =
        runTest {
            val shop = shop(shared) { it.insertList(shared, shopItems) }
            shop.vm.collect(milk.id)
            runCurrent()
            val (patched, tick) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(JsonPrimitive(true), tick["is_checked"])
            assertEquals("Sam", tick.getValue("checked_by").jsonPrimitive.content)
        }

    @Test
    fun `a collaborator's tick takes the row off the shop, and the list going closes shopping mode`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.store.edit(groceries.key) { saveItem(milk.copy(isChecked = true, checkedBy = "Jo", checkedAt = now)) }
            runCurrent()
            assertFalse("Milk" in shop.aisles().flatMap { it.second })
            assertEquals(listOf("Milk", "Eggs"), shop.content.collected.map { it.name })
            assertFalse(shop.vm.state.value.isGone)

            shop.store.edit(groceries.key) { deleteList() }
            runCurrent()
            assertTrue(shop.vm.state.value.isGone)
            assertNull(shop.vm.state.value.content)
        }

    // The basket and the header

    @Test
    fun `the basket adds up what's collected, beside the list's budget`() =
        runTest {
            val budgeted = groceries.copy(budget = 40.0)
            val shop = shop(budgeted) { it.insertList(budgeted, shopItems) }
            assertEquals(2.95, shop.content.basketTotal!!, 0.0)
            assertEquals(40.0, shop.content.budget!!, 0.0)
            assertEquals(1 to 4, shop.content.checkedCount to shop.content.totalCount)

            shop.vm.collect(bread.id)
            shop.vm.collect(milk.id)
            runCurrent()
            // Milk has no price: the basket counts what's priced.
            assertEquals(5.35, shop.content.basketTotal!!, 0.0)
            assertEquals(3 to 4, shop.content.checkedCount to shop.content.totalCount)
            assertEquals(0.75, shop.content.progress, 0.0)
        }

    @Test
    fun `Keep Screen On follows the setting`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            assertTrue(shop.vm.state.value.keepScreenOn)
            settings.set(AppSetting.KEEP_SCREEN_ON, false)
            runCurrent()
            assertFalse(shop.vm.state.value.keepScreenOn)
        }

    // Done and Finish

    @Test
    fun `Done shows the summary of the whole list as it is, and Keep Shopping goes back to the shop`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.collect(bananas.id)
            runCurrent()

            shop.vm.done()
            runCurrent()
            assertEquals(
                ShoppingSummary(collectedCount = 2, totalCount = 4, isGrocery = true, clearsCollected = false),
                shop.vm.state.value.summary,
            )

            shop.vm.keepShopping()
            runCurrent()
            assertNull(shop.vm.state.value.summary)
            assertFalse(shop.vm.state.value.isFinished)
        }

    /**
     * F3 §17 (iOS `checkItem`): the shopper's own swipe on the last item still to get opens Done Shopping's summary at once,
     * the notification resting as at Done; Keep Shopping goes back to the shop.
     */
    @Test
    fun `collecting the last item still to get opens the summary at once, and Keep Shopping goes back`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            for (item in listOf(bananas, bread)) {
                shop.vm.collect(item.id)
                runCurrent()
                assertNull("Milk is still to get", shop.vm.state.value.summary)
            }

            shop.vm.collect(milk.id)
            runCurrent()
            assertEquals(
                ShoppingSummary(collectedCount = 4, totalCount = 4, isGrocery = true, clearsCollected = false),
                shop.vm.state.value.summary,
            )
            assertNull(shop.vm.liveState.value)

            shop.vm.keepShopping()
            runCurrent()
            assertNull(shop.vm.state.value.summary)
            assertFalse(shop.vm.state.value.isFinished)
            assertEquals(
                4,
                shop.vm.liveState.value
                    ?.checkedCount,
            )
        }

    /** F3 §17: a collaborator collecting the last item (a remote change) leaves the shop on screen; only an own swipe opens it. */
    @Test
    fun `a collaborator collecting the last item doesn't open the summary`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            for (item in listOf(bananas, bread)) {
                shop.vm.collect(item.id)
                runCurrent()
            }

            shop.store.edit(groceries.key) { saveItem(milk.copy(isChecked = true, checkedBy = "Jo", checkedAt = now)) }
            advanceTimeBy(ShoppingModeViewModel.FLASH_MILLIS + 1)
            assertEquals(4 to 4, shop.content.checkedCount to shop.content.totalCount)
            assertNull(shop.vm.state.value.summary)
            assertNotNull(shop.vm.liveState.value)
        }

    /** F3 §17: a crossed-out item isn't to get: it doesn't hold the summary back, and collecting it doesn't open it. */
    @Test
    fun `a crossed-out item doesn't hold the summary back, and collecting it doesn't open it`() =
        runTest {
            val crossedOut = milk.copy(crossedOutAt = t0)
            val shop = shop { it.insertList(groceries, listOf(crossedOut, bread, bananas, eggs)) }
            shop.vm.collect(bananas.id)
            runCurrent()
            assertNull(shop.vm.state.value.summary)
            shop.vm.collect(bread.id)
            runCurrent()
            val summary = checkNotNull(shop.vm.state.value.summary)
            assertEquals(3 to 3, summary.collectedCount to summary.totalCount)

            shop.vm.keepShopping()
            runCurrent()
            shop.vm.collect(milk.id)
            runCurrent()
            assertTrue(
                shop.store
                    .items(groceries.key)
                    .first { it.id == milk.id }
                    .isChecked,
            )
            assertNull(shop.vm.state.value.summary)
        }

    @Test
    fun `Scan Receipt takes the summary away for the receipt scanner, and the trip finishes once it closes`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            for (item in listOf(bananas, bread)) {
                shop.vm.collect(item.id)
                runCurrent()
            }
            shop.vm.done()
            runCurrent()
            shop.vm.scanReceipt()
            runCurrent()
            assertNull(shop.vm.state.value.summary)
            assertTrue(shop.vm.state.value.scanningReceipt)
            assertFalse(shop.vm.state.value.isFinished)
            // iOS ends the activity at Done and doesn't start it again for the scan.
            assertNull(shop.vm.liveState.value)

            shop.vm.receiptScanClosed()
            runCurrent()
            assertTrue(shop.vm.state.value.isFinished)
            assertNull(shop.vm.liveState.value)
            val path =
                shop.db
                    .aisleMemoryDao()
                    .paths("groceries")
                    .single()
                    .toDomain()
            assertEquals(listOf("produce", "bakery"), path.categorySequence)
        }

    @Test
    fun `Finish records the aisles in the order they were collected for the list's store, once, and closes`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            for (item in listOf(bananas, bread, milk)) {
                shop.vm.collect(item.id)
                runCurrent()
            }
            shop.vm.done()
            shop.vm.finish()
            runCurrent()

            assertTrue(shop.vm.state.value.isFinished)
            val path =
                shop.db
                    .aisleMemoryDao()
                    .paths("groceries")
                    .single()
                    .toDomain()
            assertEquals(listOf("produce", "bakery", "dairy"), path.categorySequence)
            assertEquals(4, path.itemCount)
            // An everyday list keeps its items.
            assertEquals(4, shop.store.items(groceries.key).size)
            assertTrue(
                shop.db
                    .clearListDao()
                    .allLists()
                    .none { it.isArchived },
            )

            shop.vm.finish()
            runCurrent()
            assertEquals(
                1,
                shop.db
                    .aisleMemoryDao()
                    .paths("groceries")
                    .size,
            )
        }

    @Test
    fun `with location allowed and no store saved nearby, Finish asks to save the store, and Save links it to the list`() =
        runTest {
            locationProvider.access = LocationAccess.WHEN_IN_USE
            locationProvider.current = GeoPoint(51.5014, -0.1419)
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            runCurrent()
            // iOS refreshes the position as shopping starts (`refreshCurrentLocation`).
            assertEquals(1, locationProvider.fixesAsked)
            shop.vm.done()
            shop.vm.finish()
            runCurrent()

            assertTrue(shop.vm.state.value.savingStore)
            assertFalse(shop.vm.state.value.isFinished)
            // The summary stays under the question, as iOS's alert sits over it, and the notification stays ended.
            assertNotNull(shop.vm.state.value.summary)
            assertNull(shop.vm.liveState.value)

            // Save is off for a blank name.
            shop.vm.saveStore(" \n ")
            runCurrent()
            assertTrue(shop.vm.state.value.savingStore)

            locationProvider.current = GeoPoint(51.5016, -0.1420)
            shop.vm.saveStore("  Tesco Extra ")
            runCurrent()
            assertTrue(shop.vm.state.value.isFinished)
            assertFalse(shop.vm.state.value.savingStore)
            val saved = storeLocations.all().single()
            assertEquals("Tesco Extra", saved.name)
            assertEquals(groceries.id, saved.linkedListId)
            // A fresh position for the store, as iOS asks again on Save.
            assertEquals(51.5016, saved.latitude, 0.0)
            shop.vm.hidden()
        }

    @Test
    fun `Not Now closes shopping mode, and nothing is asked without access or near a saved store`() =
        runTest {
            locationProvider.access = LocationAccess.ALWAYS
            locationProvider.current = GeoPoint(51.5014, -0.1419)
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            shop.vm.done()
            shop.vm.finish()
            runCurrent()
            assertTrue(shop.vm.state.value.savingStore)
            shop.vm.notNow()
            runCurrent()
            assertTrue(shop.vm.state.value.isFinished)
            assertTrue(storeLocations.all().isEmpty())
            shop.vm.hidden()

            // A store saved 100 m away: nothing asked.
            storeLocations.add(StoreLocation(name = "Tesco Extra", latitude = 51.5014 + 100.0 / 111_200.0, longitude = -0.1419))
            val again = shop.again()
            runCurrent()
            again.shown()
            again.done()
            again.finish()
            runCurrent()
            assertTrue(again.state.value.isFinished)
            assertFalse(again.state.value.savingStore)
            again.hidden()
        }

    @Test
    fun `without location access Finish just closes`() =
        runTest {
            locationProvider.access = LocationAccess.DENIED
            locationProvider.last = GeoPoint(51.5014, -0.1419)
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            shop.vm.done()
            shop.vm.finish()
            runCurrent()
            assertTrue(shop.vm.state.value.isFinished)
            assertFalse(shop.vm.state.value.savingStore)
            assertEquals(0, locationProvider.fixesAsked)
            shop.vm.hidden()
        }

    @Test
    fun `the route counts an aisle once while it's shopped, and again when the shop comes back to it`() =
        runTest {
            val apples = ListItem(id = id(14), name = "Apples", category = AisleCategory.PRODUCE, sortOrder = 4, createdAt = t0)
            val yogurt = ListItem(id = id(15), name = "Yogurt", category = AisleCategory.DAIRY, sortOrder = 5, createdAt = t0)
            val shop = shop { it.insertList(groceries, listOf(milk, bananas, apples, yogurt)) }
            // Produce twice in a row, then dairy, then back to produce… and an item collected, uncollected, collected.
            for (item in listOf(bananas, apples, milk, yogurt)) {
                shop.vm.collect(item.id)
                runCurrent()
            }
            shop.vm.uncollect(apples.id)
            runCurrent()
            shop.vm.collect(apples.id)
            runCurrent()
            shop.vm.finish()
            runCurrent()
            val path =
                shop.db
                    .aisleMemoryDao()
                    .paths("groceries")
                    .single()
                    .toDomain()
            assertEquals(listOf("produce", "dairy", "produce"), path.categorySequence)
        }

    @Test
    fun `a shop through one aisle teaches no route`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.collect(milk.id)
            runCurrent()
            shop.vm.finish()
            runCurrent()
            assertTrue(shop.vm.state.value.isFinished)
            assertTrue(
                shop.db
                    .aisleMemoryDao()
                    .paths("groceries")
                    .isEmpty(),
            )
        }

    @Test
    fun `Finish on a permanent list keeps the trip in the archive and clears what was collected`() =
        runTest {
            val weekly = groceries.copy(isPermanent = true)
            val shop = shop(weekly) { it.insertList(weekly, shopItems) }
            shop.vm.collect(milk.id)
            runCurrent()
            shop.vm.done()
            runCurrent()
            assertTrue(
                shop.vm.state.value.summary!!
                    .clearsCollected,
            )

            shop.vm.finish(Locale.UK)
            runCurrent()

            assertTrue(shop.vm.state.value.isFinished)
            assertEquals(
                listOf("Sourdough", "Bananas"),
                shop.store
                    .items(weekly.key)
                    .sortedBy { it.sortOrder }
                    .map { it.name },
            )
            val archive =
                shop.db
                    .clearListDao()
                    .allLists()
                    .single { it.isArchived }
                    .toDomain()
            assertEquals("Groceries · 28 Oct 2026", archive.name)
            assertEquals("Completed", archive.archiveReason)
            assertEquals(
                setOf("Milk", "Eggs"),
                shop.store
                    .items(archive.key)
                    .map { it.name }
                    .toSet(),
            )
        }

    @Test
    fun `three trips teach the store's route, and the next shop follows it`() =
        runTest {
            val shop = shop { it.insertList(groceries, listOf(milk, bread, bananas)) }
            val viewModels = listOf(shop.vm, shop.again(), shop.again())
            for (vm in viewModels) {
                runCurrent()
                // Dairy, then the bakery, then produce: the default order the other way round.
                for (item in listOf(milk, bread, bananas)) {
                    vm.collect(item.id)
                    runCurrent()
                }
                vm.finish()
                runCurrent()
                assertTrue(vm.state.value.isFinished)
                for (item in listOf(milk, bread, bananas)) shop.repository.setChecked(groceries, item.id, checked = false)
                runCurrent()
            }

            val learned = shop.routes.learnedLayout("Groceries")!!
            assertEquals(3, learned.tripCount)
            val next = shop.again()
            runCurrent()
            val content = checkNotNull(next.state.value.content)
            assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BAKERY, AisleCategory.PRODUCE), content.sections.map { it.category })
            assertTrue(content.showsLearnedRoute)
        }

    // Shared lists: presence and "Tell everyone"

    @Test
    fun `on a shared list shopping mode holds the channel and shows Sam shopping, until it goes`() =
        runTest {
            serverHas(shared)
            val shop = shop(shared) { it.insertList(shared, shopItems) }
            assertTrue(events(shared).isEmpty())

            shop.vm.shown()
            runCurrent()
            assertEquals("phx_join", events(shared).first())
            acceptJoin(shared)
            val shopping = presence(shared).last()
            assertEquals(JsonPrimitive("Sam"), shopping["name"])
            assertEquals(JsonPrimitive(true), shopping["shopping"])
            assertEquals(JsonPrimitive(account), shopping["user_id"])

            shop.vm.hidden()
            runCurrent()
            assertEquals(JsonPrimitive(false), presence(shared).last()["shopping"])
            assertEquals("phx_leave", events(shared).last())
        }

    @Test
    fun `shopping mode over the list's own screen leaves the channel to it, no longer shopping`() =
        runTest {
            serverHas(shared)
            val shop = shop(shared) { it.insertList(shared, shopItems) }
            // The list's screen holds the channel already (ListDetailViewModel.shown).
            shop.engine.subscribe(shared)
            runCurrent()
            acceptJoin(shared)

            shop.vm.shown()
            runCurrent()
            assertEquals(JsonPrimitive(true), presence(shared).last()["shopping"])
            assertEquals(1, events(shared).count { it == "phx_join" })

            shop.vm.hidden()
            runCurrent()
            assertEquals(JsonPrimitive(false), presence(shared).last()["shopping"])
            assertFalse("phx_leave" in events(shared))
        }

    @Test
    fun `a personal list says nothing to anyone`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            runCurrent()
            shop.vm.tellEveryone()
            runCurrent()
            shop.vm.hidden()
            runCurrent()
            assertTrue(sent.isEmpty())
            assertTrue(alertsHost.notified.isEmpty())
            assertFalse(shop.content.offersTellEveryone)
        }

    @Test
    fun `Tell everyone tells the list's other members at once, then says everyone knows`() =
        runTest {
            serverHas(shared)
            val shop = shop(shared) { it.insertList(shared, shopItems) }
            assertTrue(shop.content.offersTellEveryone)

            // While it's on its way it shows as done, and a second tap sends nothing more.
            val answer = CompletableDeferred<Unit>()
            alertsHost.hold = answer
            shop.vm.tellEveryone()
            runCurrent()
            assertTrue(shop.vm.state.value.tellingEveryone)
            assertFalse(shop.vm.state.value.toldEveryone)
            shop.vm.tellEveryone()
            answer.complete(Unit)
            runCurrent()

            assertEquals(listOf(shared.id to ListAlertKind.SHOPPING), alertsHost.notified)
            assertTrue(shop.vm.state.value.toldEveryone)
            assertFalse(shop.vm.state.value.tellingEveryone)
            // Done: tapping it again sends nothing.
            shop.vm.tellEveryone()
            runCurrent()
            assertEquals(1, alertsHost.notified.size)
        }

    @Test
    fun `a Tell everyone that failed can be tried again, and one sent moments ago counts as told`() =
        runTest {
            serverHas(shared)
            val shop = shop(shared) { it.insertList(shared, shopItems) }

            alertsHost.reply = { throw IOException("offline") }
            shop.vm.tellEveryone()
            runCurrent()
            assertFalse(shop.vm.state.value.toldEveryone)

            alertsHost.reply = { NotifyReply(403, "") }
            shop.vm.tellEveryone()
            runCurrent()
            assertFalse(shop.vm.state.value.toldEveryone)

            alertsHost.reply = { NotifyReply(429, """{"retryAfter":120}""") }
            shop.vm.tellEveryone()
            runCurrent()
            assertTrue(shop.vm.state.value.toldEveryone)
            assertEquals(3, alertsHost.notified.size)
        }

    @Test
    fun `a viewer isn't offered Tell everyone and can't send it`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            serverHas(viewer)
            val shop = shop(viewer) { it.insertList(viewer, shopItems) }
            assertFalse(shop.content.offersTellEveryone)
            shop.vm.tellEveryone()
            runCurrent()
            assertTrue(alertsHost.notified.isEmpty())
        }

    // The ongoing notification (M10c draws it)

    @Test
    fun `the ongoing notification follows the shop, and rests while the summary is up`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            assertNotNull(shop.vm.liveState.value)
            val start = shop.vm.liveState.value!!
            assertEquals(1, start.checkedCount)
            assertEquals(4, start.totalItems)
            assertEquals("${AisleCategory.PRODUCE.emoji} ${AisleCategory.PRODUCE.displayName}", start.currentAisle)
            assertEquals(listOf("Bananas"), start.currentAisleItems?.map { it.name })

            shop.vm.collect(bananas.id)
            runCurrent()
            // The row still flashes on screen, but the notification moves on at once.
            val moved = shop.vm.liveState.value!!
            assertEquals(2, moved.checkedCount)
            assertEquals(listOf("Sourdough"), moved.currentAisleItems?.map { it.name })
            assertEquals(
                listOf(bread.id.toString().uppercase() to groceries.id.toString().uppercase()),
                moved.currentAisleItems?.map { it.id to it.listId },
            )

            shop.vm.done()
            runCurrent()
            assertNull(shop.vm.liveState.value)
            shop.vm.keepShopping()
            runCurrent()
            assertEquals(
                2,
                shop.vm.liveState.value
                    ?.checkedCount,
            )
        }

    // The Start Shopping sheet

    @Test
    fun `the Start Shopping sheet offers what's still to get, not to a viewer, and closes when the list goes`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            val sheet = StartShoppingViewModel(groceries.id, shop.store, shop.engine, shop.auth)
            runCurrent()
            assertEquals(
                "Groceries",
                sheet.state.value.list
                    ?.name,
            )
            assertEquals(3, sheet.state.value.uncheckedCount)
            assertTrue(sheet.state.value.canStartSolo)

            for (item in listOf(milk, bread, bananas)) shop.repository.setChecked(groceries, item.id, checked = true)
            runCurrent()
            assertEquals(0, sheet.state.value.uncheckedCount)
            assertFalse(sheet.state.value.canStartSolo)

            shop.store.edit(groceries.key) { deleteList() }
            runCurrent()
            assertTrue(sheet.state.value.isGone)

            val viewer = shared.copy(shareRole = ShareRole.VIEWER, id = UUID.randomUUID())
            shop.store.insertList(viewer, listOf(milk.copy(id = UUID.randomUUID())))
            val viewing = StartShoppingViewModel(viewer.id, shop.store, shop.engine, shop.auth)
            runCurrent()
            assertEquals(1, viewing.state.value.uncheckedCount)
            assertFalse(viewing.state.value.canStartSolo)
        }

    /**
     * The archive's day is the phone's, not the (UTC) clock's: 18:30 UTC on 28 October is already 29 October in Auckland. The
     * clock's zone is UTC, so reading it names the 28th.
     */
    @Test
    fun `the archived trip is dated in the phone's zone, not the clock's`() =
        runTest {
            phoneZone = ZoneId.of("Pacific/Auckland")
            val weekly = groceries.copy(isPermanent = true)
            val shop = shop(weekly) { it.insertList(weekly, shopItems) }
            shop.vm.collect(milk.id)
            runCurrent()
            shop.vm.done()
            runCurrent()
            shop.vm.finish(Locale.UK)
            runCurrent()
            val archive =
                shop.db
                    .clearListDao()
                    .allLists()
                    .single { it.isArchived }
                    .toDomain()
            assertEquals("Groceries · 29 Oct 2026", archive.name)
        }
}
