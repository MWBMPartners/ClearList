package com.mwbm.clearlist.core.database

import androidx.room3.migration.Migration

/**
 * Schema migrations, oldest first. Version 1 is the first schema, so there
 * are none yet. A version bump exports `schemas/…/<n>.json`, adds its
 * `Migration(n - 1, n)` here and a test that migrates a version n - 1 database
 * with data in it (`ClearlistMigrationsTest`). Never fall back to a
 * destructive migration: the database holds the only copy of personal lists.
 */
public object ClearlistMigrations {
    public val all: List<Migration> = emptyList()
}
