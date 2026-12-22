package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.testing.MigrationTestHelper
import androidx.room3.useReaderConnection
import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * The whole chain, from every version a user can still hold. Each version n from 1 to 12 is built from its exported schema
 * with two rows in every table it has (one with every column set to an awkward value, one with every nullable column null),
 * then taken to the current version both ways the app can meet it: [MigrationTestHelper.runMigrationsAndValidate] with every
 * migration, and the app's own opener, [ClearlistDatabase.open]. Every row must come out with every value it went in with,
 * and each column a later version added must hold its default. [ClearlistMigrationsTest] pins what each step does alone.
 */
@RunWith(AndroidJUnit4::class)
class MigrationChainTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            context.getDatabasePath(ClearlistDatabase.FILE_NAME),
            AndroidSQLiteDriver(),
            ClearlistDatabase::class,
        )

    private class Column(
        val name: String,
        val type: String,
        val notNull: Boolean,
    )

    private class Table(
        val name: String,
        val columns: List<Column>,
        /** Parent table to the (child column, parent column) pairs of one foreign key. */
        val parents: List<Pair<String, List<Pair<String, String>>>>,
    )

    @Test
    fun `every version from 1 to 12 opens at 13 with everything it held`() =
        runTest {
            val current = ClearlistDatabase.VERSION
            assertEquals(13, current)
            for (version in 1..12) {
                // Through the migration test helper.
                val seeded = seed(version)
                val migrated = helper.runMigrationsAndValidate(current, ClearlistMigrations.all)
                try {
                    val query: suspend (String) -> List<Map<String, Any?>> = { sql -> migrated.rows(sql) }
                    assertEveryRowSurvived("helper, from $version", seeded, tables(query).associateBy { it.name }, query)
                } finally {
                    migrated.close()
                }

                // Through the app's own opener.
                context.deleteDatabase(ClearlistDatabase.FILE_NAME)
                val seededAgain = seed(version)
                val db = ClearlistDatabase.open(context)
                try {
                    val query: suspend (String) -> List<Map<String, Any?>> = { sql ->
                        db.useReaderConnection { connection -> connection.usePrepared(sql) { it.collect() } }
                    }
                    assertEveryRowSurvived("open, from $version", seededAgain, tables(query).associateBy { it.name }, query)
                } finally {
                    db.close()
                }
                context.deleteDatabase(ClearlistDatabase.FILE_NAME)
            }
        }

    /** The expected rows, by table, for a database built at [version]: the columns it had and the values they hold. */
    private class Seeded(
        val version: Int,
        val tables: Map<String, Table>,
        val rows: Map<String, List<Map<String, Any?>>>,
    )

    private suspend fun seed(version: Int): Seeded {
        val connection = helper.createDatabase(version)
        try {
            val tables = tables { sql -> connection.rows(sql) }
            val ordered = inDependencyOrder(tables)
            val rows = LinkedHashMap<String, List<Map<String, Any?>>>()
            for (table in ordered) {
                val made =
                    listOf(true, false).mapIndexed { index, full ->
                        val values = LinkedHashMap<String, Any?>()
                        for (column in table.columns) values[column.name] = valueFor(table, column, index, full, rows)
                        values
                    }
                for (values in made) {
                    val names = table.columns.joinToString { "`${it.name}`" }
                    connection.execSQL(
                        "INSERT INTO `${table.name}` ($names) VALUES (${table.columns.joinToString { literal(values[it.name]) }})",
                    )
                }
                rows[table.name] = made
            }
            for (table in ordered) {
                val count = connection.rows("SELECT COUNT(*) AS n FROM `${table.name}`").single()["n"]
                assertEquals("version $version, ${table.name} holds its two rows", 2L, count)
            }
            return Seeded(version, tables.associateBy { it.name }, rows)
        } finally {
            connection.close()
        }
    }

    private suspend fun assertEveryRowSurvived(
        label: String,
        seeded: Seeded,
        currentTables: Map<String, Table>,
        query: suspend (String) -> List<Map<String, Any?>>,
    ) {
        assertTrue("$label: version 13 has every table version ${seeded.version} had", currentTables.keys.containsAll(seeded.tables.keys))
        for ((name, table) in currentTables) {
            val actual = query("SELECT * FROM `$name`").map { canonical(it) }.sorted()
            val before = seeded.rows[name].orEmpty()
            val expected =
                before
                    .map { row ->
                        val whole = LinkedHashMap<String, Any?>(row)
                        // A column added after the seeded version: nullable ones start null, `hadNone` starts 0, and List Rules start Everyday.
                        for (column in table.columns) {
                            if (column.name !in whole) whole[column.name] = if (column.notNull) (NEW_DEFAULTS[column.name] ?: 0L) else null
                        }
                        canonical(whole)
                    }.sorted()
            assertEquals("$label: $name", expected, actual)
            if (name !in seeded.tables) assertTrue("$label: $name was created empty", actual.isEmpty())
        }
    }

    private fun canonical(row: Map<String, Any?>): String =
        row.toSortedMap().entries.joinToString(prefix = "{", postfix = "}") { (key, value) ->
            "$key=" + (if (value is ByteArray) "blob:" + value.joinToString("") { "%02x".format(it) } else value.toString())
        }

    // Reading a database ----------------------------------------------------------------------------------------------

    private fun SQLiteStatement.collect(): List<Map<String, Any?>> {
        val out = mutableListOf<Map<String, Any?>>()
        while (step()) {
            val row = LinkedHashMap<String, Any?>()
            for (i in 0 until getColumnCount()) {
                row[getColumnName(i)] =
                    when (getColumnType(i)) {
                        SQLITE_DATA_NULL -> null
                        SQLITE_DATA_INTEGER -> getLong(i)
                        SQLITE_DATA_FLOAT -> getDouble(i)
                        SQLITE_DATA_BLOB -> getBlob(i)
                        else -> getText(i)
                    }
            }
            out += row
        }
        return out
    }

    private fun SQLiteConnection.rows(sql: String): List<Map<String, Any?>> = prepare(sql).use { it.collect() }

    private suspend fun tables(query: suspend (String) -> List<Map<String, Any?>>): List<Table> =
        query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' AND name NOT LIKE 'android_%'",
        ).map { it["name"] as String }
            .sorted()
            .map { name ->
                val columns =
                    query("PRAGMA table_info(`$name`)").map {
                        Column(it["name"] as String, (it["type"] as String).uppercase(), it["notnull"] == 1L)
                    }
                val parents =
                    query("PRAGMA foreign_key_list(`$name`)")
                        .groupBy { it["id"] }
                        .values
                        .map { key -> (key.first()["table"] as String) to key.map { (it["from"] as String) to (it["to"] as String) } }
                Table(name, columns, parents)
            }

    // Making values ----------------------------------------------------------------------------------------------------

    private fun inDependencyOrder(tables: List<Table>): List<Table> {
        val byName = tables.associateBy { it.name }
        val done = LinkedHashMap<String, Table>()

        fun visit(table: Table) {
            if (table.name in done) return
            for ((parent, _) in table.parents) byName[parent]?.let(::visit)
            done[table.name] = table
        }
        tables.forEach(::visit)
        return done.values.toList()
    }

    private fun valueFor(
        table: Table,
        column: Column,
        index: Int,
        full: Boolean,
        made: Map<String, List<Map<String, Any?>>>,
    ): Any? {
        val parent =
            table.parents.firstNotNullOfOrNull { (parentName, pairs) ->
                pairs.firstOrNull { it.first == column.name }?.let {
                    parentName to
                        it.second
                }
            }
        if (parent != null) {
            if (!full && !column.notNull) return null
            return made.getValue(parent.first)[index].getValue(parent.second)
        }
        val name = column.name
        if (name == "accountScope") return ""
        if (!full && !column.notNull) return null
        return when (column.type) {
            "BLOB" -> if (full) byteArrayOf(0, -1, 127, -128, 10, 39) else byteArrayOf()
            "REAL" -> if (full) 0.1 + 0.2 + index else 1234567.89
            "INTEGER" ->
                when {
                    name.startsWith("is") ||
                        name.endsWith("IsMe") ||
                        name == "hadNone" ||
                        name == "needsReview" ||
                        name == "nutritionDataAvailable" ->
                        if (full) 1L else 0L
                    name.endsWith("Minor") -> if (full) 1_234_567_890_123L else 0L
                    else -> if (full) 7L else 0L
                }
            else ->
                when {
                    name == "id" || name.endsWith("Id") || name.endsWith("ID") ->
                        UUID.nameUUIDFromBytes("${table.name}/$name/$index".toByteArray()).toString()
                    isInstant(name) -> if (full) NANOS_INSTANT else ROUND_INSTANT
                    name == "currency" || name.endsWith("Currency") -> if (full) "EUR" else "GBP"
                    else -> if (full) "$UNICODE_TEXT ${table.name}.$name" else "plain ${table.name}.$name"
                }
        }
    }

    private fun isInstant(name: String): Boolean = name.endsWith("At") || name.endsWith("Date")

    private fun literal(value: Any?): String =
        when (value) {
            null -> "NULL"
            is Long -> value.toString()
            is Double -> value.toString()
            is ByteArray -> "X'" + value.joinToString("") { "%02x".format(it) } + "'"
            else -> "'" + value.toString().replace("'", "''") + "'"
        }

    private companion object {
        /** The columns version 10 added that don't start at 0: the Everyday rules, and a list that follows its group (all on but approval). */
        val NEW_DEFAULTS: Map<String, Long> =
            mapOf(
                "ruleMembersAdd" to 1L,
                "ruleMembersTick" to 1L,
                "ruleMembersClear" to 1L,
                "ruleMembersDeleteOwn" to 1L,
                "rulesFollowGroup" to 1L,
            )

        const val UNICODE_TEXT = "Zoë's crème brûlée 🍮 — 家族 👨‍👩‍👧‍👦 \"party\" &"
        const val NANOS_INSTANT = "2026-10-28T09:15:30.123456789Z"
        const val ROUND_INSTANT = "2026-01-01T00:00:00.000000000Z"
    }
}
