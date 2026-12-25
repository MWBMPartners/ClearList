package com.mwbm.clearlist.core.datastore

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TemperatureUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

@RunWith(AndroidJUnit4::class)
class DataStoreAppSettingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val directory: File get() = File(folder.root, DataStoreFiles.DIRECTORY)

    private fun scope(): CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scopes += it }

    /** The settings as the app opens them at launch. */
    private suspend fun open(): DataStoreAppSettings = DataStoreAppSettings.open(directory, scope())

    /** The process ends and a new one reads the files. */
    private suspend fun relaunch(): DataStoreAppSettings {
        closeAll()
        return open()
    }

    private suspend fun closeAll() {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        scopes.clear()
    }

    @After
    fun close() {
        scopes.forEach { it.coroutineContext.job.cancel() }
    }

    private fun file(name: String) = File(directory, name + DataStoreFiles.SUFFIX)

    /** Reads or writes a settings file directly, as another version of the app (or damage) could have left it. */
    private suspend fun raw(
        name: String,
        change: (MutablePreferences) -> Unit = {},
    ): Map<String, Any> {
        val scope = scope()
        val dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file(name) })
        val values = dataStore.edit(change).asMap().mapKeys { it.key.name }
        scope.coroutineContext.job.cancelAndJoin()
        scopes -= scope
        return values
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> other(setting: AppSetting<T>): T =
        when (val default = setting.default) {
            is Boolean -> !default
            is Int -> default + 3
            is Long -> 4_102_444_800L
            is Double -> 1_761_652_800.5
            is AppStyle -> AppStyle.LEDGER
            is AppColorScheme -> AppColorScheme.LIGHT
            is ListType -> ListType.TODO
            is CrossOutGesture -> CrossOutGesture.LONG_PRESS
            is TemperatureUnit -> TemperatureUnit.CELSIUS
            is StartScreen -> StartScreen.HOME
            is com.mwbm.clearlist.core.featureslogic.TravelMode -> com.mwbm.clearlist.core.featureslogic.TravelMode.DRIVE
            is String -> if (setting == AppSetting.CURRENCY_CODE) "USD" else "#34C759"
            // A new type needs its own other value here: a made-up one would fail far from the cause.
            else -> error("${setting.key}: no other value for ${default?.javaClass}")
        } as T

    private fun <T> storedOther(setting: AppSetting<T>): Any? = setting.encode(other(setting))?.value

    private suspend fun <T> setOther(
        settings: DataStoreAppSettings,
        setting: AppSetting<T>,
    ) = settings.set(setting, other(setting))

    private fun <T> assertOther(
        settings: DataStoreAppSettings,
        setting: AppSetting<T>,
    ) = assertEquals(setting.key, other(setting), settings[setting])

    @Test
    fun `changes made one after another are kept in that order`() =
        runBlocking {
            val settings = open()
            repeat(200) {
                for (style in AppStyle.entries) launch { settings.set(AppSetting.APP_STYLE, style) }
                coroutineContext.job.children.forEach { it.join() }
                assertEquals("round $it", AppStyle.entries.last(), settings[AppSetting.APP_STYLE])
            }
        }

    @Test
    fun `a change whose caller's thread is busy doesn't hold up the next one`() =
        runBlocking {
            val settings = open()
            val busy = ConcurrentLinkedQueue<Runnable>()
            val thread =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        busy += block
                    }
                }
            val first = CoroutineScope(thread).launch { settings.set(AppSetting.APP_STYLE, AppStyle.SOFT) }
            busy.remove().run()
            withTimeout(10_000) { settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.DARK) }
            while (first.isActive) {
                busy.poll()?.run()
                yield()
            }
            assertEquals(AppStyle.SOFT, settings[AppSetting.APP_STYLE])
            assertEquals(AppColorScheme.DARK, settings[AppSetting.COLOR_SCHEME])
        }

    @Test
    fun `every setting reads as its iOS default until set, and survives a relaunch once set`() =
        runTest {
            val settings = open()
            AppSetting.ALL.forEach { assertEquals(it.key, it.default, settings[it]) }
            AppSetting.ALL.forEach { setOther(settings, it) }
            AppSetting.ALL.forEach { assertOther(settings, it) }
            val again = relaunch()
            AppSetting.ALL.forEach { assertOther(again, it) }
            // Removing one brings back its default, after a relaunch too.
            again.remove(AppSetting.APP_STYLE)
            assertEquals(AppStyle.NATIVE, again[AppSetting.APP_STYLE])
            assertEquals(AppStyle.NATIVE, relaunch()[AppSetting.APP_STYLE])
        }

    @Test
    fun `values are kept under the iOS keys, each as its own type, in the file its backup rule says`() =
        runTest {
            val settings = open()
            AppSetting.ALL.forEach { setOther(settings, it) }
            closeAll()
            val backedUp = raw(DataStoreAppSettings.FILE_NAME)
            val device = raw(DataStoreAppSettings.DEVICE_FILE_NAME)
            assertEquals(
                AppSetting.ALL
                    .filter { it.backedUp }
                    .map { it.key }
                    .toSet(),
                backedUp.keys,
            )
            assertEquals(
                AppSetting.ALL
                    .filterNot { it.backedUp }
                    .map { it.key }
                    .toSet(),
                device.keys,
            )
            val stored = backedUp + device
            for (setting in AppSetting.ALL) {
                assertEquals(setting.key, storedOther(setting), stored[setting.key])
            }
            assertEquals(false, stored["clearlist.shakeEnabled"])
            assertEquals(3, stored["clearlist.tipShownCount"])
            assertEquals(1_761_652_800.5, stored["clearlist.shakeLastTrigger"])
            assertEquals("ledger", stored["clearlist.appStyle"])
            assertEquals("todo", stored["clearlist.defaultListType"])
            assertEquals(4_102_444_800L, stored["clearlist.pendingInviteSavedAt"])
        }

    @Test
    fun `an invite time left behind as an int still reads as seconds`() =
        runTest {
            raw(DataStoreAppSettings.DEVICE_FILE_NAME) {
                it[intPreferencesKey("clearlist.pendingInviteSavedAt")] = 1_700_000_000
            }
            assertEquals(1_700_000_000L, open()[AppSetting.PENDING_INVITE_SAVED_AT])
        }

    @Test
    fun `values of another type or that no setting can hold read as the iOS default, and a new value replaces them`() =
        runTest {
            raw(DataStoreAppSettings.FILE_NAME) {
                it[stringPreferencesKey("clearlist.shakeEnabled")] = "false"
                it[stringPreferencesKey("clearlist.appStyle")] = "neon"
                it[stringPreferencesKey("clearlist.colorScheme")] = "sepia"
                it[stringPreferencesKey("clearlist.defaultListType")] = "shopping"
                it[stringPreferencesKey("clearlist.currencyCode")] = ""
                it[longPreferencesKey("clearlist.tipShownCount")] = 4L
                it[booleanPreferencesKey("clearlist.ai.addingItems")] = false
                it[stringPreferencesKey("clearlist.ai.enabled")] = "true"
                it[stringSetPreferencesKey("clearlist.defaultAccentHex")] = setOf("#FF9500")
            }
            val settings = open()
            assertEquals(true, settings[AppSetting.SHAKE_ENABLED])
            assertEquals(AppStyle.NATIVE, settings[AppSetting.APP_STYLE])
            assertEquals(AppColorScheme.SYSTEM, settings[AppSetting.COLOR_SCHEME])
            assertEquals(ListType.GROCERY, settings[AppSetting.DEFAULT_LIST_TYPE])
            assertEquals("GBP", settings[AppSetting.CURRENCY_CODE])
            assertEquals(0, settings[AppSetting.TIP_SHOWN_COUNT])
            assertEquals("", settings[AppSetting.DEFAULT_ACCENT_HEX])
            // The master switch can't be read, so AI stays off, but the readable switch still counts once it's on.
            val ai = AiSettings(settings)
            assertFalse(ai.isEnabled)
            settings.set(AppSetting.AI_ENABLED, true)
            assertFalse(ai.canAddItems)
            assertTrue(ai.canReadLists)

            settings.set(AppSetting.SHAKE_ENABLED, false)
            settings.set(AppSetting.TIP_SHOWN_COUNT, 6)
            closeAll()
            val stored = raw(DataStoreAppSettings.FILE_NAME)
            assertEquals(false, stored["clearlist.shakeEnabled"])
            assertEquals(6, stored["clearlist.tipShownCount"])
            assertEquals(false, open()[AppSetting.SHAKE_ENABLED])
        }

    @Test
    fun `a damaged file reads as defaults and is replaced on the next write`() =
        runTest {
            val settings = open()
            settings.set(AppSetting.APP_STYLE, AppStyle.SOFT)
            settings.set(AppSetting.OPEN_LIST_ID, "list")
            closeAll()
            file(DataStoreAppSettings.FILE_NAME).writeBytes(byteArrayOf(0x0A, 0x7F, 0x01, 0x02, 0x03))
            val damaged = open()
            assertEquals(AppStyle.NATIVE, damaged[AppSetting.APP_STYLE])
            // The other file is untouched.
            assertEquals("list", damaged[AppSetting.OPEN_LIST_ID])
            damaged.set(AppSetting.KEEP_SCREEN_ON, false)
            val again = relaunch()
            assertEquals(false, again[AppSetting.KEEP_SCREEN_ON])
            assertEquals(AppStyle.NATIVE, again[AppSetting.APP_STYLE])
        }

    @Test
    fun `a flow starts with the value now and follows each saved change once`() =
        runTest {
            val settings = open()
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.DARK)
            val seen = Channel<AppColorScheme>(Channel.UNLIMITED)
            val collecting = launch(Dispatchers.Default) { settings.flow(AppSetting.COLOR_SCHEME).collect(seen::send) }
            assertEquals(AppColorScheme.DARK, seen.receive())
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
            assertEquals(AppColorScheme.LIGHT, seen.receive())
            // Neither another setting nor the same value again is a change: the next value seen is the removal.
            settings.set(AppSetting.KEEP_SCREEN_ON, false)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
            settings.remove(AppSetting.COLOR_SCHEME)
            assertEquals(AppColorScheme.SYSTEM, seen.receive())
            collecting.cancel()
        }

    @Test
    fun `a value that can't be written throws and leaves the setting as it was`() =
        runTest {
            val settings = open()
            settings.set(AppSetting.SMART_SUGGESTIONS, false)
            assertTrue(directory.setWritable(false))
            try {
                settings.set(AppSetting.SMART_SUGGESTIONS, true)
                fail("the write should fail")
            } catch (_: IOException) {
                // Expected: the directory refuses the new file.
            } finally {
                directory.setWritable(true)
            }
            assertEquals(false, settings[AppSetting.SMART_SUGGESTIONS])
            assertEquals(false, settings.flow(AppSetting.SMART_SUGGESTIONS).first())
            settings.set(AppSetting.SMART_SUGGESTIONS, true)
            assertEquals(true, relaunch()[AppSetting.SMART_SUGGESTIONS])
        }

    @Test
    fun `writes from many places at once all land`() =
        runTest {
            val settings = open()
            withContext(Dispatchers.Default) {
                (1..40)
                    .map { n ->
                        async {
                            settings.set(AppSetting.TIP_SHOWN_COUNT, n)
                            settings.set(AppSetting.SHAKE_LAST_TRIGGER, n.toDouble())
                            // A device-only setting, in the other file.
                            settings.set(AppSetting.OPEN_LIST_ID, n.toString())
                        }
                    }.awaitAll()
            }
            val reads = listOf(settings[AppSetting.TIP_SHOWN_COUNT].toString(), settings[AppSetting.OPEN_LIST_ID])
            val again = relaunch()
            // Whichever write was last in each file is what's in memory and on disk.
            assertEquals(reads, listOf(again[AppSetting.TIP_SHOWN_COUNT].toString(), again[AppSetting.OPEN_LIST_ID]))
            assertTrue(again[AppSetting.SHAKE_LAST_TRIGGER] in 1.0..40.0)
        }

    @Test
    fun `the settings files sit beside the preference store's and neither reads the other's`() =
        runTest {
            val settings = open()
            settings.set(AppSetting.APP_STYLE, AppStyle.TINT)
            settings.set(AppSetting.OPEN_LIST_ID, "list")
            val prefs = DataStorePreferenceStore.open(directory, scope())
            prefs.putString("clearlist.coopQueue.user-a.deletes", "[]")
            prefs.putString("clearlist.pendingItemDelete", "ID")
            prefs.flush()
            assertEquals(emptySet<String>(), prefs.keys("clearlist.appStyle"))
            closeAll()
            assertEquals(
                setOf(
                    DataStoreFiles.BACKED_UP_SETTINGS,
                    DataStoreAppSettings.DEVICE_FILE_NAME + DataStoreFiles.SUFFIX,
                    DataStorePreferenceStore.DEVICE_FILE + DataStoreFiles.SUFFIX,
                    DataStorePreferenceStore.fileName("clearlist.coopQueue.user-a.deletes") + DataStoreFiles.SUFFIX,
                ),
                directory
                    .listFiles()
                    .orEmpty()
                    .map { it.name }
                    .toSet(),
            )
            val reopened = DataStorePreferenceStore.open(directory, scope())
            assertEquals(setOf("clearlist.pendingItemDelete"), reopened.keys("clearlist.p"))
            assertEquals(AppStyle.TINT, open()[AppSetting.APP_STYLE])
        }
}
