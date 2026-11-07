package com.mwbm.clearlist

import android.content.Context
import androidx.room3.RoomDatabase
import androidx.room3.useWriterConnection
import androidx.sqlite.SQLiteConnection
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RestoredSharedCopies
import com.mwbm.clearlist.core.datastore.DataStoreFiles
import com.mwbm.clearlist.di.StorageScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tells this device's own data from data restored from a backup or moved
 * from another phone, and makes restored data safe before anything reads it.
 *
 * Backups and device transfers carry only `clearlist.db` and the backed-up
 * settings file (`res/xml/data_extraction_rules.xml`, `backup_rules.xml`): the
 * personal lists, receipts and choices iOS keeps through iCloud. Sync state
 * (queues, journals, pull cursors, the alert batch, the push token) and
 * secrets never leave the device. A [MARKER_FILE] in the no-backup directory,
 * which no backup or transfer carries, is written the first time this install
 * has data of its own; data without it was restored. Then, before any store
 * opens: every DataStore file but the backed-up settings goes (only a restore
 * that ignored the rules could have brought one), and the database drops its
 * shared copies as it opens ([RestoredSharedCopies]), so shared lists come
 * back from the server after sign-in, as on iOS, and nothing restored can
 * replay a journal another device already sent.
 */
class RestoredInstall(
    private val marker: File,
    databaseFile: File,
    /** The DataStore directory, cleared of anything a restore shouldn't have brought. */
    val dataStoreDirectory: File,
) {
    /** This install already wrote its marker (every launch after its first). */
    private val marked = marker.exists()

    /** True when this launch found data this install didn't write. */
    val wasRestored: Boolean = !marked && (databaseFile.exists() || dataStoreDirectory.list().orEmpty().isNotEmpty())

    init {
        if (wasRestored) {
            dataStoreDirectory
                .listFiles()
                .orEmpty()
                .filter { it.name != DataStoreFiles.BACKED_UP_SETTINGS }
                .forEach { it.deleteRecursively() }
        } else if (!marked) {
            markThisDevice()
        }
    }

    /** Added to the database: on its first open after a restore, drops the shared copies, then marks this install. */
    val databaseCallback: RoomDatabase.Callback =
        object : RoomDatabase.Callback() {
            override suspend fun onOpen(connection: SQLiteConnection) {
                if (marker.exists()) return
                RestoredSharedCopies.remove(connection)
                markThisDevice()
            }
        }

    private fun markThisDevice() {
        marker.parentFile?.mkdirs()
        marker.createNewFile()
    }

    companion object {
        const val MARKER_FILE: String = "clearlist.install"

        fun forApp(context: Context): RestoredInstall =
            RestoredInstall(
                marker = File(context.noBackupFilesDir, MARKER_FILE),
                databaseFile = context.getDatabasePath(ClearlistDatabase.FILE_NAME),
                dataStoreDirectory = DataStoreFiles.directory(context),
            )
    }
}

/** At launch after a restore, opens the database at once, so the shared copies go and the install is marked before anything else runs. */
@Singleton
class RestoreAtLaunch
    @Inject
    constructor(
        private val install: RestoredInstall,
        private val database: dagger.Lazy<ClearlistDatabase>,
        @param:StorageScope private val storage: CoroutineScope,
    ) {
        fun start() {
            if (!install.wasRestored) return
            storage.launch {
                try {
                    database.get().useWriterConnection { }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A database that can't open fails whatever reads it first; until it opens, the next launch is still a restore.
                }
            }
        }
    }
