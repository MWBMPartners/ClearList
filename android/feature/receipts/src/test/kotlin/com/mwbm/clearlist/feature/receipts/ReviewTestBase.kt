package com.mwbm.clearlist.feature.receipts

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.ReceiptSaver
import com.mwbm.clearlist.core.data.RecentMedianPrices
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAnalyticsStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomNutritionCacheStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomReceiptStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.featureslogic.ParsedReceiptItem
import com.mwbm.clearlist.core.featureslogic.ReceiptParser
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.OffNutriments
import com.mwbm.clearlist.core.network.OffProduct
import com.mwbm.clearlist.core.network.OffSearchResult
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
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * The review screen's view model over the real Room stores, repository and sync engine (against the engine's scripted
 * server and a realtime socket that answers nothing), signed in as Sam; Open Food Facts scripted; everything on the
 * test scheduler. The time is 10:00 UTC on 29 October 2026, in London.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class ReviewTestBase {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    protected val backend: FakeBackend = FakeBackend()
    protected val settings: InMemoryAppSettings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    protected val t0: Instant = Instant.parse("2026-10-01T09:00:00Z")
    protected val now: Instant = ReviewSamples.now
    protected val account: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    /** What the grocery split offer answers, and what it was asked (M9.9). */
    protected val splits: ScriptedSplitting = ScriptedSplitting()

    /** Open Food Facts' kcal per 100 g by search term; every term asked is kept. */
    protected val foods: MutableMap<String, Double> = mutableMapOf()
    protected val asked: MutableList<String> = mutableListOf()

    protected fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private fun item(
        n: Int,
        name: String,
        checked: Boolean = false,
    ) = ListItem(id = id(n), name = name, sortOrder = n, isChecked = checked, checkedAt = t0.takeIf { checked }, createdAt = t0)

    /** The oldest permanent grocery list: what a scan from Analytics or Receipts checks off. */
    protected val groceries: ClearList =
        ClearList(id = id(1), name = "Weekly Shop", listType = ListType.GROCERY, isPermanent = true, createdAt = t0, updatedAt = t0)

    /** Its items: the milk and eggs bought, the bananas already collected, the pasta not on the receipt. */
    protected val groceryItems: List<ListItem> =
        listOf(
            item(10, "Semi Skimmed Milk"),
            item(11, "Free Range Eggs"),
            item(12, "Bananas", checked = true),
            item(13, "Pasta"),
        )

    /** A to-do list a scan was started from (its shopping summary). */
    protected val party: ClearList =
        ClearList(id = id(2), name = "Party", listType = ListType.TODO, createdAt = t0.plusSeconds(60), updatedAt = t0)
    protected val partyItems: List<ListItem> = listOf(item(20, "Mature Cheddar"), item(21, "Balloons"))

    /** A list shared with Sam as an editor. */
    protected val shared: ClearList =
        ClearList(
            id = id(3),
            name = "Flat",
            listType = ListType.GROCERY,
            isSharedRemotely = true,
            sharedAccountScope = account,
            shareRole = ShareRole.EDITOR,
            createdAt = t0.plusSeconds(120),
            updatedAt = t0,
        )
    protected val sharedItems: List<ListItem> = listOf(item(30, "Sourdough Bread"), item(31, "Oat Milk"))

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

    protected class Review(
        val vm: ReceiptReviewViewModel,
        val db: ClearlistDatabase,
        val store: RoomListStore,
        val purchases: RoomPurchaseHistoryStore,
        val engine: SharedListSyncEngine,
    ) {
        val state: ReceiptReviewState get() = vm.state.value
    }

    /** The review of [receipt] (from [targetListId]'s list, if any) over what [seed] stored; nothing shown yet. */
    protected suspend fun TestScope.review(
        receipt: ParsedReceipt = ReviewSamples.tesco,
        targetListId: UUID? = null,
        aiFallbackMessage: String? = null,
        seed: suspend ClearlistDatabase.(RoomListStore) -> Unit = {},
    ): Review {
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
        val repository = ListRepository(store, engine, auth, clock = { now })
        val purchases = RoomPurchaseHistoryStore(db)
        val nutrition =
            NutritionRepository(
                { term ->
                    asked += term
                    val kcal = foods[term]
                    OffSearchResult.Found(
                        listOfNotNull(kcal?.let { OffProduct(productName = term, nutriments = OffNutriments(energyKcal100g = it)) }),
                    )
                },
                RoomNutritionCacheStore(db),
                InMemoryPreferenceStore(),
            ) { now }
        val analytics = RoomAnalyticsStore(db)
        val vm =
            ReceiptReviewViewModel(
                ScannedReceipt(receipt, targetListId, aiFallbackMessage),
                ReceiptSaver(RoomReceiptStore(db), nutrition, backgroundScope),
                RecentMedianPrices(analytics, AnalyticsCalendar(ZoneId.of("Europe/London"))),
                analytics,
                store,
                repository,
                engine,
                PurchaseHistoryRecorder(purchases) { now },
                splits,
                auth,
                settings,
                Clock.fixed(now, ZoneOffset.UTC),
            ).apply { zone = { ReviewSamples.london } }
        runCurrent()
        return Review(vm, db, store, purchases, engine)
    }

    /** Pushes and alerts go nowhere. */
    private object Alerts : ListAlertsHost {
        override val isAuthenticated: Boolean = true
        override val accountScope: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

        override suspend fun notifyList(
            listId: UUID,
            kind: com.mwbm.clearlist.core.model.ListAlertKind,
            itemIds: List<UUID>,
        ): NotifyReply = NotifyReply(200, "{}")

        override suspend fun registerPushDevice(
            token: String,
            environment: String,
            platform: com.mwbm.clearlist.core.model.PushPlatform,
        ) = Unit

        override suspend fun unregisterPushDevice(token: String) = Unit

        override fun hasUnsentItems(listId: UUID): Boolean = false
    }
}

/** The receipts the review tests and screenshots read. */
internal object ReviewSamples {
    val now: Instant = Instant.parse("2026-10-29T10:00:00Z")
    val london: ZoneId = ZoneId.of("Europe/London")
    val read: Instant = Instant.parse("2026-10-28T12:00:00Z")

    fun line(
        n: Int,
        name: String,
        quantity: Int,
        price: Double,
        confidence: Double = 0.97,
        emoji: String = "📦",
        category: AisleCategory = AisleCategory.OTHER,
    ) = ParsedReceiptItem(
        id = UUID.fromString("00000000-0000-4000-8000-%012d".format(900 + n)),
        name = name,
        normalizedName = ProductName.canonical(name),
        emoji = emoji,
        category = category,
        quantity = quantity,
        unitPrice = price,
        totalPrice = quantity * price,
        confidence = confidence,
        needsReview = confidence < ReceiptParser.REVIEW_BELOW,
    )

    /**
     * The receipt the iOS references review (tools/ios_gallery_review.patch): Tesco on 28 Oct 2026, Contactless, five
     * lines (two eggs at £1.85, the bananas read with low confidence) that come to £10.75 against a read total of £11.50.
     */
    val tesco: ParsedReceipt =
        ParsedReceipt(
            storeName = "Tesco",
            receiptDate = read,
            items =
                listOf(
                    line(1, "Semi Skimmed Milk", 1, 1.45),
                    line(2, "Sourdough Bread", 1, 1.40),
                    line(3, "Free Range Eggs", 2, 1.85),
                    line(4, "Bananas", 1, 0.95, confidence = 0.62, emoji = "🍌", category = AisleCategory.PRODUCE),
                    line(5, "Mature Cheddar", 1, 3.25),
                ),
            subtotal = 11.50,
            tax = 1.92,
            total = 11.50,
            paymentMethod = "Contactless",
        )

    /** The price alerts the iOS references show: milk 21% dearer than its £1.20 median, eggs 12% cheaper than £2.10. */
    val deltas: Map<UUID, Double> =
        mapOf(
            tesco.items[0].id to (1.45 - 1.20) / 1.20 * 100,
            tesco.items[2].id to (1.85 - 2.10) / 2.10 * 100,
        )

    const val LIMIT_MESSAGE: String = "You've used your 4 free AI scans this month. Resets 1 Nov."
}
