package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlin.coroutines.CoroutineContext

/**
 * A fresh in-memory [ClearlistDatabase] on the driver the app uses (Robolectric provides the platform SQLite). A test
 * on a `runTest` clock passes `StandardTestDispatcher(testScheduler)` as [queryContext], so Room's queries run on that
 * clock; without one they run on Room's own.
 */
public fun inMemoryClearlistDatabase(
    context: Context,
    queryContext: CoroutineContext? = null,
): ClearlistDatabase =
    Room
        .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
        .setDriver(AndroidSQLiteDriver())
        .apply { if (queryContext != null) setQueryCoroutineContext(queryContext) }
        .build()
