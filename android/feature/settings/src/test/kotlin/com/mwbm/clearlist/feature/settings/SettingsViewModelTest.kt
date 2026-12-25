package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.crypto.tink.Aead
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.AiScanConsent
import com.mwbm.clearlist.core.data.AiScanNotice
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CalendarEvent
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.FakeCalendarEvents
import com.mwbm.clearlist.core.data.FakeListAlertPrefsStore
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.InMemoryStore
import com.mwbm.clearlist.core.data.PushMessaging
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.data.ReceiptAiSettings
import com.mwbm.clearlist.core.data.RecordingListAlertsHost
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.data.SettingsAccount
import com.mwbm.clearlist.core.data.SharedListAlertsSettings
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TravelDetectionService
import com.mwbm.clearlist.core.data.UnassignedListsBackup
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAisleMemoryStore
import com.mwbm.clearlist.core.database.RoomHomeCardsStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.datastore.DataStoreAppSettings
import com.mwbm.clearlist.core.datastore.DataStoreFiles
import com.mwbm.clearlist.core.datastore.EncryptedAnthropicKeyStore
import com.mwbm.clearlist.core.datastore.EncryptedSecretStore
import com.mwbm.clearlist.core.datastore.SecretKeyProvider
import com.mwbm.clearlist.core.featureslogic.LearnedRoutes
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.ShoppingPath
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AccountDeletionAttempt
import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskClients
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.core.sync.ListAlerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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

    /** When the stored routes and purchases were made. */
    private val t0 = Instant.parse("2026-10-28T09:00:00Z")

    /**
     * The test's clock: Dispatchers.Main runs on it from the start (so `runTest` does too), and so does the database,
     * whose results then never reach Dispatchers.Main from a thread of their own as the test ends.
     */
    private val scheduler = TestCoroutineScheduler()

    @Before
    fun mainOnTheTestClock() {
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
    }

    /** The app's database, in memory: the learned routes, the purchase history and the lists Settings ▸ Data reads. */
    private val db: ClearlistDatabase by lazy {
        inMemoryClearlistDatabase(ApplicationProvider.getApplicationContext<Context>(), StandardTestDispatcher(scheduler))
    }
    private val routes by lazy { RoomAisleMemoryStore(db) }
    private val history by lazy { RoomPurchaseHistoryStore(db) }
    private val lists by lazy { RoomListStore(db) }

    /** The device's calendar (no access until a test gives it), and the trips Home's card reads. */
    private val calendar = FakeCalendarEvents()
    private val trips by lazy { RoomHomeCardsStore(db) }

    /** How often Back Up Unassigned Personal Lists started the personal backup. */
    private var backups = 0

    /** The screens' view models, cleared (their reads of the database stopped) before the database closes. */
    private val viewModels = ViewModelStore()

    @After
    fun tearDown() {
        viewModels.clear()
        db.close()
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

    /** The personal key's encrypted store, in the test's folder, sealed with a key in memory (Robolectric has no Keystore). */
    private val secretKey = SoftwareKey()
    private val secretsFile: File get() = File(folder.root, EncryptedSecretStore.FILE_NAME)
    private val keys by lazy { EncryptedAnthropicKeyStore(EncryptedSecretStore(secretsFile, storeScope, secretKey)) }

    /** The accounts past the AI scan notice, in memory. */
    private val aiNotice =
        object : AiScanNoticeStore {
            val records = mutableMapOf<String, AiScanConsent>()

            override fun record(scope: String) = records[scope]

            override fun accept(scope: String) {
                records[scope] =
                    AiScanConsent(
                        accepted = true,
                        timestampMillis = 1_798_000_000_000L,
                        noticeVersion = AiScanNotice.NOTICE_VERSION,
                    )
            }

            override fun forget(scope: String) {
                records -= scope
            }
        }

    /** The month's allowance the server reports, and how often it was asked. */
    private var serverBalance: ScanBalance? = null
    private var balanceRequests = 0

    /**
     * Settings as it opens: [settings] (the app's DataStore by default), signed in as [user] or not, the personal key
     * in [anthropicKeys] (the encrypted store by default).
     */
    private suspend fun TestScope.screen(
        signedIn: Boolean = false,
        deletion: AccountDeletionAttempt? = null,
        settings: AppSettings? = null,
        anthropicKeys: AnthropicKeyStore = keys,
        asks: AskClients = AskClients { null },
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
            RecordingListAlertsHost(
                authenticated = { auth.isAuthenticated },
                scope = { auth.accountScope },
                onRegister = { token, _, _ -> registered += token },
                onUnregister = { token -> unregistered += token },
            )
        val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
        val engine = SharedListSyncEngine(auth, backend, InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        runCurrent()
        val push = PushRegistration(messaging, alerts) { notificationsAllowed }
        val allowance =
            ScanAllowance(auth, {
                balanceRequests++
                serverBalance ?: throw IOException("offline")
            }, backgroundScope)
        val factory =
            viewModelFactory {
                initializer {
                    SettingsViewModel(
                        store,
                        SettingsAccount(auth, engine, alerts, backgroundScope),
                        SharedListAlertsSettings(prefs, push, backgroundScope),
                        routes,
                        history,
                        lists,
                        // The key's reads and writes on the test's clock: the store waits for the disk as they run.
                        ReceiptAiSettings(allowance, anthropicKeys, UnconfinedTestDispatcher(testScheduler), aiNotice) {
                            if (auth.isAuthenticated) auth.accountScope else null
                        },
                        UnassignedListsBackup(auth, lists, { backups++ }, backgroundScope),
                        TravelDetectionService(calendar, trips, { Instant.parse("2026-10-30T12:00:00Z") }) { ZoneOffset.UTC },
                        V2Switch(store, isOffered = true),
                        asks,
                    )
                }
            }
        val vm = ViewModelProvider.create(viewModels, factory)[UUID.randomUUID().toString(), SettingsViewModel::class]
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
                    AppSetting.ITEM_PICTURES to true,
                    AppSetting.SHAKE_ENABLED to true,
                    AppSetting.KEEP_SCREEN_ON to true,
                    AppSetting.AI_ENABLED to false,
                    AppSetting.AI_ADDING_ITEMS to true,
                    AppSetting.AI_READING_LISTS to true,
                    AppSetting.AI_READING_SPENDING to true,
                    AppSetting.AI_CREATING_LISTS to true,
                    AppSetting.AI_CHECKING_OFF to true,
                    AppSetting.TRAVEL_DETECTION_ENABLED to true,
                    AppSetting.SMART_SUGGESTIONS to true,
                    // Holiday plan M5: Settings ▸ Travel ▸ Shift Later Plans (ViewsSettingsView.swift:756).
                    AppSetting.SHIFT_LATER_PLANS to true,
                    // Holiday plan M9a: Settings ▸ Travel ▸ Leave Reminders (ViewsSettingsView.swift:764), on by default.
                    AppSetting.LEAVE_REMINDERS to true,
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
                    "clearlist.itemPictures" to false,
                    "clearlist.shakeEnabled" to false,
                    "clearlist.keepScreenOn" to false,
                    "clearlist.ai.enabled" to true,
                    "clearlist.ai.addingItems" to false,
                    "clearlist.ai.readingLists" to false,
                    "clearlist.ai.readingSpending" to false,
                    "clearlist.ai.creatingLists" to false,
                    "clearlist.ai.checkingOff" to false,
                    "clearlist.travelDetectionEnabled" to false,
                    "clearlist.smartSuggestions" to false,
                    "clearlist.trip.shiftLaterPlans" to false,
                    "clearlist.trip.leaveReminders" to false,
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
    fun `Cross Out With starts on Double Tap, is stored as iOS stores it, and follows a change made elsewhere`() =
        runTest {
            val screen = screen()
            assertEquals(CrossOutGesture.DOUBLE_TAP, screen.state.crossOutGesture)
            screen.vm.setCrossOutGesture(CrossOutGesture.LONG_PRESS)
            eventually { screen.state.crossOutGesture == CrossOutGesture.LONG_PRESS }
            assertEquals(CrossOutGesture.LONG_PRESS, screen.settings[AppSetting.CROSS_OUT_GESTURE])
            screen.settings.set(AppSetting.CROSS_OUT_GESTURE, CrossOutGesture.DOUBLE_TAP)
            eventually { screen.state.crossOutGesture == CrossOutGesture.DOUBLE_TAP }
            screen.vm.setCrossOutGesture(CrossOutGesture.LONG_PRESS)
            eventually { screen.state.crossOutGesture == CrossOutGesture.LONG_PRESS }
            assertEquals("longPress", onDisk()["clearlist.crossOutGesture"])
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

    /** iOS Scan Calendar Now (ViewsSettingsView.swift:723-731): new trips saved for Home, counted in the alert. */
    @Test
    fun `scan calendar now keeps the calendar's new trips and says how many`() =
        runTest {
            calendar.access = true
            val now = Instant.parse("2026-10-30T12:00:00Z")
            calendar.events +=
                CalendarEvent("7", "Flight to Lisbon", null, null, now.plusSeconds(13 * 86_400), now.plusSeconds(17 * 86_400), false)
            calendar.events += CalendarEvent("8", "Dentist", null, null, now.plusSeconds(86_400), now.plusSeconds(90_000), false)
            val screen = screen()
            screen.vm.scanCalendarNow()
            eventually { screen.state.travelScanFound == 1 }
            assertEquals(listOf("Lisbon"), trips.pendingTrips().first().map { it.destination })
            screen.vm.travelScanSeen()
            assertNull(screen.state.travelScanFound)

            // Again: nothing new.
            screen.vm.scanCalendarNow()
            eventually { screen.state.travelScanFound == 0 }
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
            assertEquals(ErrorText.CONNECTION, screen.account.error)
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

    /**
     * Back Up Unassigned Personal Lists (iOS `adoptUnassignedPersonalLists`, then `SupabaseSyncService.syncAll`): the
     * lists made signed out become the account's in Room, then the backup starts; another account's stay its own.
     */
    @Test
    fun `Back Up Unassigned Personal Lists gives the account the lists made signed out, then backs them up`() =
        runTest {
            val screen = screen(signedIn = true)
            val before = ClearList(name = "Before sign-in", backupAccountScope = ClearList.UNASSIGNED_SCOPE)
            val theirs = ClearList(name = "Theirs", backupAccountScope = "someone-else")
            lists.insertList(before)
            lists.insertList(theirs)
            screen.vm.backUpUnassignedLists()
            eventually { backups == 1 }
            val account = user.lowercase()
            assertEquals(account, lists.list(before.key)?.backupAccountScope)
            assertEquals("someone-else", lists.list(theirs.key)?.backupAccountScope)
            assertNull(screen.account.error)
        }

    @Test
    fun `signed out, backing up says so and adopts nothing`() =
        runTest {
            val screen = screen(signedIn = false)
            val before = ClearList(name = "Before sign-in", backupAccountScope = ClearList.UNASSIGNED_SCOPE)
            lists.insertList(before)
            screen.vm.backUpUnassignedLists()
            eventually { screen.account.error != null }
            assertEquals("Not signed in to Supabase.", screen.account.error)
            assertEquals(ClearList.UNASSIGNED_SCOPE, lists.list(before.key)?.backupAccountScope)
            assertEquals(0, backups)
        }

    @Test
    fun `while a deletion is pending Sign Out is off, and asking anyway says why`() =
        runTest {
            val screen = screen(signedIn = true, deletion = AccountDeletionAttempt(user.lowercase(), "jwt", "id-token", "nonce"))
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

    // Learned Shopping Routes and Data (ViewsSettingsView.swift:478-549, :807-861, :942-981)

    @Test
    fun `learned routes come from the device newest first, named and badged as iOS shows them, and Reset forgets one`() =
        runTest {
            val memory = db.aisleMemoryDao()
            memory.upsertLayout(LearnedStoreLayout("sainsbury's", listOf("produce"), 0.67, 4, t0).toEntity())
            memory.upsertLayout(LearnedStoreLayout("tesco extra", listOf("dairy"), 0.92, 8, t0.plusSeconds(60)).toEntity())
            memory.upsertLayout(LearnedStoreLayout("corner shop", listOf("dairy"), 0.45, 3, t0.minusSeconds(60)).toEntity())
            repeat(
                3,
            ) { trip ->
                memory.upsertPath(
                    ShoppingPath("tesco extra", listOf("dairy", "frozen"), 4, t0.plusSeconds(trip.toLong())).toEntity(),
                )
            }
            val screen = screen()
            eventually { screen.state.data.routes.size == 3 }
            assertEquals(
                listOf(
                    LearnedRoutes.Row("tesco extra", "Tesco Extra", 8, 92, LearnedRoutes.Badge.GREEN),
                    LearnedRoutes.Row("sainsbury's", "Sainsbury's", 4, 67, LearnedRoutes.Badge.ORANGE),
                    LearnedRoutes.Row("corner shop", "Corner Shop", 3, 45, LearnedRoutes.Badge.RED),
                ),
                screen.state.data.routes,
            )

            screen.vm.resetRoute("tesco extra")
            eventually { screen.state.data.routes.size == 2 }
            assertEquals(
                listOf("sainsbury's", "corner shop"),
                screen.state.data.routes
                    .map { it.storeName },
            )
            assertNull(routes.learnedLayout("Tesco Extra"))
            assertTrue("its trips go with it", memory.paths("tesco extra").isEmpty())

            // A route learned while Settings shows appears in it.
            repeat(3) { trip -> routes.recordPath(ShoppingPath("Aldi", listOf("produce", "dairy"), 5, t0.plusSeconds(600L + trip))) }
            eventually {
                screen.state.data.routes
                    .firstOrNull()
                    ?.title == "Aldi"
            }
        }

    @Test
    fun `Clear Purchase History counts list check-offs only, removes every record, then says Cleared`() =
        runTest {
            history.save(PurchaseRecord.create("Milk", 1.0, "each", t0, listName = "Groceries"))
            history.save(PurchaseRecord.create("Bread", 1.0, "each", t0, listName = "Groceries"))
            // A receipt line an older iOS build kept: cleared too, never counted (:903-908).
            history.save(PurchaseRecord(itemName = "eggs", quantity = 1.0, unit = "each", purchasedAt = t0, storeName = "Tesco"))
            val screen = screen()
            eventually { screen.state.data.historyCount == 2 }
            assertTrue(screen.state.data.canClearHistory)
            assertFalse(screen.state.data.historyCleared)

            screen.vm.clearHistory()
            eventually { screen.state.data.historyCleared && screen.state.data.historyCount == 0 }
            assertFalse(screen.state.data.canClearHistory)
            assertEquals(emptyList<PurchaseRecord>(), history.all())

            // Ticked off again meanwhile: counted.
            history.save(PurchaseRecord.create("Milk", 1.0, "each", t0, listName = "Groceries"))
            eventually { screen.state.data.historyCount == 1 }
            assertTrue(screen.state.data.canClearHistory)
        }

    @Test
    fun `with no purchase history Clear is off, Empty rather than Cleared, and Settings writes nothing`() =
        runTest {
            val data = screen().state.data
            runCurrent()
            assertEquals(0, data.historyCount)
            assertFalse(data.historyCleared)
            assertFalse(data.canClearHistory)
            assertEquals(emptyList<LearnedRoutes.Row>(), data.routes)
            assertEquals(emptyMap<String, Any>(), onDisk())
        }

    @Test
    fun `Export All Lists counts every list this account sees, archived and templates too, and writes them out as iOS's text`() =
        runTest {
            lists.insertList(
                ClearList(name = "Weekly Shop", emoji = "🛒", listType = ListType.GROCERY, updatedAt = t0),
                listOf(
                    ListItem(name = "Milk", emoji = "🥛", quantity = 2.0, unit = "L", sortOrder = 1),
                    ListItem(name = "Bread", emoji = "🍞", sortOrder = 0),
                    ListItem(name = "Eggs", emoji = "🥚", isChecked = true, checkedAt = t0),
                ),
            )
            lists.insertList(ClearList(name = "Party", emoji = "🎉", isTemplate = true, updatedAt = t0.plusSeconds(60)))
            lists.insertList(
                ClearList(name = "Weekend away", emoji = "🏕️", isArchived = true, updatedAt = t0.minusSeconds(60)),
                listOf(ListItem(name = "Tent", emoji = "⛺️")),
            )
            // Another account's shared copy: not this account's to export.
            lists.insertList(
                ClearList(name = "Their list", isSharedRemotely = true, sharedAccountScope = "someone-else", updatedAt = t0),
                listOf(ListItem(name = "Secret")),
            )
            val screen = screen()
            eventually { screen.state.data.listCount == 3 }
            assertTrue(screen.state.data.canExportLists)

            screen.vm.exportLists()
            eventually { screen.state.data.listsExport != null }
            assertEquals(
                listOf(
                    "ClearList Export",
                    "",
                    "🎉 Party",
                    "─────────",
                    "",
                    "🛒 Weekly Shop",
                    "───────────────",
                    "☐ 🍞 Bread",
                    "☐ 🥛 Milk (2 L)",
                    "☑ 🥚 Eggs",
                    "",
                    "🏕️ Weekend away",
                    "────────────────",
                    "☐ ⛺️ Tent",
                    "",
                ).joinToString("\n"),
                screen.state.data.listsExport,
            )
            screen.vm.listsExportShared()
            assertNull(screen.state.data.listsExport)
        }

    @Test
    fun `without a list Export All Lists is off and makes nothing`() =
        runTest {
            val screen = screen()
            runCurrent()
            assertEquals(0, screen.state.data.listCount)
            assertFalse(screen.state.data.canExportLists)
            screen.vm.exportLists()
            runCurrent()
            withContext(Dispatchers.IO) { Thread.sleep(50) }
            runCurrent()
            assertNull(screen.state.data.listsExport)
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

    // Receipt AI (ViewsSettingsView.swift:586-673)

    @Test
    fun `signed out, Receipt AI asks for no AI scans and isn't active without a key`() =
        runTest {
            serverBalance = ScanBalance.of(3)
            val screen = screen()
            runCurrent()
            assertNull(screen.state.receiptAi.balance)
            assertEquals(0, balanceRequests)
            assertEquals("", screen.state.receiptAi.keyDraft)
            assertFalse(screen.state.receiptAi.hasSavedKey)
            assertFalse(screen.state.isReceiptAiActive)
            assertFalse(screen.state.receiptAi.canSaveKey)
            assertFalse(screen.state.receiptAi.canClearKey)
        }

    @Test
    fun `signed in, the month's AI scans are asked for as Settings opens, and receipt AI is active`() =
        runTest {
            val resets = Instant.parse("2026-11-01T00:00:00Z")
            serverBalance = ScanBalance.of(3, 4, resets)
            val screen = screen(signedIn = true, settings = InMemoryAppSettings())
            eventually { screen.state.receiptAi.balance != null }
            assertEquals(ScanBalance(3, 4, resets), screen.state.receiptAi.balance)
            assertEquals(1, balanceRequests)
            assertTrue(screen.state.isReceiptAiActive)
            assertFalse(screen.state.receiptAi.hasSavedKey)
        }

    @Test
    fun `a saved key fills the field as Settings opens, and makes receipt AI active signed out`() =
        runTest {
            keys.save("sk-ant-api03-saved")
            val screen = screen(settings = InMemoryAppSettings())
            runCurrent()
            assertEquals("sk-ant-api03-saved", screen.state.receiptAi.keyDraft)
            assertTrue(screen.state.receiptAi.hasSavedKey)
            assertTrue(screen.state.isReceiptAiActive)
            assertTrue(screen.state.receiptAi.canClearKey)
        }

    @Test
    fun `Save Key stores the key trimmed and encrypted, says Saved for two seconds, and survives a restart`() =
        runTest {
            val screen = screen(settings = InMemoryAppSettings())
            screen.vm.editKey(" \tsk-ant-api03-abc123 \t")
            assertTrue(screen.state.receiptAi.canSaveKey)
            screen.vm.saveKey()
            runCurrent()
            assertTrue(screen.state.receiptAi.keySaved)
            assertTrue(screen.state.receiptAi.hasSavedKey)
            assertTrue(screen.state.isReceiptAiActive)
            assertEquals("sk-ant-api03-abc123", keys.apiKey)
            // What's typed stays as typed, as iOS leaves the field.
            assertEquals(" \tsk-ant-api03-abc123 \t", screen.state.receiptAi.keyDraft)

            advanceTimeBy(SettingsViewModel.KEY_SAVED_MILLIS - 1)
            runCurrent()
            assertTrue(screen.state.receiptAi.keySaved)
            advanceTimeBy(2)
            runCurrent()
            assertFalse(screen.state.receiptAi.keySaved)

            // Sealed on disk, and read back by the next launch with the same device key.
            assertFalse(secretsFile.readBytes().toString(Charsets.ISO_8859_1).contains("sk-ant-api03"))
            storeScope.coroutineContext.job.cancelAndJoin()
            val relaunch = CoroutineScope(Dispatchers.IO + SupervisorJob())
            try {
                assertEquals(
                    "sk-ant-api03-abc123",
                    EncryptedAnthropicKeyStore(EncryptedSecretStore(secretsFile, relaunch, secretKey)).apiKey,
                )
            } finally {
                relaunch.cancel()
            }
        }

    @Test
    fun `Forget AI Scan Choice withdraws Continue so the notice shows again, and the row goes`() =
        runTest {
            val first = screen(signedIn = true, settings = InMemoryAppSettings())
            runCurrent()
            assertFalse("no row until the notice was continued", first.state.receiptAi.aiChoiceRemembered)
            AiScanNotice.accept(first.auth.accountScope, aiNotice)
            viewModels.clear()
            val screen = screen(signedIn = true, settings = InMemoryAppSettings())
            runCurrent()
            assertTrue(screen.state.receiptAi.aiChoiceRemembered)
            assertFalse(AiScanNotice.needed(screen.auth.accountScope, aiNotice))
            screen.vm.forgetAiChoice()
            assertFalse(screen.state.receiptAi.aiChoiceRemembered)
            assertTrue("the notice shows again before the next scan", AiScanNotice.needed(screen.auth.accountScope, aiNotice))
        }

    @Test
    fun `Forget AI Scan Choice also withdraws the server's agreement to read recipes`() =
        runTest {
            val sent = mutableListOf<String>()
            val client =
                AskClient { body, _ ->
                    sent += body.toString()
                    HttpResponse(200, """{"v":1,"available":true,"consent":false,"consent_version":1}""")
                }
            val screen = screen(signedIn = true, settings = InMemoryAppSettings(), asks = AskClients { client })
            runCurrent()
            screen.vm.forgetAiChoice()
            runCurrent()
            assertEquals(listOf("""{"op":"recipe_consent","version":null}"""), sent)
        }

    @Test
    fun `signed out there is no AI choice to forget`() =
        runTest {
            val screen = screen(settings = InMemoryAppSettings())
            runCurrent()
            screen.vm.forgetAiChoice()
            assertFalse(screen.state.receiptAi.aiChoiceRemembered)
        }

    @Test
    fun `the field's clear button empties it and removes the saved key`() =
        runTest {
            keys.save("sk-ant-api03-saved")
            val screen = screen(settings = InMemoryAppSettings())
            runCurrent()
            assertTrue(screen.state.receiptAi.hasSavedKey)
            screen.vm.clearKey()
            assertEquals("", screen.state.receiptAi.keyDraft)
            runCurrent()
            assertFalse(screen.state.receiptAi.hasSavedKey)
            assertTrue("iOS's saveAPIKey says Saved for a removal too", screen.state.receiptAi.keySaved)
            assertNull(keys.apiKey)
            assertFalse(screen.state.isReceiptAiActive)
            assertFalse(screen.state.receiptAi.canSaveKey)
        }

    @Test
    fun `a blank key can't be saved, and spaces alone are blank`() =
        runTest {
            val screen = screen(settings = InMemoryAppSettings())
            screen.vm.editKey(" \t ")
            assertFalse(screen.state.receiptAi.canSaveKey)
            assertTrue(screen.state.receiptAi.canClearKey)
        }

    @Test
    fun `a key that can't be stored never says Saved`() =
        runTest {
            val failing =
                object : AnthropicKeyStore {
                    override val apiKey: String? = null

                    override fun save(entered: String): Unit = throw IOException("Keystore unavailable")
                }
            val screen = screen(settings = InMemoryAppSettings(), anthropicKeys = failing)
            screen.vm.editKey("sk-ant-api03-abc")
            screen.vm.saveKey()
            runCurrent()
            assertFalse(screen.state.receiptAi.keySaved)
            assertFalse(screen.state.receiptAi.hasSavedKey)
            assertEquals("sk-ant-api03-abc", screen.state.receiptAi.keyDraft)
        }
}

/**
 * AES-GCM with a key in memory, sealing as Tink's Android Keystore AEAD does (12-byte IV first, 128-bit tag), which
 * Robolectric can't provide (as `:core:datastore`'s tests do).
 */
private class SoftwareKey : SecretKeyProvider {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    override fun aead(): Aead =
        object : Aead {
            override fun encrypt(
                plaintext: ByteArray,
                associatedData: ByteArray,
            ): ByteArray {
                val iv = ByteArray(12).also(SecureRandom()::nextBytes)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(associatedData)
                return iv + cipher.doFinal(plaintext)
            }

            override fun decrypt(
                ciphertext: ByteArray,
                associatedData: ByteArray,
            ): ByteArray {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ciphertext, 0, 12))
                cipher.updateAAD(associatedData)
                return cipher.doFinal(ciphertext, 12, ciphertext.size - 12)
            }
        }
}
