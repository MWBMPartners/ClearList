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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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
}
