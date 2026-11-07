package com.mwbm.clearlist

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.entity.ClearListEntity
import com.mwbm.clearlist.core.database.entity.ListItemEntity
import com.mwbm.clearlist.core.datastore.DataStoreAppSettings
import com.mwbm.clearlist.core.datastore.DataStoreFiles
import com.mwbm.clearlist.core.datastore.DataStorePreferenceStore
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * A launch on a new install, on this device's own data, and on data a backup
 * or another phone brought: the files are the app's real ones (Robolectric's
 * app directories), so this is what the app does at launch.
 */
@Config(application = android.app.Application::class)
@RunWith(AndroidJUnit4::class)
class RestoredInstallTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val opened = mutableListOf<ClearlistDatabase>()

    private val marker get() = File(context.noBackupFilesDir, RestoredInstall.MARKER_FILE)
    private val dataStore get() = DataStoreFiles.directory(context)
    private val personal = ClearListEntity(id = UUID.randomUUID(), name = "Groceries")
    private val shared =
        ClearListEntity(id = UUID.randomUUID(), accountScope = "user-a", name = "Flat", isSharedRemotely = true, shareRole = "editor")

    @After
    fun close() {
        opened.forEach { it.close() }
        scopes.forEach { it.coroutineContext.job.cancel() }
    }

    private fun scope() = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scopes += it }

    private fun open(install: RestoredInstall) = ClearlistDatabase.open(context, install.databaseCallback).also { opened += it }

    /** An earlier session on some phone: lists in the database, settings, sync state for an account, an unsent alert. */
    private suspend fun earlierSession() {
        val db = open(RestoredInstall.forApp(context))
        db.clearListDao().upsert(personal)
        db.clearListDao().upsert(shared)
        db.listItemDao().upsert(ListItemEntity(accountScope = "user-a", listId = shared.id, name = "Milk"))
        db.close()
        opened.clear()
        val settings = DataStoreAppSettings.open(dataStore, scope())
        settings.set(AppSetting.APP_STYLE, AppStyle.TINT)
        settings.set(AppSetting.PENDING_INVITE_TOKEN, "token")
        val prefs = DataStorePreferenceStore.open(dataStore, scope())
        prefs.putString("clearlist.coopQueue.user-a.itemJournal", "{}")
        prefs.putString("clearlist.listAlerts.pending", "{}")
        prefs.flush()
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        scopes.clear()
    }

    /** What a backup or transfer would bring to a new phone (the include rules), and nothing of that phone's own. */
    private fun keepOnlyWhatBackupsCarry() {
        marker.delete()
        dataStore
            .listFiles()
            .orEmpty()
            .filter { it.name != DataStoreFiles.BACKED_UP_SETTINGS }
            .forEach { it.delete() }
    }

    @Test
    fun `a new install is marked at once and touches nothing`() =
        runBlocking {
            assertFalse(marker.exists())
            val install = RestoredInstall.forApp(context)
            assertFalse(install.wasRestored)
            assertTrue(marker.exists())
            assertEquals(emptyList<Any>(), open(install).clearListDao().allLists())
        }

    @Test
    fun `this device's own data is left as it is`() =
        runBlocking {
            earlierSession()
            val files = dataStore.list().orEmpty().toSet()
            val install = RestoredInstall.forApp(context)
            assertFalse(install.wasRestored)
            assertEquals(files, dataStore.list().orEmpty().toSet())
            assertEquals(2, open(install).clearListDao().allLists().size)
        }

    @Test
    fun `restored data keeps the personal lists and settings, and loses the shared copies before anything reads them`() =
        runBlocking {
            earlierSession()
            keepOnlyWhatBackupsCarry()

            val install = RestoredInstall.forApp(context)
            assertTrue(install.wasRestored)
            val db = open(install)
            assertEquals(listOf(personal.id), db.clearListDao().allLists().map { it.id })
            assertEquals(emptyList<Any>(), db.listItemDao().items("user-a", shared.id))
            assertTrue(marker.exists())

            val settings = DataStoreAppSettings.open(install.dataStoreDirectory, scope())
            assertEquals(AppStyle.TINT, settings[AppSetting.APP_STYLE])
            // The invite waiting for sign-in was this device's; it never left it.
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            val prefs = DataStorePreferenceStore.open(install.dataStoreDirectory, scope())
            assertEquals(emptySet<String>(), prefs.keys("clearlist."))

            // The next launch is this device's own.
            db.clearListDao().upsert(shared)
            assertFalse(RestoredInstall.forApp(context).wasRestored)
        }

    @Test
    fun `sync state a restore should never have brought is deleted before any store opens it`() =
        runBlocking {
            earlierSession()
            // As if the rules had been ignored: everything came across, except what no backup carries.
            marker.delete()
            val install = RestoredInstall.forApp(context)
            assertTrue(install.wasRestored)
            assertEquals(setOf(DataStoreFiles.BACKED_UP_SETTINGS), dataStore.list().orEmpty().toSet())
            val prefs = DataStorePreferenceStore.open(install.dataStoreDirectory, scope())
            assertNull(prefs.getString("clearlist.coopQueue.user-a.itemJournal"))
            assertNull(prefs.getString("clearlist.listAlerts.pending"))
        }

    @Test
    fun `a restore stays one until the database has opened and dropped its shared copies`() =
        runBlocking {
            earlierSession()
            keepOnlyWhatBackupsCarry()
            assertTrue(RestoredInstall.forApp(context).wasRestored)
            // The process ended before the database opened.
            assertTrue(RestoredInstall.forApp(context).wasRestored)
            assertFalse(marker.exists())

            // RestoreAtLaunch opens it at once.
            val install = RestoredInstall.forApp(context)
            lateinit var db: ClearlistDatabase
            val storage = scope()
            RestoreAtLaunch(install, { open(install).also { db = it } }, storage).start()
            storage.coroutineContext.job.children
                .toList()
                .forEach { it.join() }
            assertTrue(marker.exists())
            assertNotNull(db.clearListDao().list("", personal.id))
            assertNull(db.clearListDao().list("user-a", shared.id))
        }

    @Test
    fun `read-only copies of lists whose sharing had ended come back with the rest`() =
        runBlocking {
            val ended = shared.copy(id = UUID.randomUUID(), shareRole = ShareRole.REVOKED.raw, isArchived = true)
            val db = open(RestoredInstall.forApp(context))
            db.clearListDao().upsert(ended)
            db.close()
            opened.clear()
            marker.delete()
            assertEquals(listOf(ended.id), open(RestoredInstall.forApp(context)).clearListDao().allLists().map { it.id })
        }

    @Test
    fun `a restored database that can't open doesn't stop the launch, and the next launch tries again`() =
        runBlocking {
            earlierSession()
            keepOnlyWhatBackupsCarry()
            // Backed up by a newer version of the app: this one has no migration down from it.
            SQLiteDatabase.openDatabase(context.getDatabasePath(ClearlistDatabase.FILE_NAME).path, null, 0).use { it.version = 99 }
            val install = RestoredInstall.forApp(context)
            // What would crash the app: an exception nothing caught.
            val uncaught = mutableListOf<Throwable>()
            val storage = CoroutineScope(Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, e -> uncaught += e })
            scopes += storage
            RestoreAtLaunch(install, { open(install) }, storage).start()
            storage.coroutineContext.job.children
                .toList()
                .forEach { it.join() }
            assertEquals(emptyList<Throwable>(), uncaught)
            assertFalse(marker.exists())
            assertTrue(RestoredInstall.forApp(context).wasRestored)
        }
}
