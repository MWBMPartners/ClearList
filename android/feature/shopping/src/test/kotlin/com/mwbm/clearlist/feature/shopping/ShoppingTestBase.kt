package com.mwbm.clearlist.feature.shopping

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.FakeGeofencing
import com.mwbm.clearlist.core.data.FakeLocationProvider
import com.mwbm.clearlist.core.data.FakeShoppingNotices
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.InMemoryStoreLocationStore
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.RecordingStoreArrivalNotices
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAisleMemoryStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.ShoppingModeContent
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * Shopping mode's view model over the real Room store, repository and sync engine (against the engine's scripted
 * server and a fake realtime socket that can answer), signed in as Sam, with "Tell everyone" going to a scripted
 * `list-notify`; everything on the test scheduler. The time is 18:30 UTC on 28 October 2026.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class ShoppingTestBase {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    protected val backend: FakeBackend = FakeBackend()
    protected val settings: InMemoryAppSettings = InMemoryAppSettings()
    protected val alertsHost: AlertsHost = AlertsHost()

    /** The ongoing notification's notices, and the service shopping mode drives them through. */
    protected val notices: FakeShoppingNotices = FakeShoppingNotices()
    protected val activities: ShoppingActivityService by lazy { ShoppingActivityService(notices) { account } }

    /** Where the phone is (no location access until a test gives it) and the stores saved, for "Save Store Location?". */
    protected val locationProvider: FakeLocationProvider = FakeLocationProvider()
    protected val storeLocations: InMemoryStoreLocationStore = InMemoryStoreLocationStore()
    protected val geofencing: FakeGeofencing = FakeGeofencing(locationProvider)
    private val opened = mutableListOf<ClearlistDatabase>()
    protected val t0: Instant = Instant.parse("2026-10-28T18:00:00Z")
    protected val now: Instant = Instant.parse("2026-10-28T18:30:00Z")

    /** The phone's zone, which is not the (UTC) clock's. */
    protected var phoneZone: ZoneId = ZoneOffset.UTC
    protected val account: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    /** Every frame sent over the realtime socket. */
    protected val sent: MutableList<JsonObject> = mutableListOf()
    private var deliver: ((String) -> Unit)? = null

    protected fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    protected val groceries: ClearList =
        ClearList(id = id(1), name = "Groceries", listType = ListType.GROCERY, accentColorHex = "#34C759", createdAt = t0, updatedAt = t0)
    protected val milk: ListItem = ListItem(id = id(10), name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = t0)
    protected val bread: ListItem =
        ListItem(id = id(11), name = "Sourdough", category = AisleCategory.BAKERY, sortOrder = 1, createdAt = t0, estimatedPrice = 2.40)
    protected val bananas: ListItem =
        ListItem(id = id(12), name = "Bananas", category = AisleCategory.PRODUCE, sortOrder = 2, createdAt = t0, estimatedPrice = 1.10)
    protected val eggs: ListItem =
        ListItem(
            id = id(13),
            name = "Eggs",
            category = AisleCategory.DAIRY,
            sortOrder = 3,
            isChecked = true,
            checkedAt = t0,
            createdAt = t0,
            estimatedPrice = 2.95,
        )
    protected val shared: ClearList =
        groceries.copy(id = id(2), name = "Party", isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.EDITOR)

    /** `list-notify` as the test scripts it. */
    class AlertsHost : ListAlertsHost {
        var reply: () -> NotifyReply = { NotifyReply(200, "{}") }

        /** Holds the reply back until completed. */
        var hold: CompletableDeferred<Unit>? = null
        val notified: MutableList<Pair<UUID, ListAlertKind>> = mutableListOf()
        override val isAuthenticated: Boolean = true
        override val accountScope: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

        override suspend fun notifyList(
            listId: UUID,
            kind: ListAlertKind,
            itemIds: List<UUID>,
        ): NotifyReply {
            notified += listId to kind
            hold?.await()
            return reply()
        }

        override suspend fun registerPushDevice(
            token: String,
            environment: String,
            platform: PushPlatform,
        ) = Unit

        override suspend fun unregisterPushDevice(token: String) = Unit

        override fun hasUnsentItems(listId: UUID): Boolean = false
    }

    protected class Shop(
        val vm: ShoppingModeViewModel,
        val store: RoomListStore,
        val db: ClearlistDatabase,
        val repository: ListRepository,
        val engine: SharedListSyncEngine,
        val purchases: RoomPurchaseHistoryStore,
        val routes: RoomAisleMemoryStore,
        val auth: AuthClient,
        /** Another showing of shopping mode for the same list, over the same store and engine. */
        val again: () -> ShoppingModeViewModel,
    ) {
        val content: ShoppingModeContent get() = checkNotNull(vm.state.value.content)

        /** The aisles shown, each with its rows' names. */
        fun aisles(): List<Pair<AisleCategory, List<String>>> =
            content.sections.map { section ->
                section.category to
                    section.items.map { it.name }
            }
    }

    private inner class Socket : RealtimeSocket {
        override fun send(text: String): Boolean {
            sent += Json.parseToJsonElement(text).jsonObject
            return true
        }

        override fun close(code: Int) = Unit
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    /** The server still has [list] and this account is one of its members (a missing row would read as access lost). */
    protected fun serverHas(list: ClearList) {
        backend.members =
            listOf(
                ListShareMember("row-me", list.id.toString(), account, "editor", "Sam"),
                ListShareMember("row-jo", list.id.toString(), "user-b", "owner", "Jo"),
            )
        backend.remoteLists[list.id] =
            RemoteList(
                id = list.id.toString(),
                userId = "user-b",
                name = list.name,
                emoji = list.emoji,
                listType = "grocery",
                accentColorHex = list.accentColorHex,
                updatedAt = "2026-10-28T18:00:00Z",
            )
    }

    /** The Room store, repository and real sync engine (signed in as Sam) a shopping view model runs over. */
    protected class World(
        val store: RoomListStore,
        val db: ClearlistDatabase,
        val repository: ListRepository,
        val engine: SharedListSyncEngine,
        val purchases: RoomPurchaseHistoryStore,
        val routes: RoomAisleMemoryStore,
        val auth: AuthClient,
        val alerts: ListAlerts,
    )

    /** The store holding what [seed] stored, and the engine configured over it; nothing shown yet. */
    protected suspend fun TestScope.world(seed: suspend ClearlistDatabase.(RoomListStore) -> Unit = {}): World {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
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
                    Socket()
                },
                "https://example.invalid",
                "anon",
            ) { auth.currentAccessToken }
        val alerts = ListAlerts(InMemoryPreferenceStore(), alertsHost, backgroundScope)
        val engine =
            SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope, alerts, realtime)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        val repository = ListRepository(store, engine, auth, clock = { now })
        return World(store, db, repository, engine, RoomPurchaseHistoryStore(db), RoomAisleMemoryStore(db), auth, alerts)
    }

    /** Shopping mode for [list] (showing [filter]'s items) over what [seed] stored; nothing shown yet. */
    protected suspend fun TestScope.shop(
        list: ClearList = groceries,
        filter: PersonFilter = PersonFilter.Everyone,
        seed: suspend ClearlistDatabase.(RoomListStore) -> Unit = {},
    ): Shop {
        val world = world(seed)
        val make = {
            ShoppingModeViewModel(
                list.id,
                filter,
                world.store,
                world.repository,
                world.engine,
                world.auth,
                settings,
                RoomRememberedEmoji(world.db),
                PurchaseHistoryRecorder(world.purchases) { now },
                world.routes,
                world.alerts,
                Clock.fixed(now, ZoneOffset.UTC),
                DeviceZone { phoneZone },
                activities,
                LocationService(
                    storeLocations,
                    locationProvider,
                    geofencing,
                    RecordingStoreArrivalNotices(),
                    world.store::copies,
                    { account },
                    { now },
                ),
            )
        }
        val vm = make()
        runCurrent()
        return Shop(vm, world.store, world.db, world.repository, world.engine, world.purchases, world.routes, world.auth, make)
    }

    /** Combined shopping mode over [lists] (the current one first), in [world]; nothing shown yet. */
    protected fun TestScope.combinedShop(
        world: World,
        lists: List<ClearList>,
    ): CombinedShoppingViewModel {
        val vm =
            CombinedShoppingViewModel(
                lists.map { it.id },
                world.store,
                world.repository,
                world.engine,
                world.auth,
                settings,
                RoomRememberedEmoji(world.db),
                PurchaseHistoryRecorder(world.purchases) { now },
                world.routes,
                Clock.fixed(now, ZoneOffset.UTC),
                DeviceZone { phoneZone },
                activities,
            )
        runCurrent()
        return vm
    }

    /** The server sends [text] over the realtime socket. */
    protected fun TestScope.receive(text: String) {
        checkNotNull(deliver)(text)
        runCurrent()
    }

    /** The server accepts the channel's join, as Supabase does, so presence goes out. */
    protected fun TestScope.acceptJoin(list: ClearList) {
        val topic = CoopChannel.topic(list.id)
        val ref =
            sent
                .last { it.event == "phx_join" && it.topic == topic }
                .getValue("ref")
                .jsonPrimitive.content
        checkNotNull(deliver)("""{"topic":"$topic","event":"phx_reply","payload":{"status":"ok"},"ref":"$ref"}""")
        runCurrent()
    }

    /** The events sent on [list]'s channel, in order. */
    protected fun events(list: ClearList): List<String> = sent.filter { it.topic == CoopChannel.topic(list.id) }.map { it.event }

    /** The presence payloads tracked on [list]'s channel, in order. */
    protected fun presence(list: ClearList): List<JsonObject> =
        sent
            .filter { it.topic == CoopChannel.topic(list.id) && it.event == "presence" }
            .map {
                it
                    .getValue("payload")
                    .jsonObject
                    .getValue("payload")
                    .jsonObject
            }

    private val JsonObject.event: String get() = getValue("event").jsonPrimitive.content
    private val JsonObject.topic: String get() = getValue("topic").jsonPrimitive.content
}
