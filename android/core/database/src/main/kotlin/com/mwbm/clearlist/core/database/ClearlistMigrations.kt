package com.mwbm.clearlist.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema migrations, oldest first. Version 1 is the first schema. A version bump exports `schemas/…/<n>.json`, adds
 * its `Migration(n - 1, n)` here and a test that migrates a version n - 1 database with data in it
 * (`ClearlistMigrationsTest`). Never fall back to a destructive migration: the database holds the only copy of
 * personal lists.
 */
public object ClearlistMigrations {
    /**
     * Version 2 (holiday plan M1, links on items): `list_items.link`, the item's https link, null for every item that
     * was there (iOS `ListItem.link`, an optional with a default; docs/plans/designs/M1-links.md §1.3).
     */
    public val MIGRATION_1_2: Migration =
        object : Migration(1, 2) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `list_items` ADD COLUMN `link` TEXT")
            }
        }

    /**
     * Version 3 (holiday plan M2, crossing out): `list_items.crossedOutAt` and `crossedOutBy`, null for every item that was
     * there, so none is crossed out (iOS `ListItem.crossedOutAt`/`crossedOutBy`, optionals with defaults,
     * ModelsListItem.swift:23-29; docs/plans/designs/M2-cross-out.md §1.2).
     */
    public val MIGRATION_2_3: Migration =
        object : Migration(2, 3) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `list_items` ADD COLUMN `crossedOutAt` TEXT")
                connection.execSQL("ALTER TABLE `list_items` ADD COLUMN `crossedOutBy` TEXT")
            }
        }

    public val all: List<Migration> = listOf(MIGRATION_1_2, MIGRATION_2_3)
}
