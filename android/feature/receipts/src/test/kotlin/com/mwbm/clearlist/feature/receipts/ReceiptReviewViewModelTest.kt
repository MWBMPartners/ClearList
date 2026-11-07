package com.mwbm.clearlist.feature.receipts

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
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
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs

/**
 * The review screen (iOS `ReceiptReviewView`) over Room, the repository and the real sync engine: how it opens (the
 * price alert from the six-month medians on this device, the card and shopper suggested), edits, Save Receipt (the
 * receipt and its lines stored, its calories estimated after), and checking items off the list the scan came from or
 * the permanent grocery list, personal or shared, as a tap in the list would.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ReceiptReviewViewModelTest : ReviewTestBase() {
    private val milk get() = ReviewSamples.tesco.items[0]
    private val eggs get() = ReviewSamples.tesco.items[2]
    private val bananas get() = ReviewSamples.tesco.items[3]

    /** A receipt from [daysAgo] days before now with [name] at [price]. */
    private fun past(
        n: Int,
        daysAgo: Long,
        name: String,
        price: Double,
    ) = Receipt(
        id = id(700 + n),
        storeName = "Tesco",
        receiptDate = now.minusSeconds(daysAgo * 86_400),
        total = price,
        items = listOf(ReceiptItem(id = id(800 + n), name = name, normalizedName = ProductName.canonical(name), unitPrice = price)),
    )

    private suspend fun com.mwbm.clearlist.core.database.ClearlistDatabase.saveReceipts(vararg receipts: Receipt) {
        for (receipt in receipts) receiptDao().save(receipt.toEntity(), receipt.itemEntities())
    }

    /** The receipts the review saved: every one stored but those the test seeded ([past]). */
    private suspend fun Review.saved(): List<Receipt> {
        val seeded = (700..799).map(::id).toSet()
        return db
            .receiptDao()
            .newestReceipts(50)
            .map { it.toDomain() }
            .filter { it.id !in seeded }
    }

    private suspend fun Review.reviewed(): Receipt = saved().single()

    private suspend fun TestScope.saveAndSettle(review: Review) {
        review.vm.save()
        runCurrent()
    }

    // Opening

    @Test
    fun `it opens on the receipt as read, with its AI fallback note`() =
        runTest {
            val review = review(aiFallbackMessage = ReviewSamples.LIMIT_MESSAGE)
            val state = review.state
            assertEquals("Tesco", state.form.storeName)
            assertEquals(ReviewSamples.read, state.form.receiptDate)
            assertEquals("Contactless", state.form.paymentMethod)
            assertEquals(ReviewSamples.tesco.items.map { it.id }, state.form.items.map { it.id })
            assertEquals("11.50", state.form.totalText)
            assertEquals(ReviewSamples.LIMIT_MESSAGE, state.aiFallbackMessage)
            assertEquals(1, state.form.reviewCount)
            assertFalse(state.isSaving)
            assertNull(state.checkOff)
        }

    @Test
    fun `the price alert compares each line with its product's median over the last six months on this device`() =
        runTest {
            val review =
                review {
                    saveReceipts(
                        past(1, 10, "Semi Skimmed Milk", 1.20),
                        past(2, 40, "Semi Skimmed Milk", 1.10),
                        past(3, 60, "Semi Skimmed Milk", 1.30),
                        past(4, 20, "Free Range Eggs", 2.10),
                        past(5, 90, "Free Range Eggs", 2.10),
                        // Bread's price hardly moved, and cheddar was bought only once: no alert for either.
                        past(6, 5, "Sourdough Bread", 1.38),
                        past(7, 15, "Sourdough Bread", 1.40),
                        past(8, 5, "Mature Cheddar", 2.00),
                        // Older than six months: not part of the median.
                        past(9, 240, "Bananas", 0.50),
                        past(10, 250, "Bananas", 0.50),
                    )
                }
            val deltas = review.state.priceDeltas
            assertEquals(setOf(milk.id, eggs.id), deltas.keys)
            assertTrue(abs(deltas.getValue(milk.id) - (1.45 - 1.20) / 1.20 * 100) < 1e-9)
            assertTrue(abs(deltas.getValue(eggs.id) - (1.85 - 2.10) / 2.10 * 100) < 1e-9)
        }

    @Test
    fun `the card the store names and the household's current user are chosen as it opens`() =
        runTest {
            val clubcard = LoyaltyCard(id = id(60), cardName = "Clubcard", storeName = "Tesco", createdAt = t0)
            val nectar = LoyaltyCard(id = id(61), cardName = "Nectar", storeName = "Sainsbury's", createdAt = t0.minusSeconds(60))
            val me = HouseholdMember(id = id(62), name = "You", isCurrentUser = true, createdAt = t0)
            val jo = HouseholdMember(id = id(63), name = "Jo", createdAt = t0.minusSeconds(60))
            val review =
                review {
                    loyaltyCardDao().upsert(clubcard.toEntity())
                    loyaltyCardDao().upsert(nectar.toEntity())
                    householdMemberDao().upsert(me.toEntity())
                    householdMemberDao().upsert(jo.toEntity())
                }
            val state = review.state
            assertEquals(clubcard.id, state.form.loyaltyCardId)
            assertEquals(me.id, state.form.householdMemberId)
            assertEquals(listOf(nectar.id, clubcard.id), state.loyaltyCards.map { it.id })
            assertEquals(listOf(jo.id, me.id), state.householdMembers.map { it.id })
        }

    // Editing

    @Test
    fun `edits reach the screen as they're made`() =
        runTest {
            val review = review()
            review.vm.toggleEditing(eggs.id)
            review.vm.increment(eggs.id)
            review.vm.setUnitPriceText(eggs.id, "2.00")
            review.vm.rename(bananas.id, "Bananas")
            review.vm.verify(bananas.id)
            review.vm.setStoreName("Tesco Express")
            review.vm.setPaymentMethod("Card")
            review.vm.setDay(LocalDate.of(2026, 10, 27))
            review.vm.addMissingItem()
            runCurrent()
            val form = review.state.form
            val edited = form.items.first { it.id == eggs.id }
            assertEquals(listOf(3, 2.0, 6.0), listOf(edited.quantity, edited.unitPrice, edited.totalPrice))
            assertTrue(form.items.first { it.id == bananas.id }.isVerified)
            assertEquals("Tesco Express", form.storeName)
            assertEquals("Card", form.paymentMethod)
            assertEquals(Instant.parse("2026-10-27T12:00:00Z"), form.receiptDate)
            assertEquals(form.items.last().id, form.editingItemId)
            assertEquals(0, form.reviewCount)
        }

    // Saving

    @Test
    fun `Save Receipt stores what was reviewed, and with nothing to check off the review closes`() =
        runTest {
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            runCurrent()
            val review = review()
            review.vm.setCategory(milk.id, AisleCategory.DAIRY)
            review.vm.markAllVerified()
            saveAndSettle(review)

            val saved = review.reviewed()
            assertEquals("Tesco", saved.storeName)
            assertEquals(ReviewSamples.read, saved.receiptDate)
            assertEquals(11.50, saved.total, 0.0)
            assertEquals(11.50, saved.subtotal)
            assertEquals(1.92, saved.tax)
            assertEquals("EUR", saved.currency)
            assertEquals("Contactless", saved.paymentMethod)
            assertTrue(saved.isFullyVerified)
            assertEquals(now, saved.createdAt)
            assertEquals(
                ReviewSamples.tesco.items
                    .map { it.name }
                    .toSet(),
                saved.items.map { it.name }.toSet(),
            )
            assertEquals(
                ReviewSamples.tesco.items
                    .map { ProductName.canonical(it.name) }
                    .toSet(),
                saved.items.map { it.normalizedName }.toSet(),
            )
            assertEquals(AisleCategory.DAIRY, saved.items.first { it.name == milk.name }.category)
            // Nothing to check off (no permanent grocery list): the review closes.
            assertNull(review.state.checkOff)
            assertTrue(review.state.isFinished)
            assertTrue(review.state.isSaving)
        }

    @Test
    fun `Save Receipt saves once however often it's tapped`() =
        runTest {
            val review = review()
            review.vm.save()
            review.vm.save()
            runCurrent()
            review.vm.save()
            runCurrent()
            assertEquals(1, review.saved().size)
        }

    @Test
    fun `the receipt goes to the household's current user when nobody else was chosen`() =
        runTest {
            val me = HouseholdMember(id = id(62), name = "You", isCurrentUser = true, createdAt = t0)
            val jo = HouseholdMember(id = id(63), name = "Jo", createdAt = t0)
            val review =
                review {
                    householdMemberDao().upsert(me.toEntity())
                    householdMemberDao().upsert(jo.toEntity())
                }
            review.vm.setHouseholdMember(null)
            saveAndSettle(review)
            assertEquals(me.id, review.reviewed().householdMemberId)

            val other = review(ParsedReceipt(storeName = "Lidl", items = ReviewSamples.tesco.items.map { it.copy(id = UUID.randomUUID()) }))
            other.vm.setHouseholdMember(jo.id)
            saveAndSettle(other)
            assertEquals(jo.id, other.saved().single { it.storeName == "Lidl" }.householdMemberId)
        }

    @Test
    fun `after saving, the receipt's calories are estimated from its purchase lines`() =
        runTest {
            foods[ProductName.canonical("Semi Skimmed Milk")] = 46.0
            foods[ProductName.canonical("Free Range Eggs")] = 140.0
            val review = review()
            saveAndSettle(review)
            runCurrent()
            val saved = review.reviewed()
            // 200 g a unit: milk 46 × 2 × 1, eggs 140 × 2 × 2.
            assertEquals(92.0 + 560.0, saved.estimatedTotalCalories ?: 0.0, 1e-9)
            assertTrue(saved.nutritionDataAvailable)
            assertEquals(ReviewSamples.tesco.items.map { ProductName.canonical(it.name) }, asked)
        }

    // Checking off

    @Test
    fun `from Analytics, the permanent grocery list's matching items are offered, ticked and recorded as bought`() =
        runTest {
            val review = review { it.insertList(groceries, groceryItems) }
            saveAndSettle(review)
            // Milk and eggs; the bananas were collected already and the pasta isn't on the receipt.
            assertEquals(CheckOffPrompt(2, "Weekly Shop"), review.state.checkOff)
            assertFalse(review.state.isFinished)

            review.vm.checkOff()
            runCurrent()
            assertNull(review.state.checkOff)
            val items = review.store.items(groceries.key).associateBy { it.name }
            assertEquals(listOf(true, true, true, false), groceryItems.map { items.getValue(it.name).isChecked })
            assertEquals(now, items.getValue("Semi Skimmed Milk").checkedAt)
            // A personal list's ticks aren't signed.
            assertNull(items.getValue("Semi Skimmed Milk").checkedBy)
            assertEquals(now, review.store.list(groceries.key)?.updatedAt)
            assertEquals(
                setOf("semi skimmed milk", "free range eggs"),
                review.purchases
                    .all()
                    .map { it.itemName }
                    .toSet(),
            )
            assertTrue(review.state.isFinished)
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `Skip leaves the list as it was, and the receipt saved`() =
        runTest {
            val review = review { it.insertList(groceries, groceryItems) }
            saveAndSettle(review)
            review.vm.skipCheckOff()
            runCurrent()
            assertTrue(review.state.isFinished)
            assertNull(review.state.checkOff)
            assertEquals(
                listOf(false, false, true, false),
                review.store
                    .items(groceries.key)
                    .sortedBy { it.sortOrder }
                    .map { it.isChecked },
            )
            assertTrue(review.purchases.all().isEmpty())
            assertNotNull(review.reviewed())
        }

    @Test
    fun `a scan from a list checks off that list, and a list that isn't for groceries records no purchases`() =
        runTest {
            val review =
                review(targetListId = party.id) {
                    it.insertList(groceries, groceryItems)
                    it.insertList(party, partyItems)
                }
            saveAndSettle(review)
            assertEquals(CheckOffPrompt(1, "Party"), review.state.checkOff)
            review.vm.checkOff()
            runCurrent()
            assertTrue(
                review.store
                    .items(party.key)
                    .first { it.name == "Mature Cheddar" }
                    .isChecked,
            )
            assertTrue(review.store.items(groceries.key).none { it.isChecked && it.name != "Bananas" })
            assertTrue(review.purchases.all().isEmpty())
        }

    @Test
    fun `a shared list's items are ticked as Sam and sent to the server at once`() =
        runTest {
            serverHas(shared)
            val review = review(targetListId = shared.id) { it.insertList(shared, sharedItems) }
            saveAndSettle(review)
            assertEquals(CheckOffPrompt(1, "Flat"), review.state.checkOff)
            review.vm.checkOff()
            runCurrent()
            val bread = review.store.items(shared.key).first { it.name == "Sourdough Bread" }
            assertTrue(bread.isChecked)
            assertEquals("Sam", bread.checkedBy)
            val (patched, tick) = backend.patches.single()
            assertEquals(bread.id, patched)
            assertEquals(JsonPrimitive(true), tick["is_checked"])
            assertEquals("Sam", tick.getValue("checked_by").jsonPrimitive.content)
            // A shared grocery list records the purchase on this device too, as iOS does.
            assertEquals(listOf("sourdough bread"), review.purchases.all().map { it.itemName })
        }

    @Test
    fun `a view-only list, or one that has gone, offers nothing and doesn't fall back to the grocery list`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            serverHas(viewer)
            val viewing =
                review(targetListId = viewer.id) {
                    it.insertList(viewer, sharedItems)
                    it.insertList(groceries, groceryItems)
                }
            saveAndSettle(viewing)
            assertNull(viewing.state.checkOff)
            assertTrue(viewing.state.isFinished)

            val gone = review(targetListId = id(99)) { it.insertList(groceries, groceryItems) }
            saveAndSettle(gone)
            assertNull(gone.state.checkOff)
            assertTrue(gone.state.isFinished)
            assertTrue(gone.store.items(groceries.key).none { it.isChecked && it.name != "Bananas" })
            assertTrue(backend.patches.isEmpty())
        }

    @Test
    fun `an item ticked meanwhile isn't ticked again`() =
        runTest {
            val review = review { it.insertList(groceries, groceryItems) }
            saveAndSettle(review)
            assertEquals(2, review.state.checkOff?.count)
            // Ticked on another screen before the alert's button: left as it was, not recorded twice.
            val milkRow = review.store.items(groceries.key).first { it.name == "Semi Skimmed Milk" }
            review.store.edit(groceries.key) { saveItem(milkRow.copy(isChecked = true, checkedAt = t0)) }
            review.vm.checkOff()
            runCurrent()
            assertEquals(
                t0,
                review.store
                    .items(groceries.key)
                    .first { it.name == "Semi Skimmed Milk" }
                    .checkedAt,
            )
            assertEquals(listOf("free range eggs"), review.purchases.all().map { it.itemName })
        }

    @Test
    fun `lines whose names match a list item by their printed name are checked off too`() =
        runTest {
            // The AI's generic key differs from the printed name; either matches (ReceiptParser.matchKeys).
            val line = ReviewSamples.line(7, "Pasta", 1, 0.90).copy(normalizedName = "fusilli")
            val review = review(ParsedReceipt(storeName = "Aldi", items = listOf(line))) { it.insertList(groceries, groceryItems) }
            saveAndSettle(review)
            assertEquals(CheckOffPrompt(1, "Weekly Shop"), review.state.checkOff)
        }
}
