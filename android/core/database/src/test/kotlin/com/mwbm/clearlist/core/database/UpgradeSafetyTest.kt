package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.room3.migration.Migration
import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** An upgrade from V1 that stops part way, and a database an earlier V2 build left (ClearList V2 G12; iOS `UpgradeSafetyTests`). */
@RunWith(AndroidJUnit4::class)
class UpgradeSafetyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            context.getDatabasePath(ClearlistDatabase.FILE_NAME),
            AndroidSQLiteDriver(),
            ClearlistDatabase::class,
        )

    private fun id(n: Int): UUID = UUID(0, n.toLong())

    private fun SQLiteConnection.list(
        extra: String = "",
        values: String = "",
    ) {
        execSQL(
            "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                "reminderEnabled, reminderHour, reminderMinute, ruleMembersAdd, ruleMembersTick, ruleTickApproval, " +
                "ruleMembersClear, ruleMembersDeleteOwn, rulesFollowGroup, rulesRev$extra) VALUES ('${id(1)}', '', 'Dinner', '🥧', " +
                "'grocery', '#34C759', 0, 0, 0, 0, '2026-12-18T09:15:30.000000000Z', '2026-12-18T09:15:30.000000000Z', " +
                "0, 0, 20, 0, 0, 17, 0, 1, 1, 0, 1, 1, 1, 0$values)",
        )
    }

    private fun SQLiteConnection.recipe(
        extra: String = "",
        values: String = "",
    ) {
        execSQL(
            "INSERT INTO recipes (id, name, ingredientsJSON, instructionsJSON, createdAt, updatedAt, listAccountScope, listId$extra) " +
                "VALUES ('${id(20)}', 'Pie', '[\"2 leeks\"]', '[]', '2026-12-18T09:15:30.000000000Z', " +
                "'2026-12-18T09:15:30.000000000Z', '', '${id(1)}'$values)",
        )
    }

    /** A step stops after its first column is added, as a killed process would: nothing of the upgrade is kept. */
    @Test
    fun `an upgrade from V1 killed part way loses nothing and finishes next time`() =
        runTest {
            helper.createDatabase(10).apply {
                list()
                recipe()
                close()
            }
            val killed =
                object : Migration(13, 14) {
                    override suspend fun migrate(connection: SQLiteConnection) {
                        connection.execSQL("ALTER TABLE `recipes` ADD COLUMN `isFavourite` INTEGER NOT NULL DEFAULT 0")
                        error("killed")
                    }
                }
            val interrupted =
                Room
                    .databaseBuilder(context, ClearlistDatabase::class.java, ClearlistDatabase.FILE_NAME)
                    .setDriver(AndroidSQLiteDriver())
                    .addMigrations(*(ClearlistMigrations.all.filterNot { it.startVersion == 13 } + killed).toTypedArray())
                    .build()
            val failure = runCatching { interrupted.recipeDao().all() }.exceptionOrNull()
            assertTrue("$failure", failure?.message?.contains("killed") == true)
            interrupted.close()

            val db = ClearlistDatabase.open(context)
            try {
                assertEquals("Dinner", db.clearListDao().list(PERSONAL_SCOPE, id(1))?.name)
                val pie = db.recipeDao().all().single()
                assertEquals("Pie", pie.name)
                assertEquals(id(1), pie.listId)
                assertEquals(false, pie.isFavourite)
            } finally {
                db.close()
            }
        }

    /** Meals and recipes, before the trip hub and the library (version 11 and 12 builds). */
    @Test
    fun `an earlier V2 database opens with what it held`() =
        runTest {
            helper.createDatabase(12).apply {
                list(
                    ", layout, projectType, projectBudgetMinor, projectBudgetCurrency",
                    ", 'project', 'dinner_party', 4000, 'GBP'",
                )
                recipe(", sharedRevision", ", 2")
                close()
            }

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!
                assertEquals("dinner_party 4000 GBP", "${list.projectType} ${list.projectBudgetMinor} ${list.projectBudgetCurrency}")
                assertEquals(null, list.travellers)
                assertEquals(
                    2,
                    db
                        .recipeDao()
                        .all()
                        .single()
                        .sharedRevision,
                )
            } finally {
                db.close()
            }
        }
}
