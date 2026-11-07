package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before

/** A fresh in-memory database for each test, on the driver the app uses (Robolectric provides the platform SQLite). */
abstract class DatabaseTest {
    protected lateinit var db: ClearlistDatabase

    @Before
    fun openDatabase() {
        db =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .build()
    }

    @After
    fun closeDatabase() {
        db.close()
    }

    /** What SQLite refused, or null when the write went through. */
    protected suspend fun failureOf(write: suspend () -> Unit): Throwable? = runCatching { write() }.exceptionOrNull()
}
