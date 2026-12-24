package com.mwbm.clearlist.feature.itemdetail

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.DueReminderAlarms
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.LinkPreviews
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NearbyPlace
import com.mwbm.clearlist.core.data.PhotoPlaces
import com.mwbm.clearlist.core.data.RecordingListAlertsHost
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomCustomEmojiStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomReceiptSuggestionStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.LinkImageFetcher
import com.mwbm.clearlist.core.network.LinkPreviewOutcome
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * Item Details' view model over the real Room store, repository and sync engine (against the engine's scripted
 * server) with the real alert batcher (its `list-notify` calls kept in [notified]), signed in, everything on the test
 * scheduler, as the list screen's view-model tests run.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class ItemDetailTestBase {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    protected val backend: FakeBackend = FakeBackend()
    protected val settings: InMemoryAppSettings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    protected val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")
    protected val now: Instant = t0.plusSeconds(3_600)
    protected val account: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    /** The device's due reminders as armed now, by id (Item Details re-arms them as it closes). */
    protected val armed: MutableMap<String, ListNotifications.DueReminder> = linkedMapOf()

    /** Every reminder armed, in order (a re-arming arms each one again). */
    protected val arming: MutableList<String> = mutableListOf()

    private val alarms =
        object : DueReminderAlarms {
            override fun arm(reminder: ListNotifications.DueReminder) {
                armed[reminder.id] = reminder
                arming += reminder.notice.title
            }

            override fun cancel(id: String) {
                armed.remove(id)
            }
        }

    /** Each `list-notify` the alert batcher made: the list, the kind and the items. */
    protected val notified: MutableList<Triple<UUID, ListAlertKind, List<UUID>>> = mutableListOf()

    /** What `link-preview` answers, for the test to set (nothing found by default). */
    protected var linkFetch: suspend (String) -> LinkPreviewOutcome = { LinkPreviewOutcome.Unavailable }
    protected val linkAsked: MutableList<String> = mutableListOf()

    /** Whether the account is signed in: only then can a check (or any preview) ask the network. */
    protected var signedIn: Boolean = true

    private suspend fun askForPreview(link: String): LinkPreviewOutcome {
        linkAsked += link
        return linkFetch(link)
    }

    protected fun id(n: Int): UUID = testId(n)

    protected val groceries: ClearList =
        ClearList(id = id(1), name = "Groceries", listType = ListType.GROCERY, accentColorHex = "#34C759", createdAt = t0, updatedAt = t0)
    protected val shared: ClearList =
        groceries.copy(id = id(2), name = "Party", isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.EDITOR)
    protected val viewer: ClearList = shared.copy(id = id(3), name = "Their list", shareRole = ShareRole.VIEWER)
    protected val milk: ListItem = ListItem(id = id(10), name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = t0)
    protected val flour: ListItem =
        ListItem(
            id = id(11),
            name = "Flour",
            quantity = 1.5,
            unit = "kg",
            category = AisleCategory.CANNED_PANTRY,
            sortOrder = 1,
            createdAt = t0,
        )

    /** What a picked image becomes: a few bytes standing in for the JPEG, unless a test says otherwise. */
    protected var encoded: (Uri) -> ByteArray? = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3) }

    protected class Sheet(
        val vm: ItemDetailViewModel,
        val store: RoomListStore,
        val db: ClearlistDatabase,
        val repository: ListRepository,
        val engine: SharedListSyncEngine,
        private val viewModels: ViewModelStore,
        private val make: (UUID, ListStore) -> ItemDetailViewModel,
    ) {
        val state: ItemDetailState get() = vm.state.value
        val item: ListItem get() = checkNotNull(state.item)

        /** The sheet closes: its view model store is cleared, as the app's is when the sheet leaves. */
        fun close() = viewModels.clear()

        /** Item Details opened again, on [itemId] of the same list, over the same database and engine. */
        fun open(
            itemId: UUID,
            from: ListStore = store,
        ): Sheet = Sheet(make(itemId, from), store, db, repository, engine, ViewModelStore(), make)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    /** Item Details for [item] on [list], over what [seed] stored besides them; signed in, online, on the test scheduler. */
    protected suspend fun TestScope.sheet(
        list: ClearList = groceries,
        item: ListItem = milk,
        others: List<ListItem> = emptyList(),
        seed: suspend ClearlistDatabase.() -> Unit = {},
    ): Sheet {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
                .also { opened += it }
        val store = RoomListStore(db)
        store.insertList(list, listOf(item) + others)
        db.seed()
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        lateinit var engine: SharedListSyncEngine
        val host =
            RecordingListAlertsHost(
                authenticated = { auth.isAuthenticated },
                scope = { auth.accountScope },
                unsent = { engine.hasUnsentItems(it) },
                // The counts report for other members' shopping notices (W28) isn't what these tests are about.
                onNotify = { listId, kind, itemIds -> if (kind != ListAlertKind.PROGRESS) notified += Triple(listId, kind, itemIds) },
            )
        val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
        engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope, alerts = alerts)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        val repository = ListRepository(store, engine, auth, clock = { now })
        val reminders =
            DueReminders(
                dueItems = store::dueItems,
                accountScope = auth.account.map { it.lease.scope },
                myUserId = { auth.currentUserId },
                alarms = alarms,
                prefs = InMemoryPreferenceStore(),
                clock = { now },
                zone = { ZoneId.systemDefault() },
            )
        // One for the process, as the app's is: a reopened sheet sees the last check. On the sheet's clock, so a fetch counts as
        // fresh against the time the view model saves at (M9e §2.4).
        val previews =
            LinkPreviews(backgroundScope, { signedIn }, { link ->
                linkAsked += link
                linkFetch(link)
            }, cache = null, clock = { now })
        val make = { itemId: UUID, from: ListStore ->
            ItemDetailViewModel(
                list.id,
                itemId,
                from,
                repository,
                engine,
                auth,
                settings,
                RoomRememberedEmoji(db),
                RoomCustomEmojiStore(db) { now },
                RoomReceiptSuggestionStore(db),
                { uri -> encoded(uri) },
                reminders,
                previews,
                LinkImageFetcher(),
                Clock.fixed(now, ZoneOffset.UTC),
                DeviceZone { ZoneId.systemDefault() },
                InMemoryPreferenceStore(),
                WhenWhere(InMemoryPreferenceStore(), { "test" }, NoPhotoPlaces),
            )
        }
        val viewModels = ViewModelStore()
        val vm = ViewModelProvider.create(viewModels, viewModelFactory { initializer { make(item.id, store) } })[ItemDetailViewModel::class]
        runCurrent()
        return Sheet(vm, store, db, repository, engine, viewModels, make)
    }
}

/** No position and no places. */
private object NoPhotoPlaces : PhotoPlaces {
    override fun isAllowed(): Boolean = false

    override suspend fun reading(): PlaceMatch.Fix? = null

    override suspend fun search(
        name: String,
        near: PlaceMatch.Fix,
    ): List<NearbyPlace> = emptyList()
}
