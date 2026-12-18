package com.mwbm.clearlist.core.database.inbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomBillStore
import com.mwbm.clearlist.core.database.RoomInboxMarkers
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomReceiptStore
import com.mwbm.clearlist.core.database.RoomRecipeStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxFakeServer
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The account the phone is signed in as (the applier's scope closure follows [InboxPhone.account], the repositories this one). */
const val ALICE = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
const val BOB = "a0b1c2d3-e4f5-4a6b-8c7d-9e0f1a2b3c4d"

/**
 * A person's phone (iOS `InboxPhone`, InboxApplierTests.swift): an in-memory Room database with the real repositories and sync
 * engine on it (against a scripted server, which personal lists never reach), an applier, the fake device RPCs, an account.
 */
class InboxPhone(
    testScope: TestScope,
    val db: ClearlistDatabase =
        inMemoryClearlistDatabase(ApplicationProvider.getApplicationContext<Context>(), StandardTestDispatcher(testScope.testScheduler)),
    val zone: ZoneId = ZoneId.of("Europe/London"),
) {
    val server = InboxFakeServer()
    val prefs = InMemoryPreferenceStore()
    var account: String = ALICE
    val device: UUID = UUID.randomUUID()
    val now: Instant = Instant.parse("2026-12-18T09:30:00Z")

    val lists = RoomListStore(db)
    val receipts = RoomReceiptStore(db)
    val recipes = RoomRecipeStore(db)
    val markers = RoomInboxMarkers(db)
    val bills = RoomBillStore(db)
    val auth =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> HttpResponse(500, "") },
            InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ALICE.uppercase())),
            testScope.backgroundScope,
        )
    val engine = SharedListSyncEngine(auth, FakeBackend(), RoomSharedListStore(db), InMemoryPreferenceStore(), testScope.backgroundScope)
    val repository = ListRepository(lists, engine, auth, clock = { now })
    val api = InboxApi(server)
    val applier: InboxApplier =
        InboxApplier(
            api,
            { account },
            { device },
            lists,
            repository,
            receipts,
            recipes,
            markers,
            prefs,
            bills,
            zone = { zone },
            clock = { now },
        )

    /** The server's row for [id], stamped as the store would stamp it. */
    fun row(
        id: UUID,
        scope: String? = null,
    ): InboxActionRow {
        val a = server.actions.getValue(id)
        return InboxActionRow(
            id = a.id.toString(),
            importId = a.importId.toString(),
            kind = a.kind,
            payload = a.payload,
            state = a.state,
            version = a.version,
            claimDevice = a.claimDevice?.toString(),
            appliedIds = a.applied,
            undoId = a.undoId?.toString(),
            accountScope = scope ?: account,
        )
    }

    suspend fun allItems(): List<ListItem> =
        lists
            .visibleItems(ALICE)
            .first()
            .values
            .flatten()

    suspend fun allLists(): List<ClearList> = db.clearListDao().allLists().map { it.toDomain() }

    suspend fun allReceipts(): List<Receipt> =
        db
            .receiptDao()
            .observeReceipts()
            .first()
            .map { it.toDomain() }

    suspend fun allRecipes(): List<Recipe> = recipes.all()

    suspend fun itemsOf(list: ClearList): List<ListItem> = lists.items(list.key)

    suspend fun markerCount(): Int = db.appliedInboxOperationDao().count()

    /** A personal trip with dates and a place, as a person would have made it. */
    suspend fun makeTrip(
        name: String,
        place: String?,
        from: String,
        to: String,
        plan: Pair<String, String>? = null,
        shape: (ClearList) -> ClearList = { it },
    ): ClearList {
        val trip =
            shape(
                ClearList(
                    name = name,
                    layout = TripLayout.ITINERARY,
                    eventDate = TripTime.noon(from, zone),
                    eventEndDate = if (to > from) TripTime.noon(to, zone) else null,
                    eventPlace = place,
                    backupAccountScope = ALICE,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        val items = plan?.let { (title, ref) -> listOf(ListItem(name = title, bookingRef = ref, sortOrder = 0, createdAt = now)) }.orEmpty()
        lists.insertList(trip, items)
        return trip
    }
}

fun uuidString(id: UUID = UUID.randomUUID()): JsonElement = JsonPrimitive(id.toString())

fun obj(vararg pairs: Pair<String, JsonElement?>): JsonObject =
    buildJsonObject { for ((key, value) in pairs) if (value != null) put(key, value) }

fun text(value: String): JsonElement = JsonPrimitive(value)

fun number(value: Number): JsonElement = JsonPrimitive(value)

fun array(vararg items: JsonElement): JsonArray = JsonArray(items.toList())

class TripFixture(
    val tripId: UUID,
    val planIds: List<UUID>,
    val payload: JsonObject,
)

val lisbonTrip: JsonObject =
    obj(
        "title" to text("Lisbon"),
        "destination" to text("Lisbon"),
        "start_date" to text("2026-12-20"),
        "end_date" to text("2026-12-23"),
    )

fun tripAction(
    plans: List<JsonElement>,
    newTrip: JsonObject? = lisbonTrip,
): TripFixture {
    val tripId = UUID.randomUUID()
    val planIds = plans.map { UUID.randomUUID() }
    val ids = LinkedHashMap<String, JsonElement>()
    ids["plans"] = JsonArray(planIds.map { uuidString(it) })
    val body = LinkedHashMap<String, JsonElement>()
    body["plans"] = JsonArray(plans)
    if (newTrip != null) {
        ids["trip"] = uuidString(tripId)
        body["new_trip"] = newTrip
    }
    body["new_ids"] = JsonObject(ids)
    return TripFixture(tripId, planIds, JsonObject(body))
}

val flightPlan: JsonObject =
    obj(
        "kind" to text("flight"),
        "title" to text("BA 501 to Lisbon"),
        "starts_at" to text("2026-12-20T09:30:00+00:00"),
        "ends_at" to text("2026-12-20T12:45:00+00:00"),
        "place" to text("Heathrow"),
        "reference" to text("QX7RTZ"),
    )

val hotelPlan: JsonObject =
    obj(
        "kind" to text("hotel"),
        "title" to text("Hotel Avenida"),
        "start_date" to text("2026-12-20"),
        "end_date" to text("2026-12-23"),
        "place" to text("Lisbon"),
        "reference" to text("HTL-99"),
    )

fun linkPayload(vararg more: Pair<String, JsonElement>): JsonObject =
    obj(
        "new_ids" to obj("item" to uuidString()),
        "url" to text("https://example.com/a"),
        *more
            .map {
                it.first to it.second as JsonElement?
            }.toTypedArray(),
    )

fun <T : Any> assertNotNull(value: T?): T = checkNotNull(value) { "expected a value, was null" }

inline fun <reified T> assertIs(
    value: Any?,
    message: String = "",
): T {
    check(value is T) { "expected ${T::class.simpleName}, was $value. $message" }
    return value
}

inline fun <reified E : Throwable> assertFailsWith(block: () -> Unit): E {
    try {
        block()
    } catch (e: Throwable) {
        if (e is E) return e
        throw e
    }
    error("expected ${E::class.simpleName}")
}
