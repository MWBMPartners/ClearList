package com.mwbm.clearlist.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * [PreferenceStore] on Preferences DataStore, the Android counterpart of the
 * iOS UserDefaults keys (PLAN.md §5). One file holds the device's keys; each
 * account scope has a file of its own for the keys iOS keeps per account
 * ([SCOPED_PREFIXES]: queues, journals, pull cursors, backup ledgers;
 * SYNC_SPEC §2.1, §2.12), so one account's sync state never shares a file
 * with another's. When account deletion removes a scope's keys its file is
 * left empty, and the next [open] deletes it.
 *
 * Every file is read into memory at [open], so reads never wait for the disk
 * and see each write at once. Writes reach the disk in order, coalesced, on
 * [scope]; [flush] waits for them (the sync engine does before each request,
 * so no journal entry is lost after its request went out). Use one instance
 * per directory: DataStore refuses two live instances over one file.
 */
public class DataStorePreferenceStore private constructor(
    private val directory: File,
    private val scope: CoroutineScope,
) : PreferenceStore {
    private class PreferenceFile(
        val dataStore: DataStore<Preferences>,
        /** What reads see. Guarded by the store's lock. */
        var values: Map<String, String>,
    ) {
        /** Bumped by every change. Guarded by the store's lock. */
        var version: Long = 0

        /** The newest [version] on disk. Guarded by [writing]. */
        var durableVersion: Long = 0
        val writing = Mutex()
        val writeRequests = Channel<Unit>(Channel.CONFLATED)
    }

    private val lock = Any()
    private val files = HashMap<String, PreferenceFile>()

    override fun getString(key: String): String? = synchronized(lock) { files[fileName(key)]?.values?.get(key) }

    override fun putString(
        key: String,
        value: String,
    ) {
        edit(key) { it + (key to value) }
    }

    override fun remove(key: String) {
        edit(key) { it - key }
    }

    override fun keys(prefix: String): Set<String> =
        synchronized(lock) { files.values.flatMapTo(HashSet()) { file -> file.values.keys.filter { it.startsWith(prefix) } } }

    override suspend fun flush() {
        val all = synchronized(lock) { files.values.toList() }
        for (file in all) persist(file)
    }

    private fun edit(
        key: String,
        change: (Map<String, String>) -> Map<String, String>,
    ) {
        val file =
            synchronized(lock) {
                val name = fileName(key)
                val current = files[name]?.values ?: emptyMap()
                val changed = change(current)
                // Nothing to write (removing a key that isn't there makes no file either).
                if (changed == current) return
                val file = files[name] ?: register(name, dataStore(name), emptyMap())
                file.values = changed
                file.version++
                file
            }
        file.writeRequests.trySend(Unit)
    }

    /** Adds a file and the writer that keeps it on disk. Call with the lock held. */
    private fun register(
        name: String,
        dataStore: DataStore<Preferences>,
        values: Map<String, String>,
    ): PreferenceFile {
        val file = PreferenceFile(dataStore, values)
        files[name] = file
        scope.launch {
            for (request in file.writeRequests) {
                try {
                    persist(file)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Kept in memory; the next write or flush tries again, and a flush reports it.
                }
            }
        }
        return file
    }

    /** Writes the file's current values unless they're already on disk; one write at a time per file. */
    private suspend fun persist(file: PreferenceFile) {
        file.writing.withLock {
            val (values, version) = synchronized(lock) { file.values to file.version }
            if (version <= file.durableVersion) return
            file.dataStore.updateData { preferencesOf(*values.map { (key, value) -> stringPreferencesKey(key) to value }.toTypedArray()) }
            file.durableVersion = version
        }
    }

    private fun dataStore(name: String): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            // A damaged file starts empty rather than failing every launch (a damaged queue starts empty on iOS too).
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = scope,
            produceFile = { File(directory, name + SUFFIX) },
        )

    public companion object {
        /** Keys kept per account: each prefix is followed by the scope and a dot (iOS `clearlist.coopQueue.<scope>.…`). */
        public val SCOPED_PREFIXES: List<String> = listOf("clearlist.coopQueue.", "clearlist.sharedSync.", "clearlist.backup.")

        /** The file of keys that aren't kept per account. */
        public const val DEVICE_FILE: String = "clearlist"
        private const val SCOPE_FILE_PREFIX = "clearlist.scope."
        private const val SUFFIX = ".preferences_pb"

        /** The account scope a key belongs to, or null for a device-wide key. */
        public fun scopeOf(key: String): String? {
            for (prefix in SCOPED_PREFIXES) {
                if (!key.startsWith(prefix)) continue
                val rest = key.substring(prefix.length)
                val dot = rest.indexOf('.')
                if (dot > 0) return rest.substring(0, dot)
            }
            return null
        }

        /** The file (without its extension) that holds [key]. Scopes are escaped, so any scope makes a plain file name. */
        public fun fileName(key: String): String = scopeOf(key)?.let { SCOPE_FILE_PREFIX + URLEncoder.encode(it, "UTF-8") } ?: DEVICE_FILE

        /** The scope a scope file belongs to. */
        internal fun scopeOfFile(name: String): String? =
            name.takeIf { it.startsWith(SCOPE_FILE_PREFIX) }?.let { URLDecoder.decode(it.removePrefix(SCOPE_FILE_PREFIX), "UTF-8") }

        /** The app's store, in the app's DataStore directory. [scope] does the disk work: give it `Dispatchers.IO`. */
        public suspend fun open(
            context: Context,
            scope: CoroutineScope,
        ): DataStorePreferenceStore = open(DataStoreFiles.directory(context), scope)

        /** Reads every file in [directory] (made if missing); the store is ready when this returns. */
        public suspend fun open(
            directory: File,
            scope: CoroutineScope,
        ): DataStorePreferenceStore {
            directory.mkdirs()
            val store = DataStorePreferenceStore(directory, scope)
            val names =
                directory
                    .listFiles()
                    .orEmpty()
                    .filter { it.isFile && it.name.endsWith(SUFFIX) }
                    .map { it.name.removeSuffix(SUFFIX) }
                    .filter { it == DEVICE_FILE || scopeOfFile(it) != null }
            // Every file at once (M14c): the start-up waits for the slowest read, not for each in turn.
            coroutineScope {
                for (name in (names + DEVICE_FILE).distinct()) {
                    val file = File(directory, name + SUFFIX)
                    // Emptied by its account's deletion: nothing of the account is left behind, not even its id.
                    if (name != DEVICE_FILE && file.length() == 0L) {
                        file.delete()
                        continue
                    }
                    launch {
                        val dataStore = store.dataStore(name)
                        val values =
                            dataStore.data
                                .first()
                                .asMap()
                                .mapNotNull { (key, value) -> (value as? String)?.let { key.name to it } }
                                .toMap()
                        synchronized(store.lock) { store.register(name, dataStore, values) }
                    }
                }
            }
            return store
        }
    }
}
