package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.Place
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * The migration harness. Each future schema version adds a test here that
 * builds the previous version from its exported schema, fills it, migrates it
 * with [ClearlistMigrations] and checks nothing was lost.
 */
@RunWith(AndroidJUnit4::class)
class ClearlistMigrationsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            context.getDatabasePath(ClearlistDatabase.FILE_NAME),
            AndroidSQLiteDriver(),
            ClearlistDatabase::class,
        )

    @Test
    fun `the exported version 1 schema is the schema the app opens`() =
        runTest {
            helper.createDatabase(1).close()

            helper.runMigrationsAndValidate(ClearlistDatabase.VERSION, ClearlistMigrations.all).close()
        }

    @Test
    fun `the app opens a version 1 database file and reads what it holds`() =
        runTest {
            helper.createDatabase(1).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Groceries', '🛒', 'grocery', '#34C759', " +
                        "0, 0, 1, 0, '2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                close()
            }

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))
                assertEquals("Groceries", list?.name)
                assertEquals(true, list?.isPermanent)
            } finally {
                db.close()
            }
        }

    /** Links on items (M1): version 2 adds `list_items.link`, null for every item that was there. */
    @Test
    fun `a version 1 database migrates to version 2 with its items and no links`() =
        runTest {
            helper.createDatabase(1).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(
                            1,
                        )}', '', 'Wedding gifts', '🎁', 'general', '#34C759', " +
                        "0, 0, 0, 0, '2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt) VALUES ('${id(10)}', '', '${id(1)}', 'Kettle', '', 1.0, 'each', 'other', 0, 0, 0, " +
                        "'2026-10-28T09:15:30.000000000Z')",
                )
                close()
            }

            helper.runMigrationsAndValidate(2, listOf(ClearlistMigrations.MIGRATION_1_2)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val item = db.listItemDao().item(PERSONAL_SCOPE, id(10))
                assertEquals("Kettle", item?.name)
                assertEquals(null, item?.link)
                db.listItemDao().upsert(item!!.copy(link = "https://example.com/kettle"))
                assertEquals("https://example.com/kettle", db.listItemDao().item(PERSONAL_SCOPE, id(10))?.link)
            } finally {
                db.close()
            }
        }

    /**
     * Crossing out (M2): version 3 adds `list_items.crossedOutAt` and `crossedOutBy`, null for every item that was there,
     * so none is crossed out; a link stored at version 2 is kept.
     */
    @Test
    fun `the app opens a version 2 database file and keeps its items, none crossed out`() =
        runTest {
            helper.createDatabase(2).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Groceries', '🛒', 'grocery', '#34C759', " +
                        "0, 0, 0, 0, '2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, link) VALUES ('${id(10)}', '', '${id(1)}', 'Milk', '', 1.0, 'each', 'dairy', 0, 0, 0, " +
                        "'2026-10-28T09:15:30.000000000Z', 'https://example.com/milk')",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt) VALUES ('${id(11)}', '', '${id(1)}', 'Bread', '', 1.0, 'each', 'bakery', 1, 0, 1, " +
                        "'2026-10-28T09:15:30.000000000Z')",
                )
                close()
            }

            helper.runMigrationsAndValidate(3, listOf(ClearlistMigrations.MIGRATION_2_3)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val items = db.listItemDao().items(PERSONAL_SCOPE, id(1)).map { it.toDomain() }
                assertEquals(listOf("Milk", "Bread"), items.sortedBy { it.sortOrder }.map { it.name })
                assertTrue(items.none { it.crossedOutAt != null || it.crossedOutBy != null || it.isCrossedOut })
                assertEquals("https://example.com/milk", items.first { it.name == "Milk" }.link)
                val at = Instant.parse("2026-11-07T09:00:00.250Z")
                val milk = db.listItemDao().item(PERSONAL_SCOPE, id(10))!!
                db.listItemDao().upsert(milk.copy(crossedOutAt = at, crossedOutBy = "Sam"))
                val crossed = db.listItemDao().item(PERSONAL_SCOPE, id(10))?.toDomain()
                assertEquals(at, crossed?.crossedOutAt)
                assertEquals("Sam", crossed?.crossedOutBy)
                assertTrue(crossed?.isCrossedOut == true)
            } finally {
                db.close()
            }
        }

    /**
     * Places and dates (M4): version 4 adds `lists.eventEndDate` and the structured place's six columns, null for every
     * list that was there, so none has an end or a place; its event and its items' cross-outs are kept, and the new
     * columns then hold a place and an end.
     */
    @Test
    fun `a version 3 database migrates to version 4 with its lists and no places`() =
        runTest {
            helper.createDatabase(3).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, eventDate, eventPlace, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, " +
                        "recurrenceMinute, reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Barcelona', '🏖️', " +
                        "'packing', '#FF9500', 0, 0, 0, 0, '2026-11-20T09:00:00.000000000Z', 'Barcelona', " +
                        "'2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, crossedOutAt, crossedOutBy) VALUES ('${id(10)}', '', '${id(1)}', 'Sunscreen', '', 1.0, " +
                        "'each', 'other', 0, 0, 0, '2026-10-28T09:15:30.000000000Z', '2026-11-07T09:00:00.000000000Z', 'Sam')",
                )
                close()
            }

            helper.runMigrationsAndValidate(4, listOf(ClearlistMigrations.MIGRATION_3_4)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertEquals("Barcelona", list.eventPlace)
                assertEquals(Instant.parse("2026-11-20T09:00:00Z"), list.eventDate)
                assertEquals(null, list.eventEndDate)
                assertEquals(null, list.place)
                assertEquals("Sam", db.listItemDao().item(PERSONAL_SCOPE, id(10))?.crossedOutBy)
                val place = Place("Barcelona", "Catalonia, Spain", 41.3874, 2.1686, null, "Europe/Madrid")
                val end = Instant.parse("2026-11-23T18:00:00Z")
                db.clearListDao().upsert(list.copy(place = place, eventEndDate = end).toEntity())
                val stored = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertEquals(place, stored.place)
                assertEquals(end, stored.eventEndDate)
            } finally {
                db.close()
            }
        }
}
