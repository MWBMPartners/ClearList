package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.DateReminderStore
import com.mwbm.clearlist.core.data.forgetListData
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.ListItemEntity
import com.mwbm.clearlist.core.featureslogic.ItemDates
import com.mwbm.clearlist.core.featureslogic.ReminderSettings
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** iOS `ListLocalDataTests`: what is kept beside a list goes when the list does, whichever store removes it. */
@RunWith(AndroidJUnit4::class)
class ListRemovalTest {
    private val db = ClearlistDatabase.open(ApplicationProvider.getApplicationContext<Context>())
    private val prefs = InMemoryPreferenceStore()
    private val removed: ListRemoved = { list, items -> forgetListData(prefs, list, items) }

    @After
    fun close() = db.close()

    private fun keys(list: Int) =
        listOf("clearlist.listDetails.${id(list)}", "clearlist.listDetails.${id(list)}.sort", "clearlist.purpose.suggested.${id(list)}")

    private fun held(
        list: Int,
        item: Int,
    ): Int {
        val store = DateReminderStore(prefs)
        return keys(list).count { prefs.getString(it) != null } +
            listOf(store.settings(id(list)) != ReminderSettings()).count { it } +
            listOf(id(item).toString() in store.since).count { it } +
            store.ledger.keys.count { it.startsWith(ItemDates.prefix(id(item).toString())) }
    }

    private fun keep(
        list: Int,
        item: Int,
    ) {
        val store = DateReminderStore(prefs)
        keys(list).forEach { prefs.putString(it, "words") }
        store.set(ReminderSettings(on = true), id(list))
        store.since = store.since + (id(item).toString() to DateReminderStore.Since("m", 1))
        store.ledger = store.ledger + (ItemDates.prefix(id(item).toString()) + "d1.20270101.0" to 1L)
    }

    @Test
    fun `both stores forget a removed list, and an item still shown elsewhere keeps its own`() =
        runTest {
            val lists = (1..4).map { ClearListEntity(id = id(it), name = "List $it") }
            lists.forEach { db.clearListDao().upsert(it) }
            listOf(11 to 1, 12 to 2, 13 to 3).forEach { (item, list) ->
                db.listItemDao().upsert(ListItemEntity(id = id(item), accountScope = PERSONAL_SCOPE, listId = id(list), name = "i"))
            }
            // List 4 shows item 13.
            db.listItemDao().upsert(
                ListItemEntity(id = id(14), accountScope = PERSONAL_SCOPE, listId = id(4), name = "i", sameItemID = id(13)),
            )
            listOf(1 to 11, 2 to 12, 3 to 13).forEach { (list, item) -> keep(list, item) }

            RoomListStore(db, removed).edit(ListKey(id(1), null)) { deleteList() }
            assertEquals(listOf(0, 6), listOf(held(1, 11), held(2, 12)))
            RoomSharedListStore(db, removed).deleteList(id(2), PERSONAL_SCOPE)
            assertEquals(0, held(2, 12))
            RoomListStore(db, removed).edit(ListKey(id(3), null)) { deleteList() }
            // The list's four keys go; item 13's two stay while list 4 shows it.
            assertEquals(2, held(3, 13))
        }
}
