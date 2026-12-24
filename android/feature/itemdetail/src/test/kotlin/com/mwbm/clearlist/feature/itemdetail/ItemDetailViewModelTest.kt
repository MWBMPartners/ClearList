package com.mwbm.clearlist.feature.itemdetail

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.BuiltInNames
import com.mwbm.clearlist.core.data.LinkPriceFetch
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.LinkPriceCheck
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.LinkPreviewOutcome
import com.mwbm.clearlist.core.network.ListShareMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Item Details on its view model, over Room and the real engine: each field stored and, on a shared list, sent as a
 * field patch after the pause (SYNC_SPEC §2.9), the stepper's steps and floor, the unit and aisle, price parsing,
 * notes and their server bound, the emoji remembered for the name, photos kept on this device, Delete, Purchase
 * Intelligence, a viewer's copy, and the item going while the sheet is open.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ItemDetailViewModelTest : ItemDetailTestBase() {
    private suspend fun Sheet.stored(id: UUID = milk.id): ListItem? = store.items(checkNotNull(state.list).key).firstOrNull { it.id == id }

    /** Lets the engine's 400 ms pause pass and its requests finish. */
    private fun TestScope.afterThePause() {
        advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
        runCurrent()
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content

    // Fields

    @Test
    fun `the sheet shows the item as stored, with its list, and nothing gone`() =
        runTest {
            val sheet = sheet()

            assertTrue(sheet.state.loaded)
            assertEquals("Milk", sheet.item.name)
            assertEquals(groceries.id, sheet.state.list?.id)
            assertFalse(sheet.state.isGone)
            assertFalse(sheet.state.isReadOnly)
            assertNull(sheet.state.shownEmoji)
            assertNull(sheet.state.photo)
            assertEquals("GBP", sheet.state.currencyCode)
        }

    @Test
    fun `each field is stored as it changes, and on a shared list sent as one field patch after the pause`() =
        runTest {
            val sheet = sheet(shared)

            sheet.vm.setName("Oat milk")
            sheet.vm.setUnit("L")
            sheet.vm.setCategory(AisleCategory.BEVERAGES)
            sheet.vm.setPriceText("1.85", Locale.UK)
            sheet.vm.setNotes("Barista")
            runCurrent()

            val stored = checkNotNull(sheet.stored())
            assertEquals("Oat milk", stored.name)
            assertEquals("L", stored.unit)
            assertEquals(AisleCategory.BEVERAGES, stored.category)
            assertEquals(1.85, stored.estimatedPrice!!, 0.0)
            assertEquals("Barista", stored.notes)
            assertEquals("Oat milk", sheet.item.name)
            assertTrue(backend.requests().isEmpty())

            afterThePause()
            val (patched, fields) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("name", "unit", "category", "price", "notes"), fields.keys)
            assertEquals("Oat milk", fields.text("name"))
            assertEquals("beverages", fields.text("category"))
            // Item Details doesn't move the list on Home (iOS leaves the list alone), and logs nothing in the feed.
            assertEquals(t0, sheet.store.list(shared.key)?.updatedAt)
            assertTrue(backend.activity.isEmpty())
        }

    @Test
    fun `the name is stored as typed, and one left empty is put back as it was when the sheet closes`() =
        runTest {
            val sheet = sheet()

            sheet.vm.setName("Mil")
            sheet.vm.setName("")
            runCurrent()
            assertEquals("", sheet.stored()?.name)

            sheet.vm.dismissed()
            runCurrent()
            assertEquals("Milk", sheet.stored()?.name)

            // A name that stands is left alone.
            sheet.vm.setName("Milk ")
            sheet.vm.dismissed()
            runCurrent()
            assertEquals("Milk ", sheet.stored()?.name)
        }

    @Test
    fun `the stepper adds and takes one, or half a kilo, pound or litre, to the hundredth and never below nothing`() =
        runTest {
            val sheet = sheet(others = listOf(flour))

            sheet.vm.increaseQuantity()
            sheet.vm.increaseQuantity()
            runCurrent()
            assertEquals(3.0, sheet.stored()?.quantity!!, 0.0)
            repeat(4) { sheet.vm.decreaseQuantity() }
            runCurrent()
            assertEquals(0.0, sheet.stored()?.quantity!!, 0.0)
            // At nothing, minus does nothing at all.
            sheet.vm.decreaseQuantity()
            runCurrent()
            assertEquals(0.0, sheet.stored()?.quantity!!, 0.0)

            sheet.vm.setUnit("kg")
            sheet.vm.increaseQuantity()
            runCurrent()
            assertEquals(0.5, sheet.stored()?.quantity!!, 0.0)
            // The step follows the unit as it is when the step is taken.
            sheet.vm.setUnit("pints")
            sheet.vm.increaseQuantity()
            runCurrent()
            assertEquals(1.5, sheet.stored()?.quantity!!, 0.0)
            assertEquals(1.5, sheet.stored(flour.id)?.quantity!!, 0.0)
        }

    /** M8i: iOS cuts the shared item it sends (`outgoingFields`), so its own copy holds the server's most too. */
    @Test
    fun `a huge amount on a shared list is cut to the server's bounds here as it is sent`() =
        runTest {
            val sheet = sheet(shared, milk.copy(quantity = 99_999.5))

            sheet.vm.increaseQuantity()
            runCurrent()
            assertEquals(100_000.0, sheet.stored()?.quantity!!, 0.0)
            afterThePause()
            assertEquals(
                100_000.0,
                backend.patches
                    .single()
                    .second
                    .text("quantity")!!
                    .toDouble(),
                0.0,
            )

            // Already at the server's most, one more changes and sends nothing.
            sheet.vm.increaseQuantity()
            runCurrent()
            assertEquals(100_000.0, sheet.stored()?.quantity!!, 0.0)
            afterThePause()
            assertEquals(listOf("patch"), backend.requests())
        }

    @Test
    fun `a price saved in Details on a linked row changes the item, not the row, and undo puts it back`() =
        runTest {
            val main = ListItem(id = id(40), name = "Milk", createdAt = t0)
            val sheet =
                sheet(groceries, milk.copy(sameItemId = main.id)) {
                    RoomListStore(this).insertList(ClearList(id = id(41), name = "Weekly", createdAt = t0), listOf(main))
                }

            suspend fun price() =
                sheet.store
                    .visibleItems(account)
                    .first()
                    .values
                    .flatten()
                    .single { it.id == main.id }
                    .estimatedPrice

            sheet.vm.saveDetail(
                DetailDraft(name = "Price", kind = "money", text = "4.50", currency = sheet.state.currencyCode),
                Locale.UK,
                BuiltInNames("Price", "Link", "Notes", "Due", "Place"),
            )
            runCurrent()
            assertEquals(4.5, price()!!, 0.0)
            assertNull(sheet.stored()?.estimatedPrice)

            sheet.vm.undoDetail()
            runCurrent()
            assertNull(price())
            assertNull(sheet.stored()?.estimatedPrice)
        }

    @Test
    fun `price parsing follows the locale, blank clears it with an explicit null, and anything else changes nothing`() =
        runTest {
            val sheet = sheet(shared, milk.copy(estimatedPrice = 1.2))

            sheet.vm.setPriceText("4,50", Locale.GERMANY)
            runCurrent()
            assertEquals(4.5, sheet.stored()?.estimatedPrice!!, 0.0)
            sheet.vm.setPriceText("-1", Locale.UK)
            sheet.vm.setPriceText("4.5.0", Locale.UK)
            sheet.vm.setPriceText("£3", Locale.UK)
            runCurrent()
            assertEquals(4.5, sheet.stored()?.estimatedPrice!!, 0.0)
            afterThePause()
            assertEquals(
                "4.5",
                backend.patches
                    .last()
                    .second
                    .text("price"),
            )

            sheet.vm.setPriceText("  ", Locale.UK)
            runCurrent()
            assertNull(sheet.stored()?.estimatedPrice)
            afterThePause()
            val cleared = backend.patches.last().second
            assertEquals(setOf("price"), cleared.keys)
            assertEquals(JsonNull, cleared["price"])
        }

    /** M8i: as iOS's `outgoingFields` cuts the shared item it sends, the note stored here is the one sent. */
    @Test
    fun `emptied notes are none, and a long note on a shared list is cut at the server's limit here as it is sent`() =
        runTest {
            val sheet = sheet(shared, milk.copy(notes = "Semi"))

            sheet.vm.setNotes("")
            runCurrent()
            assertNull(sheet.stored()?.notes)
            afterThePause()
            assertEquals(JsonNull, backend.patches.last().second["notes"])

            // 9,999 letters then a family emoji (5 scalars): the cut can't split it.
            val long = "a".repeat(ServerBounds.NOTES_LENGTH - 1) + "👨‍👩‍👧"
            sheet.vm.setNotes(long)
            runCurrent()
            assertEquals("a".repeat(ServerBounds.NOTES_LENGTH - 1), sheet.stored()?.notes)
            afterThePause()
            assertEquals(
                "a".repeat(ServerBounds.NOTES_LENGTH - 1),
                backend.patches
                    .last()
                    .second
                    .text("notes"),
            )
        }

    // Emoji

    @Test
    fun `a picked emoji is on the item and remembered for its name, so the same item gets it when added again`() =
        runTest {
            val sheet = sheet(shared)
            assertNull(sheet.state.shownEmoji)

            sheet.vm.setEmoji("🐄")
            runCurrent()

            assertEquals("🐄", sheet.stored()?.emoji)
            assertEquals("🐄", sheet.state.shownEmoji)
            val remembered = RoomRememberedEmoji(sheet.db).remembered()
            assertEquals(mapOf("milk" to "🐄"), remembered)
            // Any case, any spaces: a new "milk" gets the cow.
            assertEquals("🐄", EmojiMemory.listItemStyle("  MILK ", remembered).first)
            afterThePause()
            assertEquals(
                "🐄",
                backend.patches
                    .single()
                    .second
                    .text("emoji"),
            )

            // Picking again updates the one mapping.
            sheet.vm.setEmoji("🥛")
            runCurrent()
            assertEquals(
                1,
                sheet.db
                    .customEmojiMappingDao()
                    .all()
                    .size,
            )
            // The catalog's own emoji shows once a person chose it.
            assertEquals("🥛", sheet.state.shownEmoji)
        }

    /**
     * Port of StylesAndKindsUITests `testItemEmojiIsPickedRememberedAndForgotten`: items start without an emoji; one
     * picked is remembered for the name, so the same item added again (any case) gets it; removing it forgets it.
     */
    @Test
    fun `item emoji is picked, remembered and forgotten`() =
        runTest {
            val cake = ListItem(id = id(20), name = "Cake 1a2b", createdAt = t0)
            val first = sheet(item = cake)
            assertNull("New items have no emoji", first.state.shownEmoji)
            first.vm.setEmoji("🎂")
            runCurrent()
            assertEquals("The picked emoji is on the item", "🎂", first.state.shownEmoji)
            first.close()

            suspend fun add(name: String): ListItem {
                val remembered = RoomRememberedEmoji(first.db).remembered()
                return first.repository
                    .addItems(groceries) { list, items ->
                        listOfNotNull(ListAdd.newItem(name, list, items, remembered, emptyList(), smartSuggestions = false))
                    }.single()
            }
            val again = first.open(add("cake 1a2b").id)
            runCurrent()
            assertEquals("Remembered for the name", "🎂", again.state.shownEmoji)
            again.vm.removeEmoji()
            runCurrent()
            assertNull(again.state.shownEmoji)
            again.close()

            val third = first.open(add("CAKE 1A2B").id)
            runCurrent()
            assertNull("Removing it forgot it", third.state.shownEmoji)
            assertEquals("", third.item.emoji)
        }

    @Test
    fun `removing the emoji forgets it for the name and takes it off the item`() =
        runTest {
            val sheet =
                sheet(groceries, milk.copy(emoji = "🐄")) {
                    customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id = id(90), itemName = "milk", emoji = "🐄", updatedAt = t0))
                }
            assertEquals("🐄", sheet.state.shownEmoji)

            sheet.vm.removeEmoji()
            runCurrent()

            assertEquals("", sheet.stored()?.emoji)
            assertNull(sheet.state.shownEmoji)
            assertTrue(RoomRememberedEmoji(sheet.db).remembered().isEmpty())
        }

    @Test
    fun `an emoji picked while the name is emptied is remembered for the name the sheet opened with`() =
        runTest {
            val sheet = sheet()

            sheet.vm.setName("   ")
            sheet.vm.setEmoji("🍼")
            runCurrent()
            assertEquals(mapOf("milk" to "🍼"), RoomRememberedEmoji(sheet.db).remembered())

            sheet.vm.setName("Oat milk")
            sheet.vm.setEmoji("🌾")
            runCurrent()
            assertEquals("🌾", RoomRememberedEmoji(sheet.db).remembered()["oat milk"])
        }

    // Photos

    @Test
    fun `a picked photo is kept on this device, shown, and removed, and none of it is sent`() =
        runTest {
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 9)
            encoded = { jpeg }
            val sheet = sheet(shared)

            sheet.vm.addPhoto(Uri.parse("content://media/picker/0/1"))
            runCurrent()
            assertArrayEquals(jpeg, sheet.state.photo?.jpeg)
            assertArrayEquals(jpeg, sheet.store.observePhoto(shared.key, milk.id).first())
            assertEquals(setOf(milk.id), sheet.store.observeItemIdsWithPhotos(shared.key).first())

            sheet.vm.removePhoto()
            runCurrent()
            assertNull(sheet.state.photo)
            assertNull(sheet.store.observePhoto(shared.key, milk.id).first())
            afterThePause()
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `a photo that can't be read changes nothing`() =
        runTest {
            encoded = { null }
            val sheet = sheet()

            sheet.vm.addPhoto(Uri.parse("content://gone"))
            runCurrent()
            assertNull(sheet.state.photo)
        }

    // Delete, a viewer's copy, the item going

    @Test
    fun `Delete Item sends the deletion first, then the item is gone here and the sheet closes`() =
        runTest {
            val sheet = sheet(shared, others = listOf(flour))

            sheet.vm.delete()
            runCurrent()

            assertEquals(listOf("delete"), backend.requests())
            assertNull(sheet.stored(milk.id))
            assertNotNull(sheet.stored(flour.id))
            assertTrue(sheet.state.isGone)
            assertNull(sheet.state.item)
        }

    @Test
    fun `a viewer's copy shows the item but takes no change, and no emoji is remembered`() =
        runTest {
            val sheet = sheet(viewer)
            assertTrue(sheet.state.isReadOnly)

            sheet.vm.setName("Mine now")
            sheet.vm.increaseQuantity()
            sheet.vm.setNotes("Hello")
            sheet.vm.setEmoji("🐄")
            sheet.vm.addPhoto(Uri.parse("content://media/picker/0/1"))
            sheet.vm.delete()
            runCurrent()
            afterThePause()

            val stored = checkNotNull(sheet.stored())
            assertEquals(listOf("Milk", "", null), listOf(stored.name, stored.emoji, stored.notes))
            assertEquals(1.0, stored.quantity, 0.0)
            assertTrue(
                sheet.db
                    .customEmojiMappingDao()
                    .all()
                    .isEmpty(),
            )
            assertNull(sheet.state.photo)
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `an item deleted elsewhere while the sheet is open closes it`() =
        runTest {
            val sheet = sheet()
            assertFalse(sheet.state.isGone)

            sheet.repository.deleteItem(groceries, milk.id)
            runCurrent()

            assertTrue(sheet.state.isGone)
        }

    @Test
    fun `changes made just before the sheet closes are still saved`() =
        runTest {
            val sheet = sheet()

            sheet.vm.setNotes("Last word")
            sheet.vm.increaseQuantity()
            // The sheet's store is cleared as it closes (onCleared cancels the view model's scope).
            sheet.close()
            runCurrent()

            assertEquals("Last word", sheet.stored(milk.id)?.notes)
            assertEquals(2.0, sheet.stored(milk.id)?.quantity!!, 0.0)
        }

    // Purchase Intelligence

    @Test
    fun `Purchase Intelligence sums the receipts this item was on, and is hidden without any`() =
        runTest {
            val receipts =
                listOf(
                    Receipt(
                        id = id(500),
                        storeName = "Tesco",
                        receiptDate = now.minusSeconds(14 * 86_400),
                        total = 1.2,
                        items = listOf(ReceiptItem(id = id(600), name = "Milk", unitPrice = 1.2)),
                    ),
                    Receipt(
                        id = id(501),
                        storeName = "Aldi",
                        receiptDate = now.minusSeconds(7 * 86_400),
                        total = 1.0,
                        items = listOf(ReceiptItem(id = id(601), name = "Milk", unitPrice = 1.0)),
                    ),
                )
            val sheet = sheet { receipts.forEach { receiptDao().save(it.toEntity(), it.itemEntities()) } }

            val stats = checkNotNull(sheet.state.stats)
            assertEquals(2, stats.purchaseCount)
            assertEquals(1.1, stats.averagePrice, 1e-9)
            assertEquals(2.2, stats.totalSpend, 1e-9)
            assertEquals("Aldi", stats.cheapestStore)
            assertEquals(7.0, stats.averageDaysBetween!!, 1e-9)

            assertNull(sheet(item = flour).state.stats)
        }

    @Test
    fun `Purchase Intelligence counts days in the device's calendar, not in UTC`() =
        runTest {
            val zone = TimeZone.getDefault()
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
            try {
                // A week to the second across the end of British Summer Time (25 October 2026) is 6 days and 23
                // hours on a London phone, so 6 days as iOS's `Calendar.current.dateComponents([.day])` counts
                // them; in UTC it would be 7.
                val receipts =
                    listOf(
                        Receipt(
                            id = id(500),
                            storeName = "Tesco",
                            receiptDate = Instant.parse("2026-10-21T10:00:00Z"),
                            total = 1.2,
                            items = listOf(ReceiptItem(id = id(600), name = "Milk", unitPrice = 1.2)),
                        ),
                        Receipt(
                            id = id(501),
                            storeName = "Aldi",
                            receiptDate = Instant.parse("2026-10-28T10:00:00Z"),
                            total = 1.0,
                            items = listOf(ReceiptItem(id = id(601), name = "Milk", unitPrice = 1.0)),
                        ),
                    )
                val sheet = sheet { receipts.forEach { receiptDao().save(it.toEntity(), it.itemEntities()) } }

                assertEquals(6.0, checkNotNull(sheet.state.stats).averageDaysBetween!!, 1e-9)
            } finally {
                TimeZone.setDefault(zone)
            }
        }

    @Test
    fun `the price field's currency follows Settings`() =
        runTest {
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            val sheet = sheet()
            assertEquals("EUR", sheet.state.currencyCode)
        }

    // Who's getting it (M9a; iOS `canAssign ? everyone : []`, ViewsListDetailView.swift:423-426)

    @Test
    fun `a shared list's item can go to its members and the household, and goes at once with its feed entry`() =
        runTest {
            backend.members =
                listOf(
                    ListShareMember("row-me", shared.id.toString(), account, "editor", "Xavi"),
                    ListShareMember("row-jo", shared.id.toString(), "jo-id", "owner", "Jo"),
                )
            val sheet =
                sheet(shared) {
                    householdMemberDao().upsert(HouseholdMember(name = "Grandma", colorHex = "#FFCC00", createdAt = t0).toEntity())
                }
            sheet.engine.refreshMembers(shared.id)
            runCurrent()

            assertEquals(listOf("Xavi", "Jo", "Grandma"), sheet.state.people.map { it.name })
            assertTrue(
                sheet.state.people
                    .first()
                    .isMe,
            )

            sheet.vm.assign(sheet.state.people.single { it.name == "Jo" })
            runCurrent()
            assertEquals("Jo", sheet.stored()?.assignedTo)
            assertEquals("jo-id", sheet.stored()?.assignedToUserId)
            val patch = backend.patches.single().second
            assertEquals(setOf("assignee_id", "assignee_name"), patch.keys)
            assertEquals(Logged(ActivityAction.ASSIGNED, "Milk", "Jo"), backend.activity.last())

            sheet.vm.assign(null)
            runCurrent()
            assertNull(sheet.stored()?.assignedTo)
            assertEquals(JsonNull, backend.patches.last().second["assignee_name"])
        }

    @Test
    fun `with nobody to give it to, on a personal list, a template or a view-only copy, nothing is offered or changed`() =
        runTest {
            val personal = sheet()
            assertTrue(personal.state.people.isEmpty())
            personal.vm.assign(AssignablePerson("You", null, "#5856D6", isMe = true))
            runCurrent()
            assertNull(personal.stored()?.assignedTo)

            val template = sheet(groceries.copy(id = id(4), isTemplate = true))
            assertTrue(template.state.people.isEmpty())
            val viewOnly = sheet(viewer)
            assertTrue(viewOnly.state.people.isEmpty())
        }

    @Test
    fun `a personal list's item goes to the household once there's someone besides the user`() =
        runTest {
            val sheet =
                sheet {
                    householdMemberDao().upsert(HouseholdMember(id = id(90), name = "Sam", colorHex = "#FF6B6B", createdAt = t0).toEntity())
                }
            assertEquals(listOf("You", "Sam"), sheet.state.people.map { it.name })

            sheet.vm.assign(sheet.state.people.last())
            runCurrent()
            assertEquals("Sam", sheet.stored()?.assignedTo)
            assertTrue(backend.requests().isEmpty())
        }

    // The link price check (holiday plan M9e §2.4, §2.6, §4, §5; iOS LinkPriceTests)

    private val kettle = "https://example.com/kettle"
    private val mug = "https://example.com/mug"

    /** The design's baseline B: GBP 239.00 on [kettle], read at [t0]. */
    private val kettleBaseline = LinkPriceBaseline(23_900, "GBP", t0, LinkPriceBaseline.key(kettle))
    private val linked: ListItem get() = milk.copy(link = kettle)

    private fun answers(
        title: String = "Kettle",
        minor: Long? = 19_900,
        currency: String = "GBP",
    ) {
        linkFetch = { LinkPreviewOutcome.Preview(LinkPreview(title = title, price = minor?.let { LinkPreview.Price(it, currency) })) }
    }

    @Test
    fun `committing a link saves its first price once the preview loads`() =
        runTest {
            answers(minor = 23_900)
            val sheet = sheet()
            sheet.vm.setLink(kettle)
            runCurrent()
            assertEquals(kettleBaseline.copy(at = now), sheet.stored()?.linkPrice)
            // A page without a price saves none.
            answers(minor = null)
            sheet.vm.setLink(mug)
            runCurrent()
            assertNull(sheet.stored()?.linkPrice)
        }

    @Test
    fun `passive views never write a baseline`() =
        runTest {
            // Opening Item Details loads the preview (with a price), but the link wasn't committed by this sheet: no write.
            answers(minor = 23_900)
            val sheet = sheet(item = linked)
            runCurrent()
            assertEquals(listOf(kettle), linkAsked)
            assertEquals(
                23_900L,
                sheet.state.linkPreview
                    ?.price
                    ?.amountMinor,
            )
            assertNull(sheet.stored()?.linkPrice)
            assertNull(sheet.state.linkPrice?.baseline)
            // Nor does closing it, or a stale baseline on view: it is ignored and left as it is.
            val stale = kettleBaseline.copy(key = LinkPriceBaseline.key(mug))
            val old = sheet(item = linked.copy(linkPrice = stale))
            runCurrent()
            assertEquals(stale, old.stored()?.linkPrice)
            assertNull(old.state.linkPrice?.baseline)
        }

    /** The store answers at once and the link's preview is already loaded: both reach the view model while it is being made. */
    @Test
    fun `an item whose link is already loaded opens however fast the store answers`() =
        runTest {
            answers(minor = 23_900)
            val sheet = sheet(item = linked)
            val atOnce =
                object : ListStore by sheet.store {
                    override fun observeList(
                        id: UUID,
                        scope: String,
                    ): Flow<ClearList?> = flowOf(groceries)

                    override fun observeItems(key: ListKey): Flow<List<ListItem>> = flowOf(listOf(linked))
                }
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            val again = sheet.open(linked.id, from = atOnce)
            runCurrent()
            assertEquals(linked.name, again.item.name)
            assertNull(again.stored()?.linkPrice)
        }

    @Test
    fun `changing or removing the link clears the baseline`() =
        runTest {
            val sheet = sheet(item = linked.copy(linkPrice = kettleBaseline))
            assertEquals(kettleBaseline, sheet.state.linkPrice?.baseline)
            // The same link again changes nothing.
            sheet.vm.setLink(kettle)
            runCurrent()
            assertEquals(kettleBaseline, sheet.stored()?.linkPrice)
            // A different one clears it, in the same write as the link.
            sheet.vm.setLink(mug)
            runCurrent()
            assertEquals(mug, sheet.stored()?.link)
            assertNull(sheet.stored()?.linkPrice)

            val removed = sheet(item = linked.copy(linkPrice = kettleBaseline))
            removed.vm.setLink(null)
            runCurrent()
            assertNull(removed.stored()?.link)
            assertNull(removed.stored()?.linkPrice)
        }

    @Test
    fun `renaming keeps the baseline`() =
        runTest {
            val sheet = sheet(item = linked.copy(linkPrice = kettleBaseline))
            sheet.vm.setName("Mum's kettle")
            runCurrent()
            assertEquals("Mum's kettle", sheet.stored()?.name)
            assertEquals(kettleBaseline, sheet.stored()?.linkPrice)
            assertEquals(kettleBaseline, sheet.state.linkPrice?.baseline)
        }

    @Test
    fun `a check compares with the baseline and writes nothing`() =
        runTest {
            answers(minor = 19_900)
            val sheet = sheet(item = linked.copy(linkPrice = kettleBaseline))
            sheet.vm.checkPrice()
            runCurrent()
            val ui = checkNotNull(sheet.state.linkPrice)
            assertEquals(LinkPriceCheck.Comparison.Lower(4_000, kettleBaseline), ui.comparison)
            assertFalse(ui.startingPriceSaved)
            assertEquals(now.plusSeconds(60), ui.coolingDownUntil)
            assertEquals(kettleBaseline, sheet.stored()?.linkPrice)
            // Another currency is shown, never compared; the baseline stays.
            val euro = sheet(item = linked.copy(linkPrice = kettleBaseline))
            answers(minor = 22_900, currency = "EUR")
            euro.vm.checkPrice()
            runCurrent()
            assertEquals(LinkPriceCheck.Comparison.OtherCurrency(kettleBaseline), euro.state.linkPrice?.comparison)
            assertEquals(kettleBaseline, euro.stored()?.linkPrice)
        }

    @Test
    fun `a check saves the first price when none was saved`() =
        runTest {
            answers(minor = 19_900)
            val sheet = sheet(item = linked)
            assertNull(sheet.state.linkPrice?.baseline)
            sheet.vm.checkPrice()
            runCurrent()
            val saved = LinkPriceBaseline(19_900, "GBP", now, LinkPriceBaseline.key(kettle))
            assertEquals(saved, sheet.stored()?.linkPrice)
            // In this presentation the result reads as the saved sentence; it compares as the same from then on.
            val ui = checkNotNull(sheet.state.linkPrice)
            assertEquals(LinkPriceCheck.Comparison.Same(saved), ui.comparison)
            assertTrue(ui.startingPriceSaved)
            // Reopened, the last check outlives the sheet and no longer says it saved anything.
            sheet.close()
            val reopened = sheet.open(milk.id)
            runCurrent()
            assertEquals(LinkPriceCheck.Comparison.Same(saved), reopened.state.linkPrice?.comparison)
            assertFalse(reopened.state.linkPrice?.startingPriceSaved == true)
        }

    @Test
    fun `viewers check but never save`() =
        runTest {
            answers(minor = 19_900)
            val sheet = sheet(viewer, linked)
            sheet.vm.checkPrice()
            runCurrent()
            // The check is an ordinary request, answered and shown…
            assertEquals(kettle, linkAsked.last())
            assertEquals(LinkPriceCheck.Comparison.FirstPrice, sheet.state.linkPrice?.comparison)
            // …that writes nothing, and a viewer's commit never saves either.
            assertNull(sheet.stored()?.linkPrice)
            sheet.vm.setLink(mug)
            runCurrent()
            assertEquals(kettle, sheet.stored()?.link)
            assertNull(sheet.stored()?.linkPrice)

            // A sheet shown read-only (an archived trip's plan) on a list the person can edit: the same.
            val archived = sheet(item = linked)
            archived.vm.forceReadOnly = true
            archived.vm.checkPrice()
            runCurrent()
            assertEquals(LinkPriceCheck.Comparison.FirstPrice, archived.state.linkPrice?.comparison)
            assertNull(archived.stored()?.linkPrice)
        }

    @Test
    fun `a check never renames the item`() =
        runTest {
            answers(title = "A brand new title", minor = 19_900)
            val sheet = sheet(item = linked.copy(name = "Kettle"))
            sheet.vm.checkPrice()
            runCurrent()
            assertEquals(19_900L, sheet.stored()?.linkPrice?.amountMinor)
            assertEquals("Kettle", sheet.stored()?.name)
            assertEquals("A brand new title", sheet.state.linkPreview?.title)
        }

    @Test
    fun `the price block shows with a baseline or a way to check, and not otherwise`() =
        runTest {
            signedIn = false
            val signedOut = sheet(item = linked)
            assertNull(signedOut.state.linkPrice)
            val withBaseline = sheet(item = linked.copy(linkPrice = kettleBaseline))
            assertEquals(false, withBaseline.state.linkPrice?.canCheck)
            assertEquals(kettleBaseline, withBaseline.state.linkPrice?.baseline)
            signedIn = true
            assertNull(sheet().state.linkPrice)
            assertEquals(true, sheet(item = linked).state.linkPrice?.canCheck)
        }

    @Test
    fun `a failed check shows its answer and writes nothing`() =
        runTest {
            val sheet = sheet(item = linked.copy(linkPrice = kettleBaseline))
            // Unavailable (the default stub): a cooldown starts, no write.
            sheet.vm.checkPrice()
            runCurrent()
            val record = checkNotNull(sheet.state.linkPrice?.record)
            assertEquals(LinkPriceFetch.Unavailable, record.fetch)
            assertEquals(now.plusSeconds(60), sheet.state.linkPrice?.coolingDownUntil)
            assertNull(sheet.state.linkPrice?.comparison)
            assertEquals(kettleBaseline, sheet.stored()?.linkPrice)
            // Offline starts none.
            val offline = sheet(item = linked.copy(linkPrice = kettleBaseline))
            linkFetch = { LinkPreviewOutcome.Offline }
            offline.vm.checkPrice()
            runCurrent()
            assertEquals(
                LinkPriceFetch.Offline,
                offline.state.linkPrice
                    ?.record
                    ?.fetch,
            )
            assertNull(offline.state.linkPrice?.coolingDownUntil)
        }
}
