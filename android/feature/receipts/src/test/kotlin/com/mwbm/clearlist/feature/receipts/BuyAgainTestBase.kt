package com.mwbm.clearlist.feature.receipts

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAnalyticsStore
import com.mwbm.clearlist.core.database.RoomCustomEmojiStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomReceiptStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * The Buy Again sheet's view model over the real Room stores, repository and sync engine (against the engine's scripted
 * server and a realtime socket that answers nothing), signed in as Sam; everything on the test scheduler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class BuyAgainTestBase {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    protected val backend: FakeBackend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    protected val account: String = BuyAgainSamples.ACCOUNT

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    /** The server still has [list] and Sam is one of its members (a missing row would read as access lost). */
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
                listType = list.listType.raw,
                accentColorHex = list.accentColorHex,
                updatedAt = "2026-10-01T09:00:00Z",
            )
    }

    protected class Sheet(
        val vm: BuyAgainViewModel,
        val db: ClearlistDatabase,
        val store: RoomListStore,
        val receipts: RoomReceiptStore,
        val repository: ListRepository,
        val engine: SharedListSyncEngine,
    ) {
        val state: BuyAgainState get() = vm.state.value
    }

    /** Buy Again for [request] over what [seed] stored; its first read done. */
    protected suspend fun TestScope.sheet(
        request: BuyAgainRequest,
        seed: suspend Seeding.() -> Unit = {},
    ): Sheet {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        val store = RoomListStore(db)
        val receipts = RoomReceiptStore(db)
        Seeding(store, receipts, RoomCustomEmojiStore(db) { BuyAgainSamples.now }).seed()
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
                RealtimeSocketFactory { _, _, _ ->
                    object : RealtimeSocket {
                        override fun send(text: String): Boolean = true

                        override fun close(code: Int) = Unit
                    }
                },
                "https://example.invalid",
                "anon",
            ) { auth.currentAccessToken }
        val alerts = ListAlerts(InMemoryPreferenceStore(), Alerts, backgroundScope)
        val engine =
            SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope, alerts, realtime)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        val repository = ListRepository(store, engine, auth, clock = { BuyAgainSamples.now })
        val vm =
            BuyAgainViewModel(
                request,
                RoomAnalyticsStore(db),
                store,
                repository,
                RoomRememberedEmoji(db),
                engine,
                auth,
                Clock.fixed(BuyAgainSamples.now, ZoneOffset.UTC),
            )
        runCurrent()
        return Sheet(vm, db, store, receipts, repository, engine)
    }

    /** What a test stores before the sheet opens. */
    protected class Seeding(
        val lists: RoomListStore,
        val receipts: RoomReceiptStore,
        val emoji: RoomCustomEmojiStore,
    ) {
        suspend fun receipts(vararg stored: Receipt) = stored.forEach { receipts.save(it) }
    }

    /** Pushes and alerts go nowhere. */
    private object Alerts : ListAlertsHost {
        override val isAuthenticated: Boolean = true
        override val accountScope: String = BuyAgainSamples.ACCOUNT

        override suspend fun notifyList(
            listId: UUID,
            kind: ListAlertKind,
            itemIds: List<UUID>,
        ): NotifyReply = NotifyReply(200, "{}")

        override suspend fun registerPushDevice(
            token: String,
            environment: String,
            platform: PushPlatform,
        ) = Unit

        override suspend fun unregisterPushDevice(token: String) = Unit

        override fun hasUnsentItems(listId: UUID): Boolean = false
    }
}

/**
 * What the Buy Again tests and screenshots show: the style gallery's Groceries and the receipts
 * tools/ios_gallery_buyagain.patch gives the iOS references (each line's emoji and aisle as iOS's catalog resolved
 * them, the lines in printed order). The time is 10:00 UTC on 29 October 2026.
 */
internal object BuyAgainSamples {
    const val ACCOUNT: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    val now: Instant = Instant.parse("2026-10-29T10:00:00Z")
    private val t0: Instant = Instant.parse("2026-10-29T09:09:00Z")

    fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private fun item(
        n: Int,
        name: String,
        category: AisleCategory,
        checked: Boolean = false,
    ) = ListItem(
        id = id(n),
        name = name,
        category = category,
        sortOrder = n - 10,
        isChecked = checked,
        checkedAt = t0.takeIf { checked },
        createdAt = t0,
    )

    /** The gallery's Groceries (UtilitiesStyleGallery.swift): pinned, green, Bananas and Eggs collected. */
    val groceries: ClearList =
        ClearList(
            id = id(1),
            name = "Groceries",
            emoji = "🛒",
            listType = ListType.GROCERY,
            accentColorHex = "#34C759",
            isPinned = true,
            createdAt = t0,
            updatedAt = t0,
        )
    val groceryItems: List<ListItem> =
        listOf(
            item(10, "Milk", AisleCategory.DAIRY),
            item(11, "Sourdough", AisleCategory.BAKERY),
            item(12, "Bananas", AisleCategory.PRODUCE, checked = true),
            item(13, "Eggs", AisleCategory.DAIRY, checked = true),
        )

    /** A to-do list updated more recently than Groceries. */
    val party: ClearList = ClearList(id = id(2), name = "Party", listType = ListType.TODO, createdAt = t0, updatedAt = t0.plusSeconds(600))

    /** A grocery list shared with Sam as an editor. */
    val flat: ClearList =
        ClearList(
            id = id(3),
            name = "Flat",
            listType = ListType.GROCERY,
            accentColorHex = "#007AFF",
            isSharedRemotely = true,
            sharedAccountScope = ACCOUNT,
            shareRole = ShareRole.EDITOR,
            createdAt = t0,
            updatedAt = t0.minusSeconds(3600),
        )

    private fun line(
        receipt: Int,
        n: Int,
        name: String,
        quantity: Int,
        price: Double,
        emoji: String = "📦",
        category: AisleCategory = AisleCategory.OTHER,
    ) = ReceiptItem(
        id = id(1000 + receipt * 10 + n),
        name = name,
        normalizedName = ProductName.canonical(name),
        emoji = emoji,
        category = category,
        quantity = quantity,
        unitPrice = price,
        totalPrice = quantity * price,
    )

    private fun receipt(
        n: Int,
        store: String,
        date: String,
        total: Double,
        vararg lines: ReceiptItem,
    ) = Receipt(
        id = id(100 + n),
        storeName = store,
        receiptDate = Instant.parse(date),
        total = total,
        paymentMethod = "Contactless",
        createdAt = Instant.parse(date),
        items = lines.toList(),
    )

    /** Tesco on 28 Oct 2026: five new lines (two eggs, three yoghurts), the bananas already on Groceries, a saving. */
    val tesco: Receipt =
        receipt(
            1,
            "Tesco",
            "2026-10-28T12:00:00Z",
            12.80,
            line(1, 1, "Semi Skimmed Milk", 1, 1.45),
            line(1, 2, "Sourdough Bread", 1, 1.40),
            line(1, 3, "Free Range Eggs", 2, 1.85),
            line(1, 4, "Bananas", 1, 0.95, emoji = "🍌", category = AisleCategory.PRODUCE),
            line(1, 5, "Mature Cheddar", 1, 3.25),
            line(1, 6, "Greek Yoghurt", 3, 0.85),
            line(1, 7, "Clubcard Price", 1, -0.50),
        )

    val sainsburys: Receipt =
        receipt(
            2,
            "Sainsbury's",
            "2026-10-21T12:00:00Z",
            4.45,
            line(2, 1, "Whole Milk", 1, 1.30),
            line(2, 2, "Penne Pasta", 1, 0.95),
            line(2, 3, "Cherry Tomatoes", 2, 1.10),
        )

    val cornerShop: Receipt =
        receipt(
            3,
            "Corner Shop",
            "2026-10-14T12:00:00Z",
            4.14,
            line(3, 1, "Butter", 1, 1.99, emoji = "🧈", category = AisleCategory.DAIRY),
            line(3, 2, "Apples", 1, 2.15, emoji = "🍎", category = AisleCategory.PRODUCE),
        )

    /** Co-op on 28 Oct 2026: every line already on Groceries. */
    val coop: Receipt =
        receipt(
            4,
            "Co-op",
            "2026-10-28T12:00:00Z",
            5.60,
            line(4, 1, "Milk", 1, 1.20, emoji = "🥛", category = AisleCategory.DAIRY),
            line(4, 2, "Sourdough", 1, 2.10),
            line(4, 3, "Eggs", 1, 2.30, emoji = "🥚", category = AisleCategory.DAIRY),
        )

    /** Tesco's lines the sheet offers, in order. */
    val tescoNew: List<String> = listOf("Semi Skimmed Milk", "Sourdough Bread", "Free Range Eggs", "Mature Cheddar", "Greek Yoghurt")
}
