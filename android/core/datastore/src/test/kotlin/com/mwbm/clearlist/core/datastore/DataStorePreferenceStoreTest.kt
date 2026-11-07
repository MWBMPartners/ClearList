package com.mwbm.clearlist.core.datastore

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.DisplayNamePrompt
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.PersonalBackup
import com.mwbm.clearlist.core.datastore.DataStorePreferenceStore.Companion.DEVICE_FILE
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.SharedPullCursor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DataStorePreferenceStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val directory: File get() = File(folder.root, "datastore")

    /** A store as the app opens it at launch; [relaunch] closes the last one first, as a new process would find it. */
    private suspend fun open(): DataStorePreferenceStore {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scopes += scope
        return DataStorePreferenceStore.open(directory, scope)
    }

    private suspend fun relaunch(): DataStorePreferenceStore {
        scopes
            .removeAt(scopes.lastIndex)
            .coroutineContext.job
            .cancelAndJoin()
        return open()
    }

    private fun fileNames(): Set<String> =
        directory
            .listFiles()
            .orEmpty()
            .map { it.name }
            .toSet()

    @After
    fun close() {
        scopes.forEach { it.coroutineContext.job.cancel() }
    }

    @Test
    fun `reads see a write at once and a relaunch reads it back from disk`() =
        runTest {
            val prefs = open()
            prefs.putString("clearlist.ai.enabled", "true")
            prefs.putString("clearlist.coopQueue.user-a.upserts", "[\"x\"]")
            assertEquals("true", prefs.getString("clearlist.ai.enabled"))
            prefs.flush()

            val again = relaunch()
            assertEquals("true", again.getString("clearlist.ai.enabled"))
            assertEquals("[\"x\"]", again.getString("clearlist.coopQueue.user-a.upserts"))
            assertNull(again.getString("clearlist.ai.addingItems"))
        }

    @Test
    fun `each account's keys live in a file of their own and device keys in another`() =
        runTest {
            val prefs = open()
            prefs.putString("clearlist.coopQueue.user-a.deletes", "[]")
            prefs.putString("clearlist.sharedSync.user-a.${UUID.randomUUID()}", "2026-10-28T09:00:00.123456Z")
            prefs.putString("clearlist.backup.user-b.fingerprints", "{}")
            prefs.putString("clearlist.pendingItemDelete", "ID")
            prefs.flush()

            assertEquals(
                setOf("clearlist.preferences_pb", "clearlist.scope.user-a.preferences_pb", "clearlist.scope.user-b.preferences_pb"),
                fileNames(),
            )
            // With user-a's and the device's files gone, user-b's file alone holds user-b's key.
            scopes
                .removeAt(scopes.lastIndex)
                .coroutineContext.job
                .cancelAndJoin()
            File(directory, "clearlist.scope.user-a.preferences_pb").delete()
            File(directory, "clearlist.preferences_pb").delete()
            assertEquals(setOf("clearlist.backup.user-b.fingerprints"), open().keys("clearlist."))
        }

    @Test
    fun `every key the app keeps per account goes to that account's file`() {
        // The keys as their writers make them (the engine's queue keys are SYNC_SPEC §2.1's).
        val written = InMemoryPreferenceStore()
        val cursor = SharedPullCursor(written, "user-a")
        val list = UUID.randomUUID()
        cursor.advance(list, Instant.EPOCH)
        cursor.forceFullPull(list, Instant.EPOCH)
        DisplayNamePrompt.markAsked(written, "USER-A")
        written.putString(PersonalBackup.ledgerKey("user-a"), "{}")
        val perAccount =
            written.keys("clearlist.") +
                listOf("deletes", "upserts", "itemJournal", "listMetadata").map { "clearlist.coopQueue.user-a.$it" }
        assertEquals(8, perAccount.size)
        perAccount.forEach { assertEquals(it, "user-a", DataStorePreferenceStore.scopeOf(it)) }
        val deviceWide =
            listOf(
                AiSettings.MASTER_KEY,
                PendingItemDelete.KEY,
                ListAlerts.PENDING_KEY,
                ListAlerts.TOKEN_KEY,
                NutritionRepository.CACHE_VERSION_KEY,
                "clearlist.sharedSync.",
                "clearlist.backup.user-a",
            )
        deviceWide.forEach { assertEquals(it, DEVICE_FILE, DataStorePreferenceStore.fileName(it)) }
    }

    @Test
    fun `keys spans every file, and an account emptied by deletion leaves no file behind`() =
        runTest {
            val prefs = open()
            prefs.putString("clearlist.coopQueue.user-a.deletes", "[]")
            prefs.putString("clearlist.sharedSync.user-a.list", "t")
            prefs.putString("clearlist.coopQueue.user-b.deletes", "[]")
            prefs.putString("clearlist.ai.enabled", "true")
            assertEquals(
                setOf("clearlist.coopQueue.user-a.deletes", "clearlist.coopQueue.user-b.deletes"),
                prefs.keys("clearlist.coopQueue."),
            )
            // What removeDeletedAccountData does for user-a.
            listOf("clearlist.coopQueue.user-a.", "clearlist.sharedSync.user-a.", "clearlist.backup.user-a.")
                .forEach { prefix -> prefs.keys(prefix).forEach(prefs::remove) }
            prefs.flush()
            assertTrue(prefs.keys("clearlist.").none { "user-a" in it })
            // Removing a key no file holds makes no file.
            prefs.remove("clearlist.coopQueue.user-c.deletes")

            relaunch()
            assertEquals(setOf("clearlist.preferences_pb", "clearlist.scope.user-b.preferences_pb"), fileNames())
        }

    @Test
    fun `a damaged file starts empty and the others keep their keys`() =
        runTest {
            val prefs = open()
            prefs.putString("clearlist.coopQueue.user-a.deletes", "[1]")
            prefs.putString("clearlist.ai.enabled", "true")
            prefs.flush()
            scopes
                .removeAt(scopes.lastIndex)
                .coroutineContext.job
                .cancelAndJoin()
            File(directory, "clearlist.scope.user-a.preferences_pb").writeBytes(byteArrayOf(-1, -1, -1, 7, 0, 3))

            val again = open()
            assertNull(again.getString("clearlist.coopQueue.user-a.deletes"))
            assertEquals("true", again.getString("clearlist.ai.enabled"))
            again.putString("clearlist.coopQueue.user-a.deletes", "[2]")
            again.flush()
            assertEquals("[2]", relaunch().getString("clearlist.coopQueue.user-a.deletes"))
        }

    @Test
    fun `writes from several threads all land and the last write of a key wins`() =
        runTest {
            val prefs = open()
            val writers =
                (0 until 4).map { writer ->
                    CoroutineScope(Dispatchers.Default).launch {
                        repeat(250) { n ->
                            prefs.putString("clearlist.coopQueue.user-a.w$writer.$n", "$n")
                            prefs.putString("clearlist.coopQueue.user-a.last$writer", "$n")
                        }
                    }
                }
            writers.forEach { it.join() }
            prefs.flush()

            val again = relaunch()
            assertEquals(1004, again.keys("clearlist.coopQueue.user-a.").size)
            (0 until 4).forEach { assertEquals("249", again.getString("clearlist.coopQueue.user-a.last$it")) }
        }

    @Test
    fun `flush reports a write that can't reach the disk, and succeeds once it can`() =
        runTest {
            val prefs = open()
            prefs.putString("clearlist.ai.enabled", "true")
            prefs.flush()
            assertTrue(directory.setWritable(false))
            try {
                prefs.putString("clearlist.ai.enabled", "false")
                val failure = runCatching { prefs.flush() }.exceptionOrNull()
                assertTrue("$failure", failure is IOException)
                // Still what reads see.
                assertEquals("false", prefs.getString("clearlist.ai.enabled"))
            } finally {
                directory.setWritable(true)
            }
            prefs.flush()
            assertEquals("false", relaunch().getString("clearlist.ai.enabled"))
        }

    @Test
    fun `any scope makes a plain file name`() =
        runTest {
            // Scopes are lowercase user ids or "guest"; anything else is escaped rather than trusted as a path.
            val odd = "a b/c%"
            assertEquals("clearlist.scope.a+b%2Fc%25", DataStorePreferenceStore.fileName("clearlist.coopQueue.$odd.deletes"))
            val prefs = open()
            prefs.putString("clearlist.coopQueue.$odd.deletes", "[]")
            prefs.flush()
            assertTrue("clearlist.scope.a+b%2Fc%25.preferences_pb" in fileNames())
            assertFalse(File(directory, "a b").exists())
            assertEquals("[]", relaunch().getString("clearlist.coopQueue.$odd.deletes"))
        }

    @Test
    fun `the app's store lives in the DataStore directory`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            scopes += scope
            val prefs = DataStorePreferenceStore.open(context, scope)
            prefs.putString("clearlist.ai.enabled", "true")
            prefs.flush()
            assertTrue(File(context.filesDir, "datastore/clearlist.preferences_pb").isFile)
        }
}
