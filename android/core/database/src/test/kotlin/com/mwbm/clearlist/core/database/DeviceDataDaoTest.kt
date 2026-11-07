package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.UNICODE_NAME
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.CustomEmojiMapping
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.UserCustomItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.StoreLocation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** The device-only models with a single table each: round trips, the orders their screens use, and change emissions. */
@RunWith(AndroidJUnit4::class)
class DeviceDataDaoTest : DatabaseTest() {
    @Test
    fun `loyalty cards keep every field and come newest first`() =
        runTest {
            val dao = db.loyaltyCardDao()
            val full =
                LoyaltyCard(
                    id = id(1),
                    cardName = "Nectar ✨",
                    storeName = "Sainsbury's",
                    cardNumber = "9826 3000 1234 5678",
                    cardBarcode = "98263000123456789",
                    barcodeFormat = "code128",
                    accentColorHex = "#6A0DAD",
                    emoji = "🟣",
                    pointsName = "Nectar Points",
                    pointsPerPound = 10_000.0,
                    pointValue = 0.5,
                    createdAt = T0,
                )
            val bare = LoyaltyCard(id = id(2), cardName = "", storeName = "", createdAt = T0.plusSeconds(1))
            dao.upsert(full.toEntity())
            dao.upsert(bare.toEntity())

            assertEquals(full, dao.card(id(1))?.toDomain())
            assertEquals(bare, dao.card(id(2))?.toDomain())
            dao.observeAll().test {
                assertEquals(listOf(id(2), id(1)), awaitItem().map { it.id })
                dao.delete(id(2))
                assertEquals(listOf(id(1)), awaitItem().map { it.id })
            }
        }

    @Test
    fun `household members keep every field and come oldest first, with every You row findable`() =
        runTest {
            val dao = db.householdMemberDao()
            val you = HouseholdMember(id = id(2), name = "You", isCurrentUser = true, createdAt = T0)
            val zoe = HouseholdMember(id = id(1), name = "Zoë 👩‍🍳", emoji = "👩", colorHex = "#FF6B6B", createdAt = T0.plusSeconds(1))
            val laterYou = you.copy(id = id(3), createdAt = T0.plusSeconds(2))
            listOf(laterYou, zoe, you).forEach { dao.upsert(it.toEntity()) }

            assertEquals(listOf(you, zoe, laterYou), dao.all().map { it.toDomain() })
            assertEquals(listOf(you, laterYou), dao.currentUsers().map { it.toDomain() })
            assertEquals(you, HouseholdMember.currentUserSurvivor(dao.currentUsers().map { it.toDomain() }))
        }

    @Test
    fun `learned items keep every field and come most used first for their list type`() =
        runTest {
            val dao = db.userCustomItemDao()
            val often =
                UserCustomItem(
                    id = id(1).toString(),
                    name = "Oat milk 🥛",
                    emoji = "🥛",
                    category = AisleCategory.DAIRY,
                    listType = ListType.GROCERY,
                    useCount = Int.MAX_VALUE,
                    lastUsedAt = T0,
                    createdAt = T0.minusSeconds(1),
                )
            val rarely = often.copy(id = id(2).toString(), name = "Kombucha", useCount = 2)
            val packing = often.copy(id = id(3).toString(), name = "Passport", listType = ListType.PACKING)
            listOf(rarely, packing, often).forEach { dao.upsert(it.toEntity()) }

            dao.observeForListType(ListType.GROCERY.raw).test {
                assertEquals(listOf(often, rarely), awaitItem().map { it.toDomain() })
            }
            assertEquals(3, dao.all().size)
        }

    @Test
    fun `detected trips keep every field and pending ones come soonest first`() =
        runTest {
            val dao = db.detectedTripDao()
            val full =
                DetectedTrip(
                    id = id(1),
                    destination = "Reykjavík 🇮🇸",
                    startDate = T0.plusSeconds(86_400 * 3L),
                    endDate = T0.plusSeconds(86_400 * 10L),
                    tripTypeRaw = "Road trip",
                    weatherCategoryRaw = "arctic",
                    source = "shareSheet",
                    calendarEventId = "EK:1234",
                    isDismissed = false,
                    isConvertedToList = false,
                    convertedListId = id(9),
                    detectedAt = T0,
                    rawText = UNICODE_NAME,
                )
            val sooner = DetectedTrip(id = id(2), destination = "", startDate = T0, endDate = T0, detectedAt = T0)
            val dismissed = sooner.copy(id = id(3), isDismissed = true)
            listOf(full, sooner, dismissed).forEach { dao.upsert(it.toEntity()) }

            dao.observePending().test {
                assertEquals(listOf(sooner, full), awaitItem().map { it.toDomain() })
                dao.upsert(full.copy(isConvertedToList = true).toEntity())
                assertEquals(listOf(sooner), awaitItem().map { it.toDomain() })
            }
            assertEquals(listOf(id(1)), dao.forCalendarEvent("EK:1234").map { it.id })
        }

    @Test
    fun `emoji mappings keep every field, come newest first and can be forgotten by name`() =
        runTest {
            val dao = db.customEmojiMappingDao()
            val older = CustomEmojiMapping(id = id(1), itemName = "jalapeño", emoji = "🌶️", updatedAt = T0)
            val newer = CustomEmojiMapping(id = id(2), itemName = "bread", emoji = "🥖", updatedAt = T0.plusSeconds(1))
            dao.upsert(older.toEntity())
            dao.upsert(newer.toEntity())

            assertEquals(listOf(newer, older), dao.all().map { it.toDomain() })
            dao.observeAll().test {
                awaitItem()
                assertEquals(1, dao.deleteForItemName("jalapeño"))
                assertEquals(listOf(newer), awaitItem().map { it.toDomain() })
            }
            dao.upsert(CustomEmojiMappingEntity(id = id(3), updatedAt = T0))
            assertEquals("", dao.all().last().emoji)
        }

    @Test
    fun `store locations keep every field and come most recently visited first, never-visited last`() =
        runTest {
            val dao = db.storeLocationDao()
            val visited =
                StoreLocation(
                    id = id(1),
                    name = "Tesco Extra — Kingston",
                    latitude = 51.41234567890123,
                    longitude = -0.30123456789012,
                    radius = 150.5,
                    linkedListId = id(9),
                    createdAt = T0,
                    lastVisitedAt = T0.plusSeconds(10),
                )
            val never = StoreLocation(id = id(2), name = "Aldi", latitude = 0.0, longitude = 0.0, createdAt = T0)
            val earlier = visited.copy(id = id(3), lastVisitedAt = T0)
            listOf(never, earlier, visited).forEach { dao.upsert(it.toEntity()) }

            assertEquals(listOf(visited, earlier, never), dao.all().map { it.toDomain() })

            assertEquals(1, dao.markVisited(id(2), T0.plusSeconds(20)))
            dao.observeAll().test {
                assertEquals(listOf(id(2), id(1), id(3)), awaitItem().map { it.id })
            }
            dao.delete(id(2))
            assertNull(dao.store(id(2)))
        }

    @Test
    fun `purchase records keep every field and come newest first`() =
        runTest {
            val dao = db.purchaseHistoryDao()
            val checkOff =
                PurchaseRecord(
                    id = id(1),
                    itemName = "crème fraîche",
                    quantity = 0.30000000000000004,
                    unit = "ml",
                    purchasedAt = T0,
                    storeName = "Waitrose",
                    listName = "Weekly shop 🛒",
                    emoji = "🥛",
                    category = "dairy",
                )
            val legacyReceiptRow =
                PurchaseRecord(id = id(2), itemName = "crème fraîche", quantity = 1.0, unit = "each", purchasedAt = T0.plusSeconds(1))
            dao.upsert(checkOff.toEntity())
            dao.upsert(legacyReceiptRow.toEntity())
            dao.upsert(PurchaseRecord(id = id(3), itemName = "bread", quantity = 1.0, unit = "each", purchasedAt = T0).toEntity())

            assertEquals(listOf(legacyReceiptRow, checkOff), dao.records("crème fraîche").map { it.toDomain() })
            dao.observeAll().test {
                assertEquals(3, awaitItem().size)
                dao.delete(id(1))
                assertEquals(listOf(id(2), id(3)), awaitItem().map { it.id })
            }
        }
}
