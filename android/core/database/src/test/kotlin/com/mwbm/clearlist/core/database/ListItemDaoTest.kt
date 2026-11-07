package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.LARGE_MONEY
import com.mwbm.clearlist.core.database.Fixtures.bareItem
import com.mwbm.clearlist.core.database.Fixtures.bareList
import com.mwbm.clearlist.core.database.Fixtures.fullItem
import com.mwbm.clearlist.core.database.Fixtures.fullList
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.ListItemEntity
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class ListItemDaoTest : DatabaseTest() {
    private val items get() = db.listItemDao()
    private val shared = fullList(id(1), ACCOUNT_A)
    private val personal = bareList(id(2))

    @Before
    fun saveLists() =
        runTest {
            db.clearListDao().upsertAll(listOf(shared.toEntity(), personal.toEntity()))
        }

    private suspend fun save(
        item: ListItem,
        listId: java.util.UUID = shared.id,
        scope: String = ACCOUNT_A,
    ) = items.upsert(item.toEntity(listId, scope))

    @Test
    fun `an item keeps every field`() =
        runTest {
            val item = fullItem()
            save(item)

            val stored = items.item(ACCOUNT_A, item.id)
            assertEquals(item, stored?.toDomain())
            assertEquals(shared.id, stored?.listId)
            assertEquals(0.30000000000000004, stored?.estimatedPrice)
        }

    /** Links on items (M1): `list_items.link`, version 2, kept code point for code point. */
    @Test
    fun `an item's link round-trips`() =
        runTest {
            val link = "https://example.com/café?q=1#frag"
            val item = bareItem().copy(link = link)
            save(item)

            assertEquals(link, items.item(ACCOUNT_A, item.id)?.link)
            assertEquals(item, items.item(ACCOUNT_A, item.id)?.toDomain())
            save(item.copy(link = null))
            assertNull(items.item(ACCOUNT_A, item.id)?.link)
        }

    @Test
    fun `an item keeps its empty fields`() =
        runTest {
            val item = bareItem()
            save(item, personal.id, PERSONAL_SCOPE)

            val stored = items.item(PERSONAL_SCOPE, item.id)
            assertEquals(item, stored?.toDomain())
            assertNull(stored?.extensionToggleSequencesJSON)
        }

    @Test
    fun `money and quantities come back bit for bit`() =
        runTest {
            val amounts = listOf(LARGE_MONEY, 10_000_000.0, -10_000_000.0, 0.01, Math.nextUp(1234.5), 1e-300, Double.MAX_VALUE)
            amounts.forEachIndexed { index, amount ->
                save(bareItem(id(100 + index)).copy(estimatedPrice = amount, quantity = amount))
            }

            amounts.forEachIndexed { index, amount ->
                val stored = items.item(ACCOUNT_A, id(100 + index))
                assertEquals(amount.toRawBits(), stored?.estimatedPrice?.toRawBits())
                assertEquals(amount.toRawBits(), stored?.quantity?.toRawBits())
            }
        }

    @Test
    fun `an unknown aisle reads as Other and toggle sequences are written as iOS writes them`() =
        runTest {
            items.upsert(
                ListItemEntity(
                    id = id(10),
                    accountScope = ACCOUNT_A,
                    listId = shared.id,
                    category = "aisleFromTheFuture",
                    extensionToggleSequencesJSON = """{"watch":4}""",
                ),
            )
            save(fullItem(id(11)).copy(extensionToggleSequences = mapOf("watch" to 7L)))

            val unknown = items.item(ACCOUNT_A, id(10))?.toDomain()
            assertEquals(AisleCategory.OTHER, unknown?.category)
            assertEquals(mapOf("watch" to 4L), unknown?.extensionToggleSequences)
            assertEquals("""{"watch":7}""", items.item(ACCOUNT_A, id(11))?.extensionToggleSequencesJSON)
        }

    @Test
    fun `the same item in two accounts' copies stays separate`() =
        runTest {
            db.clearListDao().upsert(fullList(shared.id, ACCOUNT_B).toEntity())
            save(bareItem(id(10)).copy(name = "A's"), shared.id, ACCOUNT_A)
            save(bareItem(id(10)).copy(name = "B's"), shared.id, ACCOUNT_B)

            save(bareItem(id(10)).copy(name = "A's, edited", isChecked = true), shared.id, ACCOUNT_A)
            assertEquals("B's", items.item(ACCOUNT_B, id(10))?.name)
            assertEquals(false, items.item(ACCOUNT_B, id(10))?.isChecked)

            assertEquals(1, items.delete(ACCOUNT_A, id(10)))
            assertNull(items.item(ACCOUNT_A, id(10)))
            assertNotNull(items.item(ACCOUNT_B, id(10)))
        }

    @Test
    fun `an item can't be saved onto a list that isn't stored`() =
        runTest {
            val failure = failureOf { save(bareItem(), listId = id(99)) }

            assertTrue(failure?.message.orEmpty(), failure?.message.orEmpty().contains("FOREIGN KEY"))
            assertNull(items.item(ACCOUNT_A, bareItem().id))
        }

    @Test
    fun `a list's items come in sort order`() =
        runTest {
            save(bareItem(id(10), sortOrder = 2))
            save(bareItem(id(11), sortOrder = 0))
            save(bareItem(id(12), sortOrder = 1))

            assertEquals(listOf(id(11), id(12), id(10)), items.items(ACCOUNT_A, shared.id).map { it.id })
        }

    @Test
    fun `a watched list's items emit on every change`() =
        runTest {
            items.observeItems(ACCOUNT_A, shared.id).test {
                assertEquals(emptyList<ListItemEntity>(), awaitItem())
                save(bareItem())
                assertEquals(listOf(false), awaitItem().map { it.isChecked })
                save(bareItem().withChecked(true, by = "Zoë", at = Instant.EPOCH))
                assertEquals(listOf("Zoë"), awaitItem().map { it.checkedBy })
                items.delete(ACCOUNT_A, bareItem().id)
                assertEquals(emptyList<ListItemEntity>(), awaitItem())
            }
        }

    @Test
    fun `home sees the items of the lists the account can see`() =
        runTest {
            db.clearListDao().upsert(fullList(id(3), ACCOUNT_B).toEntity())
            save(bareItem(id(10)).copy(name = "Shared with A"), shared.id, ACCOUNT_A)
            save(bareItem(id(11)).copy(name = "Personal"), personal.id, PERSONAL_SCOPE)
            save(bareItem(id(12)).copy(name = "Shared with B"), id(3), ACCOUNT_B)

            items.observeVisibleItems(ACCOUNT_A).test {
                assertEquals(setOf("Shared with A", "Personal"), awaitItem().map { it.name }.toSet())
            }
        }

    @Test
    fun `recording who added an item changes nothing else`() =
        runTest {
            val item = fullItem()
            save(item)

            assertEquals(1, items.setAddedBy(ACCOUNT_A, item.id, "Ana"))

            assertEquals(item.copy(addedBy = "Ana"), items.item(ACCOUNT_A, item.id)?.toDomain())
            assertEquals(0, items.setAddedBy(ACCOUNT_B, item.id, "Ana"))
        }

    @Test
    fun `an item's photo is kept apart, flagged on the list, and goes with the item`() =
        runTest {
            val photo = ByteArray(300_000) { (it % 251).toByte() }
            save(bareItem(id(10)))
            save(bareItem(id(11)))

            items.observeItemIdsWithPhotos(ACCOUNT_A, shared.id).test {
                assertEquals(emptyList<Any>(), awaitItem())
                items.upsertPhoto(ListItemPhotoEntity(ACCOUNT_A, id(10), photo))
                assertEquals(listOf(id(10)), awaitItem())
                items.delete(ACCOUNT_A, id(10))
                assertEquals(emptyList<Any>(), awaitItem())
            }
            assertNull(items.photo(ACCOUNT_A, id(10)))
        }

    @Test
    fun `a photo round-trips byte for byte and can be removed`() =
        runTest {
            val photo = ByteArray(1_000) { (it * 7).toByte() }
            save(bareItem())

            items.upsertPhoto(ListItemPhotoEntity(ACCOUNT_A, bareItem().id, photo))
            assertEquals(ListItemPhotoEntity(ACCOUNT_A, bareItem().id, photo.copyOf()), items.photo(ACCOUNT_A, bareItem().id))

            assertEquals(1, items.deletePhoto(ACCOUNT_A, bareItem().id))
            assertNull(items.photo(ACCOUNT_A, bareItem().id))
            assertNotNull(items.item(ACCOUNT_A, bareItem().id))
        }
}
