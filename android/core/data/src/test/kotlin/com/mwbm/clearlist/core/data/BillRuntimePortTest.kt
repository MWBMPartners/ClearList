package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.SAM
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.UNIT
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.lower
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.obj
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.BillRows
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Ports of iOS BillRuntimeTests (the bills runtime's pins, IOS-E03 and IOS-E01): the order every snapshot and store sort gives
 * (ties and mixed-case ids included, each checked against the same sort written plainly), the dismissed banners' order, and what
 * a burst of realtime rows ends as. Android orders ids by their lowercase strings.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BillRuntimePortTest {
    /** Ids whose strings first differ at a digit against a letter (either case), then some at random: every tie-break comparison. */
    private val crafted: List<UUID> =
        listOf(
            "00000000-0000-4000-8000-00000000000A",
            "00000000-0000-4000-8000-000000000009",
            "00000000-0000-4000-8000-00000000000b",
            "A0000000-0000-4000-8000-000000000000",
            "90000000-0000-4000-8000-000000000000",
            "b0000000-0000-4000-8000-000000000000",
            "0000000a-0000-4000-8000-000000000000",
            "00000009-0000-4000-8000-000000000000",
            "00000000-a000-4000-8000-000000000000",
            "00000000-9000-4000-8000-000000000000",
            "00000000-0000-4000-F000-000000000000",
            "00000000-0000-4000-8000-F00000000000",
            "00000000-0000-4000-8000-100000000000",
            "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF",
            "ffffffff-ffff-4fff-bfff-fffffffffffe",
            "00000000-0000-0000-0000-000000000000",
        ).map(UUID::fromString) + List(16) { UUID.randomUUID() }

    /** An id as a row carries it: upper and lower case in turn (the server writes lower case; an older or hand-made row may not). */
    private fun mixed(
        id: UUID,
        index: Int,
    ): String = if (index % 2 == 0) id.toString().uppercase() else lower(id)

    private fun newestFirst(bills: List<BillSnapshot>) =
        bills.sortedWith(
            compareByDescending<BillSnapshot> { it.createdAt ?: Instant.MAX }.thenByDescending { it.id.toString().lowercase() },
        )

    private fun newestFirstS(settlements: List<BillSettlementSnapshot>) =
        settlements.sortedWith(
            compareByDescending<BillSettlementSnapshot> { it.createdAt ?: Instant.MAX }.thenByDescending { it.id.toString() },
        )

    private fun declinedNewestFirst(settlements: List<BillSettlementSnapshot>) =
        settlements.sortedWith(
            compareByDescending<BillSettlementSnapshot> { it.declinedAt ?: Instant.MIN }.thenByDescending { it.id.toString() },
        )

    private fun byPosition(people: List<BillSnapshot.Participant>) = people.sortedWith(compareBy({ it.position }, { it.id.toString() }))

    private fun lines(lines: List<BillSnapshot.Line>) = lines.sortedWith(compareBy({ it.position }, { it.id.toString() }))

    private fun claims(claims: List<com.mwbm.clearlist.core.featureslogic.BillMath.Claim>) =
        claims.sortedWith(compareBy({ it.lineId.toString() }, { it.participantId.toString() }))

    /**
     * A shared list's rows into snapshots: bills newest first (none as newest), each bill's places by position and lines in step
     * order, claims by line then place, payments newest first, declined ones by when, templates by name; ties on the first key
     * by id, whatever the case the row wrote it in.
     */
    @Test
    fun `shared snapshots keep their order on ties and mixed case ids`() {
        val list = UUID.randomUUID()
        val bill = UUID.randomUUID()
        val times: List<JsonElement> =
            listOf(JsonNull, JsonPrimitive("2026-11-12T10:00:00.000000+00:00"), JsonPrimitive("2026-11-12T09:00:00.000000+00:00"))
        val tables = BillTables()
        tables.upsert(
            obj(
                "id" to lower(bill),
                "list_id" to lower(list),
                "currency" to "GBP",
                "status" to "open",
                "mode" to "one_paid",
                "source" to "manual",
                "created_at" to times[1],
            ),
            "bills",
        )
        for ((index, id) in crafted.withIndex()) {
            tables.upsert(
                obj(
                    "id" to mixed(id, index),
                    "list_id" to lower(list),
                    "currency" to "GBP",
                    "status" to "open",
                    "mode" to "one_paid",
                    "source" to "manual",
                    "created_at" to times[index % 3],
                ),
                "bills",
            )
            tables.upsert(
                obj(
                    "id" to mixed(id, index + 1),
                    "bill_id" to lower(bill),
                    "list_id" to lower(list),
                    "kind" to "guest",
                    "name" to "P$index",
                    "position" to index % 3,
                ),
                "bill_participants",
            )
            tables.upsert(
                obj(
                    "id" to mixed(id, index),
                    "bill_id" to lower(bill),
                    "list_id" to lower(list),
                    "name" to "L$index",
                    "quantity" to 1,
                    "total_minor" to 100,
                    "position" to index % 2,
                ),
                "bill_lines",
            )
            for (line in crafted.take(4)) {
                tables.upsert(
                    obj(
                        "line_id" to lower(line),
                        "participant_id" to mixed(id, index),
                        "bill_id" to lower(bill),
                        "list_id" to lower(list),
                        "parts" to UNIT,
                    ),
                    "bill_claims",
                )
            }
            tables.upsert(
                obj(
                    "id" to mixed(id, index),
                    "list_id" to lower(list),
                    "from_guest" to "Jo",
                    "to_guest" to "Al",
                    "amount_minor" to 100 + index,
                    "currency" to "GBP",
                    "created_at" to times[index % 3],
                ),
                "bill_settlements",
            )
            tables.upsert(
                obj(
                    "id" to lower(UUID.randomUUID()),
                    "list_id" to lower(list),
                    "from_guest" to "Jo",
                    "to_guest" to "Al",
                    "amount_minor" to 1,
                    "currency" to "GBP",
                    "deleted_at" to "2026-11-12T11:00:00Z",
                    "declined_at" to if (index % 2 == 0) "2026-11-12T11:00:00Z" else "2026-11-12T08:00:00Z",
                ),
                "bill_settlements",
            )
            tables.upsert(
                obj(
                    "id" to mixed(id, index),
                    "list_id" to lower(list),
                    "name" to if (index % 2 == 0) "Rent" else "Gym",
                    "amount_minor" to 1000,
                    "repeats" to "monthly",
                    "anchor_date" to "2026-11-01",
                    "shares" to JsonArray(emptyList()),
                ),
                BillRows.RECURRENCES,
            )
        }
        val bills = BillWire.snapshots(tables)
        assertTrue(bills.size == crafted.size + 1 && bills.map { it.id } == newestFirst(bills).map { it.id })
        val shown = assertNotNull(bills.firstOrNull { it.id == bill })
        assertTrue(shown.participants.size == crafted.size && shown.participants == byPosition(shown.participants))
        assertTrue(shown.lines.size == crafted.size && shown.lines == lines(shown.lines))
        assertTrue(shown.claims.size == 4 * crafted.size && shown.claims == claims(shown.claims))
        val settlements = BillWire.settlements(tables)
        assertTrue(settlements.size == crafted.size && settlements == newestFirstS(settlements))
        val declined = BillWire.declinedSettlements(tables, Instant.MIN)
        assertTrue(declined.size == crafted.size && declined == declinedNewestFirst(declined))
        val templates = BillWire.recurrences(tables)
        assertTrue(
            templates.size == crafted.size &&
                templates == templates.sortedWith(compareBy<RecurrenceSnapshot>({ it.name }, { it.id.toString() })),
        )
    }

    /**
     * The store's own sorts: a payment's rows by id, the payments to confirm oldest first, and a pull's lists by id (the order of
     * the `in.(…)` it asks for).
     */
    @Test
    fun `the stores payments and pull keep their order`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.server.hasBalances = true
                device.start()
                val list = UUID.randomUUID()
                val group = UUID.randomUUID()
                val server = device.server
                val at = server.clock
                for (id in crafted.take(8)) {
                    server.putSettlement(
                        list,
                        id = id,
                        from = SAM,
                        to = device.me,
                        amount = 100,
                        status = "pending",
                        createdBy = SAM,
                        group = group,
                        at = at,
                    )
                }
                for ((index, id) in crafted.drop(8).take(12).withIndex()) {
                    server.putSettlement(
                        list,
                        id = id,
                        from = SAM,
                        to = device.me,
                        amount = 200,
                        status = "pending",
                        createdBy = SAM,
                        at = if (index % 3 == 0) at.minusSeconds(60) else at,
                    )
                }
                device.bills.refresh(listOf(list))
                val settlements = device.bills.settlements(list)
                assertEquals(20, settlements.size)
                val grouped = assertNotNull(settlements.firstOrNull { it.groupId == group })
                val payment = device.bills.payment(grouped)
                assertTrue(payment.size == 8 && payment == payment.sortedBy { it.id.toString().lowercase() })
                val seen = mutableSetOf<UUID>()
                val expected =
                    settlements
                        .filter { device.bills.canAnswer(it) }
                        .sortedWith(compareBy<BillSettlementSnapshot>({ it.createdAt ?: Instant.MIN }, { it.id.toString() }))
                        .filter { seen.add(it.groupId ?: it.id) }
                assertTrue(device.bills.toConfirm(listOf(list)).map { it.id } == expected.map { it.id } && expected.size == 13)

                val lists = crafted.takeLast(10)
                server.clearLog()
                device.bills.refresh(lists)
                val query = assertNotNull(server.log.firstOrNull { it.method == "GET" && it.path == "/rest/v1/bills" }?.query)
                val ids = lists.sortedBy { it.toString().uppercase() }.joinToString(",") { lower(it) }
                assertTrue(
                    java.net.URLDecoder
                        .decode(query, "UTF-8")
                        .startsWith("list_id=in.($ids)&"),
                    query,
                )
            } finally {
                device.remove()
            }
        }

    /** The pick banners dismissed together are kept in id order, after the ones already kept. */
    @Test
    fun `dismissed banners keep their order`() =
        runTest {
            val settings = InMemoryAppSettings()
            BillBannerStore.save(settings, crafted.take(3).toSet())
            BillBannerStore.save(settings, crafted.toSet())
            val kept = crafted.take(3).sortedBy { it.toString().uppercase() }
            val rest = crafted.filter { it !in kept }.sortedBy { it.toString().uppercase() }
            assertEquals(kept + rest, BillBannerStore.decode(settings[AppSetting.DISMISSED_BILL_BANNERS]).toList())
        }

    // A burst of realtime rows (IOS-E01)

    private class Burst(
        val bill: UUID,
        val places: List<UUID>,
        val changes: List<RealtimePostgresChange>,
    )

    /**
     * Sam's bill as the list's channel carries it, row by row as the server stores them (71 rows): the bill, five places (two at
     * one position), 30 lines (two at each position), the payer, 30 claims, two payments recorded at one time, a late copy of a
     * line older than the one held, and the fifth place removed for good (a key-only DELETE).
     */
    private fun samsBill(
        list: UUID,
        server: SharedBillsTest.BillServer,
        me: String,
    ): Burst {
        val changes = mutableListOf<RealtimePostgresChange>()

        fun put(
            table: String,
            row: JsonObject,
            kind: RealtimePostgresChange.Kind = RealtimePostgresChange.Kind.INSERT,
        ) {
            server.put(table, row, SAM)
            val key = BillTables.key(table, row) ?: return
            val stored = server.row(table, key) ?: return
            changes += RealtimePostgresChange(kind, table, stored, JsonObject(emptyMap()))
        }
        val bill = UUID.randomUUID()
        val b = lower(bill)
        val l = lower(list)
        put(
            "bills",
            obj(
                "id" to b,
                "list_id" to l,
                "source" to "manual",
                "mode" to "one_paid",
                "currency" to "GBP",
                "status" to "open",
                "merchant" to "Sam's",
                "created_by" to SAM,
                "payer_participant_id" to null,
                "service_minor" to 0,
                "service_split" to "pro_rata",
                "tip_minor" to 0,
                "tip_split" to "pro_rata",
                "tax_minor" to 0,
                "tax_split" to "pro_rata",
                "discount_minor" to 0,
                "discount_split" to "pro_rata",
            ),
        )
        val places = List(5) { UUID.randomUUID() }
        for ((index, id) in places.withIndex()) {
            val row =
                mutableMapOf<String, Any?>("id" to mixed(id, index), "bill_id" to b, "position" to listOf(0, 1, 1, 2, 3)[index])
            when (index) {
                0 -> row += mapOf("user_id" to SAM, "kind" to "member", "name" to "Sam")
                1 -> row += mapOf("user_id" to me, "kind" to "member", "name" to "Me")
                else -> row += mapOf("kind" to "guest", "name" to listOf("Jo", "Al", "Bo")[index - 2])
            }
            put("bill_participants", obj(*row.map { it.key to it.value }.toTypedArray()))
        }
        val lines = List(30) { UUID.randomUUID() }
        for ((index, id) in lines.withIndex()) {
            put(
                "bill_lines",
                obj(
                    "id" to mixed(id, index),
                    "bill_id" to b,
                    "name" to "Line $index",
                    "quantity" to 1,
                    "total_minor" to 100 + index,
                    "position" to index / 2,
                ),
            )
        }
        val payer = (server.row("bills", b) ?: JsonObject(emptyMap())).toMutableMap()
        payer["payer_participant_id"] = JsonPrimitive(lower(places[0]))
        put("bills", JsonObject(payer), RealtimePostgresChange.Kind.UPDATE)
        for ((index, line) in lines.withIndex()) {
            put(
                "bill_claims",
                obj("line_id" to lower(line), "participant_id" to lower(places[index % 4]), "bill_id" to b, "parts" to UNIT),
            )
        }
        repeat(2) {
            put(
                "bill_settlements",
                obj(
                    "id" to lower(UUID.randomUUID()),
                    "list_id" to l,
                    "bill_id" to null,
                    "from_user_id" to SAM,
                    "to_user_id" to me,
                    "amount_minor" to 500,
                    "currency" to "GBP",
                    "settled_at" to "2026-11-12T10:00:00Z",
                    "created_at" to "2026-11-12T10:00:00.000000+00:00",
                    "created_by" to SAM,
                ),
            )
        }
        val late = (server.row("bill_lines", lower(lines[0])) ?: JsonObject(emptyMap())).toMutableMap()
        late["name"] = JsonPrimitive("An older name")
        late["updated_at"] = JsonPrimitive("2026-11-12T09:00:00.000000+00:00")
        changes += RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, "bill_lines", JsonObject(late), JsonObject(emptyMap()))
        server.tables["bill_participants"]?.remove(lower(places[4]))
        changes +=
            RealtimePostgresChange(
                RealtimePostgresChange.Kind.DELETE,
                "bill_participants",
                JsonObject(emptyMap()),
                obj("id" to lower(places[4])),
            )
        return Burst(bill, places.take(4), changes)
    }

    /** What a list shows: its bills, payments, templates and declined payments, in their order. */
    private data class Shown(
        val bills: List<BillSnapshot>,
        val settlements: List<BillSettlementSnapshot>,
        val recurrences: List<RecurrenceSnapshot>,
        val declined: List<BillSettlementSnapshot>?,
    )

    private fun shown(
        store: SharedBills,
        list: UUID,
    ) = Shown(store.billsNow(list), store.settlements(list), store.recurrences(list), store.heldDeclined(list))

    /**
     * One bill made on another phone arrives as 71 rows; once they've all been applied, the list shows exactly what a pull of the
     * same rows shows, in the same order, and nothing was pulled meanwhile.
     */
    @Test
    fun `a burst of realtime rows ends as a pull of the same rows shows`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                device.bills.refresh(listOf(list))
                val burst = samsBill(list, device.server, device.me)
                assertEquals(71, burst.changes.size)
                device.server.clearLog()
                for (change in burst.changes) device.bills.apply(change)
                device.bills.settle()
                assertTrue(device.server.log.isEmpty(), "Every row ordered by its stamp: nothing pulled")
                val afterBurst = shown(device.bills, list)
                device.bills.refresh(listOf(list))
                assertEquals(afterBurst, shown(device.bills, list), "What the burst left is what a pull of the same rows shows")
                val sams = assertNotNull(device.bills.billNow(burst.bill))
                assertTrue(sams.participants.map { it.id } == byPosition(sams.participants).map { it.id })
                assertEquals(burst.places.toSet(), sams.participants.map { it.id }.toSet())
                assertTrue(sams.lines.size == 30 && sams.lines == lines(sams.lines) && sams.lines.none { it.name == "An older name" })
                assertTrue(sams.claims.size == 30 && sams.claims == claims(sams.claims) && sams.payerParticipantId == burst.places[0])
                assertTrue(afterBurst.settlements.size == 2 && afterBurst.settlements == newestFirstS(afterBurst.settlements))
                assertEquals(listOf(burst.bill), afterBurst.bills.map { it.id })
            } finally {
                device.remove()
            }
        }

    /**
     * Screens collecting [values], each told of a change as it's emitted (the value they start with isn't counted): iOS's
     * `Redraws`, one per screen.
     */
    private class Screens(
        test: TestScope,
        values: List<Flow<*>>,
    ) {
        private val told = IntArray(values.size)
        val counts: List<Int> get() = told.toList()

        init {
            for ((index, flow) in values.withIndex()) {
                test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) { flow.drop(1).collect { told[index]++ } }
            }
        }
    }

    /**
     * The same burst on a store whose clock counts its reads (a rebuild reads it once, and nothing else on a realtime row's path
     * does): nothing is rebuilt while the rows arrive, and the list once after. A screen collecting each of the four values is
     * told nothing while the rows arrive and once after, and only for what changed (the bills and the payments, not the
     * templates or the declined payments). The end state is still a pull's.
     */
    @Test
    fun `a burst rebuilds its list once and tells the screens once`() =
        runTest {
            val device = BillDevice(this)
            try {
                val clock = device.clock
                var rebuilds = 0
                val bills =
                    SharedBills(
                        device.auth,
                        device.rest,
                        device.rpc,
                        backgroundScope,
                        BillOutbox(device.outboxFile),
                        BillCache(device.cacheDirectory),
                        sleep = { false },
                        now = {
                            rebuilds += 1
                            clock.now
                        },
                    ).also { it.listRole = { ShareRole.OWNER } }
                bills.probeIfNeeded()
                bills.settle()
                val list = UUID.randomUUID()
                bills.refresh(listOf(list))
                val first = samsBill(list, device.server, device.me)
                rebuilds = 0
                for (change in first.changes) bills.apply(change)
                assertEquals(0, rebuilds, "Nothing rebuilt while the rows arrive")
                bills.settle()
                assertEquals(1, rebuilds, "The list rebuilt once, after the burst")
                assertTrue(bills.billNow(first.bill)?.lines?.size == 30 && rebuilds == 1)

                val screens =
                    Screens(this, listOf(bills.billsByList, bills.settlementsByList, bills.recurrencesByList, bills.declinedByList))
                val second = samsBill(list, device.server, device.me)
                for (change in second.changes) bills.apply(change)
                assertEquals(listOf(0, 0, 0, 0), screens.counts, "No screen told while the rows arrive")
                bills.settle()
                assertEquals(listOf(1, 1, 0, 0), screens.counts, "Then once, for what changed: the bills and the payments")
                val shown = shown(bills, list)
                assertTrue(shown.bills.map { it.id }.toSet() == setOf(first.bill, second.bill) && shown.settlements.size == 4)
                bills.refresh(listOf(list))
                assertEquals(shown, shown(bills, list), "What the bursts left is what a pull of the same rows shows")
            } finally {
                device.remove()
            }
        }

    /**
     * Read while its burst is still arriving, a list is already what its rows say (the store's own reads and a screen's alike):
     * only telling the screens waits.
     */
    @Test
    fun `a list read mid burst is what its rows say`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                device.bills.refresh(listOf(list))
                val burst = samsBill(list, device.server, device.me)
                val screen = Screens(this, listOf(device.bills.billsByList))
                for ((index, change) in burst.changes.withIndex()) {
                    device.bills.apply(change)
                    if (index == 5) {
                        val bill = assertNotNull(device.bills.billNow(burst.bill))
                        assertTrue(bill.participants.size == 5 && bill.lines.isEmpty())
                    }
                    if (index == 36) assertEquals(burst.places[0], device.bills.billNow(burst.bill)?.payerParticipantId)
                }
                val read = assertNotNull(device.bills.billNow(burst.bill))
                assertEquals(30, read.claims.size)
                assertEquals(listOf(0), screen.counts, "No screen told while the rows arrive")
                device.bills.settle()
                assertEquals(listOf(1), screen.counts)
            } finally {
                device.remove()
            }
        }

    /**
     * A burst's list forgotten (the user left it), or the account changed, before the burst has passed: nothing of it comes back
     * when the burst would have been told, and nothing of it waits to be rebuilt or told ([SharedBills.listsAwaitingRebuild]
     * and a screen's tellings pin the waiting sets; the rebuild's guard alone keeps a forgotten list's values out).
     */
    @Test
    fun `a list forgotten or an account changed mid burst stays gone`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                device.bills.refresh(listOf(list))
                val burst = samsBill(list, device.server, device.me)
                for (change in burst.changes) device.bills.apply(change)
                assertEquals(setOf(list), device.bills.listsAwaitingRebuild, "The burst's rows wait for their rebuild")
                device.bills.forget(listOf(list))
                assertTrue(device.bills.listsAwaitingRebuild.isEmpty(), "A forgotten list waits for nothing")
                device.bills.settle()
                assertTrue(
                    device.bills.billNow(burst.bill) == null &&
                        device.bills.billsNow(list).isEmpty() &&
                        device.bills.settlements(list).isEmpty(),
                )
                // Nor is any of it told.
                assertTrue(device.bills.billsByList.first()[list] == null && device.bills.settlementsByList.first()[list] == null)
                device.bills.refresh(listOf(list))
                assertNotNull(device.bills.billNow(burst.bill))
                val more = samsBill(list, device.server, device.me)
                for (change in more.changes.take(20)) device.bills.apply(change)
                device.bills.billsNow(list) // a read mid-burst rebuilds the list silently: its change is left to tell
                for (change in more.changes.drop(20)) device.bills.apply(change)
                assertEquals(setOf(list), device.bills.listsAwaitingRebuild)
                device.bills.resetForAccountTransition()
                assertTrue(device.bills.listsAwaitingRebuild.isEmpty(), "The old account's rows wait for nothing")
                val screen = Screens(this, listOf(device.bills.billsByList))
                device.bills.settle()
                assertEquals(listOf(0), screen.counts, "What the old account changed is not told to the next one's screens")
                assertTrue(
                    device.bills.billsNow(list).isEmpty() &&
                        device.bills.settlements(list).isEmpty() &&
                        device.bills.billNow(more.bill) == null,
                )
                val toldBills = device.bills.billsByList.first()
                val toldSettlements = device.bills.settlementsByList.first()
                assertTrue(toldBills.isEmpty() && toldSettlements.isEmpty())
            } finally {
                device.remove()
            }
        }

    /**
     * A row that changes nothing shown (a late, older copy) tells no screen; another member's claim tells only the bills' screens
     * (a list's value is replaced only when it changed); this phone's own change tells them at once.
     */
    @Test
    fun `only what changed is told`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.start()
                val list = UUID.randomUUID()
                val bill = device.createBill(list)
                val store = device.bills
                val mine = assertNotNull(store.myParticipantId(bill))
                val sams = assertNotNull(bill.participants.firstOrNull { it.userId == SAM }).id
                // Each screen reads one of the list's values, and is told again only when that value is not equal to what it read.
                val screens: List<Flow<Any?>> =
                    listOf(
                        store.billsByList.map { it[list] },
                        store.settlementsByList.map { it[list] },
                        store.recurrencesByList.map { it[list] },
                        store.declinedByList.map { it[list] },
                    ).map { it.distinctUntilChanged() }
                val told = IntArray(screens.size)
                for ((index, screen) in screens.withIndex()) {
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { screen.collect { told[index]++ } }
                }
                val seen = told.copyOf()

                fun counts() = told.indices.map { told[it] - seen[it] }
                val late =
                    (
                        assertNotNull(
                            device.server.row("bills", lower(bill.id)),
                        ) as Map<String, kotlinx.serialization.json.JsonElement>
                    ).toMutableMap()
                late["merchant"] = JsonPrimitive("An older name")
                late["updated_at"] = JsonPrimitive("2026-11-12T09:00:00.000000+00:00")
                store.apply(RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, "bills", JsonObject(late), JsonObject(emptyMap())))
                store.settle()
                assertEquals(listOf(0, 0, 0, 0), counts(), "An older copy changes nothing")
                device.server.put(
                    "bill_claims",
                    obj(
                        "line_id" to lower(bill.lines[0].id),
                        "participant_id" to lower(sams),
                        "bill_id" to lower(bill.id),
                        "parts" to UNIT,
                    ),
                )
                store.apply(
                    RealtimePostgresChange(
                        RealtimePostgresChange.Kind.INSERT,
                        "bill_claims",
                        assertNotNull(device.server.row("bill_claims", "${lower(bill.lines[0].id)}:${lower(sams)}")),
                        JsonObject(emptyMap()),
                    ),
                )
                store.settle()
                assertEquals(listOf(1, 0, 0, 0), counts(), "A claim changes the bills only")
                store.setClaim(UNIT, bill.lines[1].id, mine, bill.id)
                assertEquals(listOf(2, 0, 0, 0), counts(), "This phone's change is told at once")
                store.settle()
            } finally {
                device.remove()
            }
        }

    /**
     * A grouped payment's Remove, confirmed within a burst's 50 ms of the recipient's confirming rows, judges the rows as they
     * are now: [SharedBills.payment] catches up first (else [SharedBills.canRemove] judges the pending ones, and the take-back
     * queues a tombstone the server refuses).
     */
    @Test
    fun `a payment read mid burst is what its rows say`() =
        runTest {
            val device = BillDevice(this)
            device.server.hasBalances = true
            device.role = ShareRole.EDITOR
            try {
                device.start()
                val list = UUID.randomUUID()
                val group = UUID.randomUUID()
                // I recorded a settle-up with two rows to Sam; it waits for Sam, and I can cancel it.
                val first =
                    device.server.putSettlement(
                        list,
                        from = device.me,
                        to = SAM,
                        amount = 1000,
                        status = "pending",
                        createdBy = device.me,
                        group = group,
                    )
                val second =
                    device.server.putSettlement(
                        list,
                        from = device.me,
                        to = SAM,
                        amount = 500,
                        currency = "EUR",
                        status = "pending",
                        createdBy = device.me,
                        group = group,
                    )
                device.bills.refresh(listOf(list))
                val row = assertNotNull(device.bills.settlements(list).firstOrNull { it.id == first })
                assertTrue(
                    device.bills.payment(row).size == 2 && device.bills.canRemove(device.bills.payment(row)),
                    "Mine to cancel while it's pending",
                )
                // Sam confirms both: the confirming rows arrive, and the Remove is confirmed before the burst has passed.
                for (id in listOf(first, second)) {
                    device.server.changeSettlement(id) {
                        it["status"] = JsonPrimitive("confirmed")
                        it["confirmed_by"] = JsonPrimitive(SAM)
                    }
                    val stored = assertNotNull(device.server.row("bill_settlements", lower(id)))
                    device.bills.apply(
                        RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, "bill_settlements", stored, JsonObject(emptyMap())),
                    )
                }
                val rows = device.bills.payment(row)
                assertTrue(
                    rows.size == 2 && rows.all { it.status == BillSettlementStatus.CONFIRMED && it.confirmedBy == SAM },
                    "The confirmed rows, not the pending ones the screen last drew",
                )
                assertFalse(device.bills.canRemove(rows), "Sam's to remove now, not mine")
                device.bills.settle()
            } finally {
                device.remove()
            }
        }
}
