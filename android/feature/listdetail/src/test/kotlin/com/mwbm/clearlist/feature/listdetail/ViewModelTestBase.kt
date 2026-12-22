package com.mwbm.clearlist.feature.listdetail

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.FakeSpeechRecognition
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ItemDeleteUndoFactory
import com.mwbm.clearlist.core.data.LinkPreviews
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NearbyPlace
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.PhotoPlaces
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.RecordingRealtimeSocket
import com.mwbm.clearlist.core.data.ServiceGate
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAisleMemoryStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomReceiptSuggestionStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.RoomUserCustomItemStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.LinkPreviewOutcome
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.platform.DeviceZoneChanges
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * The list screen's view model over the real Room store, repository and sync engine (against the engine's scripted
 * server and a fake realtime socket), signed in, everything on the test scheduler. The time is 10:00 UTC on 28
 * October 2026, so the chips are October's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class ViewModelTestBase {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    protected val backend: FakeBackend = FakeBackend()
    protected val settings: InMemoryAppSettings = InMemoryAppSettings()

    /** The app's preferences, where a pending item deletion is recorded. */
    protected val prefs: InMemoryPreferenceStore = InMemoryPreferenceStore()
    private val opened = mutableListOf<ClearlistDatabase>()
    protected val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")
    protected val now: Instant = t0.plusSeconds(3_600)

    /** The (UTC) clock's instant when a test needs another day than [now]; the stores keep [now]. */
    protected var clockAt: Instant? = null

    /** The phone's zone, which is not the (UTC) clock's: tests change it, then send [zoneChanged]. */
    protected var phoneZone: ZoneId = ZoneOffset.UTC
    private val zoneChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    /** The system broadcast for a changed time zone. */
    protected fun zoneChanged() {
        check(zoneChanges.tryEmit(Unit))
    }

    protected val account: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    protected val sent: MutableList<String> = mutableListOf()

    /** The add bar's speech recogniser, driven by the test. */
    protected val speech: FakeSpeechRecognition = FakeSpeechRecognition()

    protected fun id(n: Int): UUID = testId(n)

    protected val groceries: ClearList =
        ClearList(id = id(1), name = "Groceries", listType = ListType.GROCERY, accentColorHex = "#34C759", createdAt = t0, updatedAt = t0)
    protected val milk: ListItem = ListItem(id = id(10), name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = t0)
    protected val bread: ListItem =
        ListItem(id = id(11), name = "Sourdough", category = AisleCategory.BAKERY, sortOrder = 1, createdAt = t0)
    protected val apples: ListItem = ListItem(id = id(12), name = "Apples", category = AisleCategory.PRODUCE, sortOrder = 2, createdAt = t0)
    protected val eggs: ListItem =
        ListItem(
            id = id(13),
            name = "Eggs",
            category = AisleCategory.DAIRY,
            sortOrder = 3,
            isChecked = true,
            checkedAt = t0,
            createdAt = t0,
        )
    protected val shared: ClearList =
        groceries.copy(id = id(2), name = "Party", isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.EDITOR)

    protected class Screen(
        val vm: ListDetailViewModel,
        val store: RoomListStore,
        val db: ClearlistDatabase,
        val repository: ListRepository,
        val engine: SharedListSyncEngine,
        val auth: AuthClient,
    ) {
        val content: ListDetailContent get() = checkNotNull(vm.state.value.content)

        fun names(): List<List<String>> = content.sections.map { section -> section.items.map { it.name } }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    /** What `link-preview` answers, for the test to set (nothing found by default); [linkAsked] lists the links it was asked about. */
    protected var linkFetch: suspend (String) -> LinkPreviewOutcome = { LinkPreviewOutcome.Unavailable }
    protected val linkAsked = mutableListOf<String>()

    /** The previews the view model loads through, signed in, with no cache files. */
    protected fun linkPreviews(scope: CoroutineScope): LinkPreviews =
        LinkPreviews(scope, { true }, { link ->
            linkAsked += link
            linkFetch(link)
        }, cache = null, clock = { clockAt ?: now })

    private suspend fun askForPreview(link: String): LinkPreviewOutcome {
        linkAsked += link
        return linkFetch(link)
    }

    /** The bills the screen reads: none, unless a test fills them. */
    protected val billsSource: ListBillsSource = FakeListBills()

    /** The screen for [list] over what [seed] stored, signed in; Room, the engine and the view model on the test scheduler. */
    protected suspend fun TestScope.screen(
        list: ClearList = groceries,
        /** What the view model reads through, if not the Room store itself (to hold a read back, say). */
        reads: (RoomListStore) -> ListStore = { it },
        /** The forecasts and the place search the screen reads: signed out (nothing is asked) unless given. */
        weather: WeatherStore? = null,
        places: PlaceSearch? = null,
        seed: suspend ClearlistDatabase.(RoomListStore) -> Unit = {},
    ): Screen {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
                .also { opened += it }
        val store = RoomListStore(db)
        db.seed(store)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        val realtime =
            RealtimeClient(
                backgroundScope,
                RealtimeSocketFactory { _, onMessage, _ ->
                    deliver = onMessage
                    RecordingRealtimeSocket(sent)
                },
                "https://example.invalid",
                "anon",
            ) { auth.currentAccessToken }
        val engine =
            SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope, realtime = realtime)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        val repository = ListRepository(store, engine, auth, clock = { now })
        val purchases = RoomPurchaseHistoryStore(db)
        val vm =
            ListDetailViewModel(
                list.id,
                reads(store),
                repository,
                TripRepository(RoomSharedListStore(db), engine, auth, { now }),
                engine,
                auth,
                settings,
                RoomRememberedEmoji(db),
                purchases,
                PurchaseHistoryRecorder(purchases) { now },
                RoomAisleMemoryStore(db),
                RoomUserCustomItemStore(db),
                RoomReceiptSuggestionStore(db),
                linkPreviews(backgroundScope),
                weather ?: signedOutWeather(backgroundScope),
                places ?: signedOutPlaces(backgroundScope),
                ItemDeleteUndoFactory(repository, PendingItemDelete(prefs), backgroundScope),
                Clock.fixed(clockAt ?: now, ZoneOffset.UTC),
                DeviceZone { phoneZone },
                DeviceZoneChanges { zoneChanges },
                speech,
                billsSource,
                prefs,
                WhenWhere(prefs, { "test" }, NoPhotoPlaces),
            )
        runCurrent()
        return Screen(vm, store, db, repository, engine, auth)
    }

    /** What the realtime socket hands the client, once one is open. */
    private var deliver: ((String) -> Unit)? = null

    /** A frame from the server on the open socket, handled before this returns. */
    protected fun TestScope.receive(frame: String) {
        checkNotNull(deliver) { "No socket is open" }(frame)
        runCurrent()
    }

    /** The server accepts the latest join of [topic]. */
    protected fun TestScope.joinAccepted(topic: String) {
        val ref =
            sent
                .map { Json.parseToJsonElement(it).jsonObject }
                .last { it.getValue("topic").jsonPrimitive.content == topic && it.getValue("event").jsonPrimitive.content == "phx_join" }
                .getValue("ref")
                .jsonPrimitive.content
        receive("""{"topic":"$topic","event":"phx_reply","payload":{"status":"ok"},"ref":"$ref"}""")
    }

    /** The realtime events sent on [topic], in order. */
    protected fun joins(topic: String): List<String> =
        sent
            .map { Json.parseToJsonElement(it).jsonObject }
            .filter { it.getValue("topic").jsonPrimitive.content == topic }
            .map { it.getValue("event").jsonPrimitive.content }

    private fun signedOutWeather(scope: kotlinx.coroutines.CoroutineScope): WeatherStore =
        WeatherStore(
            scope,
            { HttpResponse(500, "") },
            { false },
            ServiceGate(InMemoryPreferenceStore(), WeatherStore.GATE_KEY) { Instant.EPOCH },
            null,
            { null },
        )

    private fun signedOutPlaces(scope: kotlinx.coroutines.CoroutineScope): PlaceSearch =
        PlaceSearch(
            scope,
            { HttpResponse(500, "") },
            { false },
            ServiceGate(InMemoryPreferenceStore(), PlaceSearch.GATE_KEY) { Instant.EPOCH },
        )
}

/** No position and no places. */
internal object NoPhotoPlaces : PhotoPlaces {
    override fun isAllowed(): Boolean = false

    override suspend fun reading(): PlaceMatch.Fix? = null

    override suspend fun search(
        name: String,
        near: PlaceMatch.Fix,
    ): List<NearbyPlace> = emptyList()
}
