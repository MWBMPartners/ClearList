package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.RoomDatabase
import androidx.room3.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.ListItemEntity
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.database.entity.RecipeEntity
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A database file as a restore leaves it, opened the way the app opens it after one. */
@RunWith(AndroidJUnit4::class)
class RestoredSharedCopiesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()

    @After
    fun close() {
        opened.forEach { it.close() }
    }

    private fun open(vararg callbacks: RoomDatabase.Callback) = ClearlistDatabase.open(context, *callbacks).also { opened += it }

    private val purgeOnOpen =
        object : RoomDatabase.Callback() {
            override suspend fun onOpen(connection: SQLiteConnection) {
                RestoredSharedCopies.remove(connection)
            }
        }

    private val personal = ClearListEntity(id = id(1), name = "Groceries")
    private val sharedCopy =
        ClearListEntity(id = id(2), accountScope = ACCOUNT_A, name = "Flat", isSharedRemotely = true, shareRole = ShareRole.EDITOR.raw)
    private val ownCopy =
        ClearListEntity(id = id(3), accountScope = ACCOUNT_B, name = "Mine", isSharedRemotely = true, shareRole = ShareRole.OWNER.raw)

    /** Sharing ended before the backup: an archived, read-only copy that never syncs again. */
    private val ended =
        ClearListEntity(
            id = id(4),
            accountScope = ACCOUNT_A,
            name = "Old trip",
            isSharedRemotely = true,
            shareRole = ShareRole.REVOKED.raw,
            isArchived = true,
        )

    /** The same list as [sharedCopy], as account B's copy. */
    private val otherAccountsCopy = sharedCopy.copy(accountScope = ACCOUNT_B, shareRole = null)

    private fun item(
        n: Int,
        list: ClearListEntity,
    ) = ListItemEntity(id = id(n), accountScope = list.accountScope, listId = list.id, name = "item $n")

    private suspend fun ClearlistDatabase.seed() {
        listOf(personal, sharedCopy, ownCopy, ended, otherAccountsCopy).forEach { clearListDao().upsert(it) }
        listOf(item(11, personal), item(12, sharedCopy), item(13, ownCopy), item(14, ended), item(15, otherAccountsCopy))
            .forEach { listItemDao().upsert(it) }
        listItemDao().upsertPhoto(ListItemPhotoEntity(PERSONAL_SCOPE, id(11), byteArrayOf(1)))
        listItemDao().upsertPhoto(ListItemPhotoEntity(ACCOUNT_A, id(12), byteArrayOf(2)))
        listItemDao().upsertPhoto(ListItemPhotoEntity(ACCOUNT_A, id(14), byteArrayOf(4)))
        recipeDao().upsert(RecipeEntity(id = id(21), name = "Soup", listAccountScope = PERSONAL_SCOPE, listId = personal.id))
        recipeDao().upsert(RecipeEntity(id = id(22), name = "Curry", listAccountScope = ACCOUNT_A, listId = sharedCopy.id))
        recipeDao().upsert(RecipeEntity(id = id(23), name = "Bread"))
    }

    private suspend fun ClearlistDatabase.count(table: String): Long =
        useWriterConnection { transactor ->
            transactor.usePrepared("SELECT COUNT(*) FROM $table") { statement ->
                statement.step()
                statement.getLong(0)
            }
        }

    @Test
    fun `personal lists and ended shares stay, and every live shared copy goes with its items and photos`() =
        runTest {
            open().seed()
            opened.removeAt(0).close()

            val db = open(purgeOnOpen)
            val lists =
                db
                    .clearListDao()
                    .allLists()
                    .map { it.accountScope to it.id }
                    .toSet()
            assertEquals(setOf(PERSONAL_SCOPE to personal.id, ACCOUNT_A to ended.id), lists)
            assertNotNull(db.listItemDao().item(PERSONAL_SCOPE, id(11)))
            assertNotNull(db.listItemDao().item(ACCOUNT_A, id(14)))
            assertEquals(2L, db.count("list_items"))
            assertNotNull(db.listItemDao().photo(PERSONAL_SCOPE, id(11)))
            assertNotNull(db.listItemDao().photo(ACCOUNT_A, id(14)))
            assertNull(db.listItemDao().photo(ACCOUNT_A, id(12)))
            assertEquals(2L, db.count("list_item_photos"))
        }

    @Test
    fun `recipes imported into a dropped copy stay as standalone recipes`() =
        runTest {
            open().seed()
            opened.removeAt(0).close()

            val db = open(purgeOnOpen)
            val curry = db.recipeDao().recipe(id(22))
            assertNotNull(curry)
            assertNull(curry?.listAccountScope)
            assertNull(curry?.listId)
            assertEquals(personal.id, db.recipeDao().recipe(id(21))?.listId)
            assertEquals(3L, db.count("recipes"))
        }

    @Test
    fun `nothing is dropped when any part fails`() =
        runTest {
            val db = open()
            db.seed()
            db.useWriterConnection { transactor ->
                transactor.usePrepared("CREATE TRIGGER refuse BEFORE DELETE ON lists BEGIN SELECT RAISE(ABORT, 'refused'); END") {
                    it.step()
                }
            }
            opened.removeAt(0).close()

            val failure = runCatching { open(purgeOnOpen).clearListDao().allLists() }.exceptionOrNull()
            assertTrue("$failure", failure?.message.orEmpty().contains("refused"))
            opened.removeAt(0).close()

            val again = open()
            assertEquals(5, again.clearListDao().allLists().size)
            assertEquals(5L, again.count("list_items"))
            assertEquals(3L, again.count("list_item_photos"))
            assertEquals(ACCOUNT_A, again.recipeDao().recipe(id(22))?.listAccountScope)
        }

    @Test
    fun `an untouched database keeps everything`() =
        runTest {
            val db = open()
            db.seed()
            opened.removeAt(0).close()
            assertEquals(5, open().clearListDao().allLists().size)
        }
}
