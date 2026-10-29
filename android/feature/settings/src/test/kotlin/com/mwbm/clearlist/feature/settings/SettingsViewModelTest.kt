package com.mwbm.clearlist.feature.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.FakeListAlertPrefsStore
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.InMemoryStore
import com.mwbm.clearlist.core.data.PushMessaging
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.data.SettingsAccount
import com.mwbm.clearlist.core.data.SharedListAlertsSettings
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.datastore.DataStoreAppSettings
import com.mwbm.clearlist.core.datastore.DataStoreFiles
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.network.AccountDeletionAttempt
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.NetworkErrorText
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Settings' view model (iOS `SettingsView`, ViewsSettingsView.swift) over the app's own settings store, DataStore in
 * a folder of the test's (what's on disk is read back as another process would, once this one has closed it), and
 * Account over the real auth client, engine and list alerts, against the engine's scripted server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SettingsViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory: File get() = File(folder.root, DataStoreFiles.DIRECTORY)
    private val storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val backend = FakeBackend()
    private val user = "6F1C2B9E-0A4D-4C55-9B1E-2F3A4B5C6D7E"
    private val unregistered = mutableListOf<String>()

    /** The account's Shared List Alerts choices on the server, and the tokens registered for alerts. */
    private val prefs = FakeListAlertPrefsStore(ListAlertPrefs(itemsGiven = true, itemsCollected = false))
    private val registered = mutableListOf<String>()
    private var notificationsAllowed = false
    private val messaging =
        object : PushMessaging {
            override val isAvailable = true

            override suspend fun token() = "fcm-token-1"
        }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        storeScope.cancel()
    }

    private class Screen(
        val vm: SettingsViewModel,
        val settings: AppSettings,
        val auth: AuthClient,
        val alerts: ListAlerts,
    ) {
        val state: SettingsState get() = vm.state.value
        val account: AccountRows get() = vm.state.value.account
    }

    /** Settings as it opens: [settings] (the app's DataStore by default), signed in as [user] or not. */
    private suspend fun TestScope.screen(
        signedIn: Boolean = false,
        deletion: AccountDeletionAttempt? = null,
        settings: AppSettings? = null,
    ): Screen {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val store = settings ?: DataStoreAppSettings.open(directory, storeScope)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, user).takeIf { signedIn }, deletion),
                backgroundScope,
            )
        val host =
            object : ListAlertsHost {
                override val isAuthenticated get() = auth.isAuthenticated
                override val accountScope get() = auth.accountScope

                override suspend fun notifyList(
                    listId: UUID,
                    kind: ListAlertKind,
                    itemIds: List<UUID>,
                ) = NotifyReply(200, "{}")

                override suspend fun registerPushDevice(
                    token: String,
                    environment: String,
                    platform: PushPlatform,
                ) {
                    registered += token
                }

                override suspend fun unregisterPushDevice(token: String) {
                    unregistered += token
                }

                override fun hasUnsentItems(listId: UUID) = false
            }
        val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
        val engine = SharedListSyncEngine(auth, backend, InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        runCurrent()
        val push = PushRegistration(messaging, alerts) { notificationsAllowed }
        val vm =
            SettingsViewModel(
                store,
                SettingsAccount(auth, engine, alerts, backgroundScope),
                SharedListAlertsSettings(prefs, push, backgroundScope),
            )
        runCurrent()
        return Screen(vm, store, auth, alerts)
    }

    /** Waits, in real time, until [condition] holds: DataStore saves on its own threads. */
    private suspend fun TestScope.eventually(condition: () -> Boolean) {
        repeat(500) {
            runCurrent()
            if (condition()) return
            withContext(Dispatchers.IO) { Thread.sleep(10) }
        }
        fail("never happened")
    }

    /** The settings files' contents by key once this process has let go of them: what the next launch reads. */
    private suspend fun onDisk(): Map<String, Any> {
        storeScope.coroutineContext.job.cancelAndJoin()
        val values = mutableMapOf<String, Any>()
        for (name in listOf(DataStoreAppSettings.FILE_NAME, DataStoreAppSettings.DEVICE_FILE_NAME)) {
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val file = File(directory, name + DataStoreFiles.SUFFIX)
            if (file.exists()) {
                val preferences: Preferences = PreferenceDataStoreFactory.create(scope = scope) { file }.data.first()
                values += preferences.asMap().mapKeys { it.key.name }
            }
            scope.coroutineContext.job.cancelAndJoin()
        }
        return values
    }

    // The settings

    @Test
    fun `before anything is chosen every row shows iOS's default`() =
        runTest {
            val screen = screen()
            val state = screen.state
            assertEquals(AppStyle.NATIVE, state.style)
            assertEquals(AppColorScheme.SYSTEM, state.colorScheme)
            assertEquals("", state.defaultAccentHex)
            assertEquals("GBP", state.currencyCode)
            assertEquals(ListType.GROCERY, state.defaultListType)
            assertEquals(
                mapOf(
                    AppSetting.SHAKE_ENABLED to true,
                    AppSetting.KEEP_SCREEN_ON to true,
                    AppSetting.AUTO_DETECT_RECEIPTS to false,
                    AppSetting.AI_ENABLED to false,
                    AppSetting.AI_ADDING_ITEMS to true,
                    AppSetting.AI_READING_LISTS to true,
                    AppSetting.AI_READING_SPENDING to true,
                    AppSetting.AI_CREATING_LISTS to true,
                    AppSetting.AI_CHECKING_OFF to true,
                    AppSetting.TRAVEL_DETECTION_ENABLED to true,
                    AppSetting.SMART_SUGGESTIONS to true,
                ),
                state.switches,
            )
            assertFalse(state.showsAiPermissions)
            assertFalse(state.account.isSignedIn)
            // Nothing is written by opening Settings.
            assertEquals(emptyMap<String, Any>(), onDisk())
        }

    @Test
    fun `each row writes its own iOS key, the value stored as iOS stores it`() =
        runTest {
            val screen = screen()
            screen.vm.setStyle(AppStyle.TINT)
            screen.vm.setColorScheme(AppColorScheme.DARK)
            screen.vm.setDefaultAccent("#FF6B6B")
            screen.vm.setCurrency("EUR")
            screen.vm.setDefaultListType(ListType.TODO)
            for (switch in SettingsViewModel.SWITCHES) screen.vm.setSwitch(switch, !switch.default)
            eventually {
                SettingsViewModel.SWITCHES.all { screen.state.isOn(it) != it.default } &&
                    screen.state.defaultListType == ListType.TODO
            }
            with(screen.state) {
                assertEquals(AppStyle.TINT, style)
                assertEquals(AppColorScheme.DARK, colorScheme)
                assertEquals("#FF6B6B", defaultAccentHex)
                assertEquals("EUR", currencyCode)
            }
            assertEquals(
                mapOf(
                    "clearlist.appStyle" to "tint",
                    "clearlist.colorScheme" to "dark",
                    "clearlist.defaultAccentHex" to "#FF6B6B",
                    "clearlist.currencyCode" to "EUR",
                    "clearlist.defaultListType" to "todo",
                    "clearlist.shakeEnabled" to false,
                    "clearlist.keepScreenOn" to false,
                    "clearlist.autoDetectReceipts" to true,
                    "clearlist.ai.enabled" to true,
                    "clearlist.ai.addingItems" to false,
                    "clearlist.ai.readingLists" to false,
                    "clearlist.ai.readingSpending" to false,
                    "clearlist.ai.creatingLists" to false,
                    "clearlist.ai.checkingOff" to false,
                    "clearlist.travelDetectionEnabled" to false,
                    "clearlist.smartSuggestions" to false,
                ),
                onDisk(),
            )
        }

    @Test
    fun `choosing Auto again stores no colour, and each of the five styles and three schemes stores its name`() =
        runTest {
            val screen = screen()
            screen.vm.setDefaultAccent("#5856D6")
            eventually { screen.state.defaultAccentHex == "#5856D6" }
            screen.vm.setDefaultAccent("")
            for (style in AppStyle.entries) {
                screen.vm.setStyle(style)
                eventually { screen.state.style == style }
                assertEquals(style, screen.settings[AppSetting.APP_STYLE])
            }
            for (scheme in AppColorScheme.entries) {
                screen.vm.setColorScheme(scheme)
                eventually { screen.state.colorScheme == scheme }
            }
            for (type in ListType.entries) {
                screen.vm.setDefaultListType(type)
                eventually { screen.state.defaultListType == type }
            }
            eventually { screen.state.defaultAccentHex == "" }
            val stored = onDisk()
            assertEquals("", stored["clearlist.defaultAccentHex"])
            assertEquals("compact", stored["clearlist.appStyle"])
            assertEquals("dark", stored["clearlist.colorScheme"])
            assertEquals("general", stored["clearlist.defaultListType"])
        }

    @Test
    fun `AI & Automation's five switches show only while it is on, and keep their values while it is off`() =
        runTest {
            val screen = screen()
            val ai = AiSettings(screen.settings)
            screen.vm.setSwitch(AiSettings.MASTER, true)
            eventually { screen.state.showsAiPermissions }
            assertTrue(ai.canReadLists)
            screen.vm.setSwitch(AppSetting.AI_READING_LISTS, false)
            eventually { !screen.state.isOn(AppSetting.AI_READING_LISTS) }
            assertFalse(ai.canReadLists)
            assertTrue(ai.canAddItems)

            screen.vm.setSwitch(AiSettings.MASTER, false)
            eventually { !screen.state.showsAiPermissions }
            assertFalse(ai.canAddItems)
            assertFalse(screen.state.isOn(AppSetting.AI_READING_LISTS))
            assertTrue(screen.state.isOn(AppSetting.AI_ADDING_ITEMS))

            screen.vm.setSwitch(AiSettings.MASTER, true)
            eventually { screen.state.showsAiPermissions }
            assertFalse(ai.canReadLists)
            assertTrue(ai.canAddItems)
        }

    @Test
    fun `a setting changed elsewhere shows at once`() =
        runTest {
            val screen = screen()
            screen.settings.set(AppSetting.APP_STYLE, AppStyle.SOFT)
            screen.settings.set(AppSetting.AI_ENABLED, true)
            eventually { screen.state.style == AppStyle.SOFT && screen.state.showsAiPermissions }
        }

    @Test
    fun `a value that can't be saved leaves the row showing the stored one`() =
        runTest {
            val memory = InMemoryAppSettings()
            val failing =
                object : AppSettings by memory {
                    override suspend fun <T> set(
                        setting: AppSetting<T>,
                        value: T,
                    ) {
                        if (setting == AppSetting.KEEP_SCREEN_ON) throw IOException("disk full")
                        memory.set(setting, value)
                    }

                    override fun <T> flow(setting: AppSetting<T>): Flow<T> = memory.flow(setting)
                }
            val screen = screen(settings = failing)
            screen.vm.setSwitch(AppSetting.KEEP_SCREEN_ON, false)
            screen.vm.setSwitch(AppSetting.SHAKE_ENABLED, false)
            runCurrent()
            assertTrue(screen.state.isOn(AppSetting.KEEP_SCREEN_ON))
            assertFalse(screen.state.isOn(AppSetting.SHAKE_ENABLED))
        }

    @Test(expected = IllegalArgumentException::class)
    fun `only Settings' own switches can be set from it`() =
        runTest {
            screen().vm.setSwitch(AppSetting.SKIPPED_AUTH, true)
        }

    // Account

    @Test
    fun `signed out, Account offers Sign In and nothing else`() =
        runTest {
            val rows = screen().account
            assertFalse(rows.isSignedIn)
            assertEquals("", rows.nameDraft)
            assertNull(rows.savedName)
        }

    @Test
    fun `signed in, the profile's name fills the field, and Save is off until it changes`() =
        runTest {
            backend.displayName = "Sam"
            val screen = screen(signedIn = true)
            eventually { screen.account.nameDraft == "Sam" }
            assertTrue(screen.account.isSignedIn)
            assertEquals("Sam", screen.account.savedName)
            assertFalse(screen.account.canSaveName)
            screen.vm.editName("Sam  \n")
            assertFalse("the same name once trimmed", screen.account.canSaveName)
            screen.vm.editName("   ")
            assertFalse("a blank name", screen.account.canSaveName)
            screen.vm.editName("Sam Jones")
            assertTrue(screen.account.canSaveName)
        }

    @Test
    fun `Save sends the trimmed name and shows the tick until the name is edited again`() =
        runTest {
            backend.displayName = null
            val screen = screen(signedIn = true)
            assertEquals("", screen.account.nameDraft)
            assertTrue(backend.savedNames.isEmpty())
            screen.vm.editName("  Sam Jones ")
            screen.vm.saveName()
            eventually { screen.account.nameSaved }
            assertFalse(screen.account.isSavingName)
            assertEquals(listOf("Sam Jones"), backend.savedNames)
            assertEquals("Sam Jones", screen.account.savedName)
            assertFalse(screen.account.canSaveName)

            screen.vm.editName("Sam J")
            assertFalse(screen.account.nameSaved)
            assertTrue(screen.account.canSaveName)
        }

    @Test
    fun `a refused save shows iOS's words under the field and keeps what was typed`() =
        runTest {
            val screen = screen(signedIn = true)
            backend.failAt = "setName"
            screen.vm.editName("Sam Jones")
            screen.vm.saveName()
            eventually { screen.account.error != null }
            assertEquals(NetworkErrorText.CONNECTION_LOST, screen.account.error)
            assertFalse(screen.account.nameSaved)
            assertFalse(screen.account.isSavingName)
            assertEquals("Sam Jones", screen.account.nameDraft)

            // The next try clears it as it starts.
            backend.failAt = null
            screen.vm.saveName()
            assertNull(screen.account.error)
            eventually { screen.account.nameSaved }
        }

    @Test
    fun `the name field stops at the server's 60 characters, never splitting one`() =
        runTest {
            val screen = screen(signedIn = true)
            val long = "x".repeat(DisplayNames.MAX_LENGTH - 1) + "👍🏽" + "yz"
            screen.vm.editName(long)
            assertEquals(ServerBounds.text(long, DisplayNames.MAX_LENGTH), screen.account.nameDraft)
            assertEquals("x".repeat(DisplayNames.MAX_LENGTH - 1), screen.account.nameDraft)
        }

    @Test
    fun `Sign Out stops this phone's alerts, then signs out`() =
        runTest {
            val screen = screen(signedIn = true)
            screen.alerts.didRegister("fcm-token")
            runCurrent()
            screen.vm.signOut()
            eventually { !screen.account.isSignedIn }
            assertEquals(listOf("fcm-token"), unregistered)
            assertFalse(screen.auth.isAuthenticated)
            assertNull(screen.account.error)
        }

    @Test
    fun `while a deletion is pending Sign Out is off, and asking anyway says why`() =
        runTest {
            val screen = screen(signedIn = true, deletion = AccountDeletionAttempt(user.lowercase(), "jwt", "code", "id-token", "nonce"))
            assertTrue(screen.account.signOutBlocked)
            screen.vm.signOut()
            eventually { screen.account.error != null }
            assertTrue(screen.auth.isAuthenticated)
            assertTrue(screen.account.error!!.startsWith("Account deletion is in progress."))
        }

    // Shared List Alerts (ViewsComponentsListAlertsSection.swift)

    @Test
    fun `Shared List Alerts shows only signed in, its switches off until the account's choices are read`() =
        runTest {
            // One DataStore per file: the later screens keep their settings in memory.
            assertFalse(screen().state.alerts.isShown)
            val signedIn = screen(signedIn = true, settings = InMemoryAppSettings())
            val alerts = signedIn.state.alerts
            assertTrue(alerts.isShown && alerts.loaded)
            assertEquals(ListAlertPrefs(itemsGiven = true, itemsCollected = false), alerts.prefs)

            prefs.failLoad = true
            val unavailable = screen(signedIn = true, settings = InMemoryAppSettings()).state.alerts
            assertTrue(unavailable.isShown && unavailable.loadFailed && !unavailable.loaded)
            // Until they're read, the switches change nothing.
            screen(signedIn = true, settings = InMemoryAppSettings()).vm.setItemsGiven(false)
            runCurrent()
            assertTrue(prefs.saved.isEmpty())
        }

    @Test
    fun `a switch shows at once and is saved, and a save that fails puts it back and says so`() =
        runTest {
            val screen = screen(signedIn = true)
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            prefs.saveGate = gate
            screen.vm.setItemsCollected(true)
            assertTrue(screen.state.alerts.prefs.itemsCollected)
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf(ListAlertPrefs(itemsGiven = true, itemsCollected = true)), prefs.saved)
            assertFalse(screen.state.alerts.saveFailed)

            prefs.failSave = true
            screen.vm.setItemsGiven(false)
            runCurrent()
            assertEquals(ListAlertPrefs(itemsGiven = true, itemsCollected = true), screen.state.alerts.prefs)
            assertTrue(screen.state.alerts.saveFailed)
        }

    @Test
    fun `notifications turned on register this device for the account's alerts`() =
        runTest {
            val screen = screen(signedIn = true)
            screen.vm.notificationsAllowed()
            runCurrent()
            assertTrue(registered.isEmpty())
            notificationsAllowed = true
            screen.vm.notificationsAllowed()
            runCurrent()
            assertEquals(listOf("fcm-token-1"), registered)
        }
}
