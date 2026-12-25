package com.mwbm.clearlist.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.StoredValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.CoroutineContext

/** Where the app's DataStore files live, and which of them backups may carry. */
public object DataStoreFiles {
    /** The directory under the app's files directory (DataStore's usual place). */
    public const val DIRECTORY: String = "datastore"
    public const val SUFFIX: String = ".preferences_pb"

    /** The only DataStore file backups and device transfers carry: [AppSetting.backedUp] settings. */
    public const val BACKED_UP_SETTINGS: String = DataStoreAppSettings.FILE_NAME + SUFFIX

    public fun directory(context: Context): File = File(context.applicationContext.filesDir, DIRECTORY)

    /**
     * The Preferences DataStore over [name]'s file in [directory], doing its disk work on [scope]. A damaged file starts
     * empty rather than failing every launch (a damaged queue starts empty on iOS too).
     */
    internal fun preferences(
        directory: File,
        name: String,
        scope: CoroutineScope,
    ): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = scope,
            produceFile = { File(directory, name + SUFFIX) },
        )
}

/**
 * [AppSettings] on Preferences DataStore, under the iOS keys, each value
 * stored as its own type (a Boolean as a boolean, a count as an int), as
 * UserDefaults holds them. Two files: [FILE_NAME] for settings that go into
 * backups and [DEVICE_FILE_NAME] for the few that never leave this device
 * ([AppSetting.backedUp]).
 *
 * Both files are read at [open], so reads never wait and flows start with
 * the current value. [set] returns once the value is on disk, and throws an
 * `IOException` (leaving the value as it was) when it can't be written. A
 * damaged file starts empty, so every setting reads as its iOS default.
 * Use one instance per directory: DataStore refuses two over one file.
 */
public class DataStoreAppSettings private constructor(
    private val backedUp: SettingsFile,
    private val device: SettingsFile,
    private val storage: CoroutineContext,
) : AppSettings {
    private class SettingsFile(
        val dataStore: DataStore<Preferences>,
        initial: Preferences,
    ) {
        /** What reads see: the file's values by key name. Changed only after a write reaches the disk. */
        val values = MutableStateFlow(initial.byName())

        /** One write at a time, so the newest saved values are always the ones kept. */
        val writing = Mutex()
    }

    private fun fileOf(setting: AppSetting<*>): SettingsFile = if (setting.backedUp) backedUp else device

    override fun <T> get(setting: AppSetting<T>): T = setting.decode(fileOf(setting).values.value[setting.key])

    override fun <T> flow(setting: AppSetting<T>): Flow<T> =
        fileOf(setting).values.map { setting.decode(it[setting.key]) }.distinctUntilChanged()

    override suspend fun <T> set(
        setting: AppSetting<T>,
        value: T,
    ) {
        val stored = setting.encode(value)
        edit(setting) { preferences ->
            val key = setting.key
            when (stored) {
                null -> preferences.remove(stringPreferencesKey(key))
                // Keys are equal by name, so each of these replaces a value of any other type under the key.
                is StoredValue.Bool -> preferences[booleanPreferencesKey(key)] = stored.value
                is StoredValue.Whole -> preferences[intPreferencesKey(key)] = stored.value
                is StoredValue.Wide -> {
                    preferences.remove(intPreferencesKey(key))
                    preferences[longPreferencesKey(key)] = stored.value
                }
                is StoredValue.Decimal -> preferences[doublePreferencesKey(key)] = stored.value
                is StoredValue.Text -> preferences[stringPreferencesKey(key)] = stored.value
            }
        }
    }

    override suspend fun remove(setting: AppSetting<*>) {
        edit(setting) { it.remove(stringPreferencesKey(setting.key)) }
    }

    private suspend fun edit(
        setting: AppSetting<*>,
        change: (MutablePreferences) -> Unit,
    ) {
        val file = fileOf(setting)
        // On the storage threads from start to finish: a write that needed its caller's thread would keep the others
        // waiting for as long as that thread is busy.
        withContext(storage) {
            file.writing.withLock {
                val saved = file.dataStore.edit(change)
                file.values.value = saved.byName()
            }
        }
    }

    public companion object {
        /** Settings that go into backups and device transfers. */
        public const val FILE_NAME: String = "clearlist.settings"

        /** Settings that only mean anything on this device. */
        public const val DEVICE_FILE_NAME: String = "clearlist.settings.device"

        private fun Preferences.byName(): Map<String, Any> = asMap().mapKeys { it.key.name }

        /** The app's settings, in its DataStore directory. [scope] does the disk work: give it `Dispatchers.IO`. */
        public suspend fun open(
            context: Context,
            scope: CoroutineScope,
        ): DataStoreAppSettings = open(DataStoreFiles.directory(context), scope)

        /** Reads both files in [directory] (made if missing); the settings are ready when this returns. */
        public suspend fun open(
            directory: File,
            scope: CoroutineScope,
        ): DataStoreAppSettings {
            directory.mkdirs()

            suspend fun file(name: String): SettingsFile {
                val dataStore = DataStoreFiles.preferences(directory, name, scope)
                return SettingsFile(dataStore, dataStore.data.first())
            }
            // Both at once (M14c): the start-up waits for the slower read, not for one after the other.
            return coroutineScope {
                val settings = async { file(FILE_NAME) }
                val device = async { file(DEVICE_FILE_NAME) }
                DataStoreAppSettings(settings.await(), device.await(), scope.coroutineContext.minusKey(Job))
            }
        }
    }
}
