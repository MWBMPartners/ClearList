package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.snapshot
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.SettlementPlan
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * The migration harness. Each future schema version adds a test here that
 * builds the previous version from its exported schema, fills it, migrates it
 * with [ClearlistMigrations] and checks nothing was lost.
 */
@RunWith(AndroidJUnit4::class)
class ClearlistMigrationsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            context.getDatabasePath(ClearlistDatabase.FILE_NAME),
            AndroidSQLiteDriver(),
            ClearlistDatabase::class,
        )

    @Test
    fun `the exported version 1 schema is the schema the app opens`() =
        runTest {
            helper.createDatabase(1).close()

            helper.runMigrationsAndValidate(ClearlistDatabase.VERSION, ClearlistMigrations.all).close()
        }

    @Test
    fun `the app opens a version 1 database file and reads what it holds`() =
        runTest {
            helper.createDatabase(1).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Groceries', '🛒', 'grocery', '#34C759', " +
                        "0, 0, 1, 0, '2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                close()
            }

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))
                assertEquals("Groceries", list?.name)
                assertEquals(true, list?.isPermanent)
            } finally {
                db.close()
            }
        }

    /** Links on items (M1): version 2 adds `list_items.link`, null for every item that was there. */
    @Test
    fun `a version 1 database migrates to version 2 with its items and no links`() =
        runTest {
            helper.createDatabase(1).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(
                            1,
                        )}', '', 'Wedding gifts', '🎁', 'general', '#34C759', " +
                        "0, 0, 0, 0, '2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt) VALUES ('${id(10)}', '', '${id(1)}', 'Kettle', '', 1.0, 'each', 'other', 0, 0, 0, " +
                        "'2026-10-28T09:15:30.000000000Z')",
                )
                close()
            }

            helper.runMigrationsAndValidate(2, listOf(ClearlistMigrations.MIGRATION_1_2)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val item = db.listItemDao().item(PERSONAL_SCOPE, id(10))
                assertEquals("Kettle", item?.name)
                assertEquals(null, item?.link)
                db.listItemDao().upsert(item!!.copy(link = "https://example.com/kettle"))
                assertEquals("https://example.com/kettle", db.listItemDao().item(PERSONAL_SCOPE, id(10))?.link)
            } finally {
                db.close()
            }
        }

    /**
     * Crossing out (M2): version 3 adds `list_items.crossedOutAt` and `crossedOutBy`, null for every item that was there,
     * so none is crossed out; a link stored at version 2 is kept.
     */
    @Test
    fun `the app opens a version 2 database file and keeps its items, none crossed out`() =
        runTest {
            helper.createDatabase(2).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Groceries', '🛒', 'grocery', '#34C759', " +
                        "0, 0, 0, 0, '2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, link) VALUES ('${id(10)}', '', '${id(1)}', 'Milk', '', 1.0, 'each', 'dairy', 0, 0, 0, " +
                        "'2026-10-28T09:15:30.000000000Z', 'https://example.com/milk')",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt) VALUES ('${id(11)}', '', '${id(1)}', 'Bread', '', 1.0, 'each', 'bakery', 1, 0, 1, " +
                        "'2026-10-28T09:15:30.000000000Z')",
                )
                close()
            }

            helper.runMigrationsAndValidate(3, listOf(ClearlistMigrations.MIGRATION_2_3)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val items = db.listItemDao().items(PERSONAL_SCOPE, id(1)).map { it.toDomain() }
                assertEquals(listOf("Milk", "Bread"), items.sortedBy { it.sortOrder }.map { it.name })
                assertTrue(items.none { it.crossedOutAt != null || it.crossedOutBy != null || it.isCrossedOut })
                assertEquals("https://example.com/milk", items.first { it.name == "Milk" }.link)
                val at = Instant.parse("2026-11-07T09:00:00.250Z")
                val milk = db.listItemDao().item(PERSONAL_SCOPE, id(10))!!
                db.listItemDao().upsert(milk.copy(crossedOutAt = at, crossedOutBy = "Sam"))
                val crossed = db.listItemDao().item(PERSONAL_SCOPE, id(10))?.toDomain()
                assertEquals(at, crossed?.crossedOutAt)
                assertEquals("Sam", crossed?.crossedOutBy)
                assertTrue(crossed?.isCrossedOut == true)
            } finally {
                db.close()
            }
        }

    /**
     * Places and dates (M4): version 4 adds `lists.eventEndDate` and the structured place's six columns, null for every
     * list that was there, so none has an end or a place; its event and its items' cross-outs are kept, and the new
     * columns then hold a place and an end.
     */
    @Test
    fun `a version 3 database migrates to version 4 with its lists and no places`() =
        runTest {
            helper.createDatabase(3).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, eventDate, eventPlace, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, " +
                        "recurrenceMinute, reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Barcelona', '🏖️', " +
                        "'packing', '#FF9500', 0, 0, 0, 0, '2026-11-20T09:00:00.000000000Z', 'Barcelona', " +
                        "'2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, crossedOutAt, crossedOutBy) VALUES ('${id(10)}', '', '${id(1)}', 'Sunscreen', '', 1.0, " +
                        "'each', 'other', 0, 0, 0, '2026-10-28T09:15:30.000000000Z', '2026-11-07T09:00:00.000000000Z', 'Sam')",
                )
                close()
            }

            helper.runMigrationsAndValidate(4, listOf(ClearlistMigrations.MIGRATION_3_4)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertEquals("Barcelona", list.eventPlace)
                assertEquals(Instant.parse("2026-11-20T09:00:00Z"), list.eventDate)
                assertEquals(null, list.eventEndDate)
                assertEquals(null, list.place)
                assertEquals("Sam", db.listItemDao().item(PERSONAL_SCOPE, id(10))?.crossedOutBy)
                val place = Place("Barcelona", "Catalonia, Spain", 41.3874, 2.1686, null, "Europe/Madrid")
                val end = Instant.parse("2026-11-23T18:00:00Z")
                db.clearListDao().upsert(list.copy(place = place, eventEndDate = end).toEntity())
                val stored = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertEquals(place, stored.place)
                assertEquals(end, stored.eventEndDate)
            } finally {
                db.close()
            }
        }

    /**
     * Trips (M5, docs/plans/designs/M5-trips.md §1.4): version 5 adds the tree's four columns on `lists` (with an index by
     * root and by parent) and a plan's fourteen fields on `list_items`, null for every row that was there, so nothing is a
     * trip or a plan; the lists' places and the items' links are kept, and the new columns then hold a stop and a plan.
     */
    @Test
    fun `a version 4 database migrates to version 5 with no trips`() =
        runTest {
            helper.createDatabase(4).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, eventDate, eventPlace, placeName, placeLatitude, placeLongitude, placeTimeZoneId, createdAt, " +
                        "updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, reminderEnabled, " +
                        "reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Italy', '🧭', 'general', '#2DD4BF', 0, 0, 0, 0, " +
                        "'2026-06-01T10:00:00.000000000Z', 'Rome', 'Rome', 41.893, 12.483, 'Europe/Rome', " +
                        "'2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, link) VALUES ('${id(
                            10,
                        )}', '', '${id(1)}', 'Colosseum', '', 1.0, 'each', 'other', 0, 0, 0, " +
                        "'2026-10-28T09:15:30.000000000Z', 'https://example.com/colosseum')",
                )
                close()
            }

            helper.runMigrationsAndValidate(5, listOf(ClearlistMigrations.MIGRATION_4_5)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertEquals("Rome", list.place?.name)
                assertEquals(null, list.layout)
                assertEquals(null, list.parentListId)
                assertEquals(null, list.rootListId)
                assertEquals(null, list.sortOrderInParent)
                assertTrue(list.isEverydayList)
                val item = db.listItemDao().item(PERSONAL_SCOPE, id(10))!!.toDomain()
                assertEquals("https://example.com/colosseum", item.link)
                assertEquals(null, item.startAt)
                assertEquals(null, item.dayDate)
                assertEquals(null, item.place)
                assertEquals(null, item.costMinor)
                // The new columns hold a trip, a stop and a plan.
                val trip = list.copy(layout = TripLayout.ITINERARY)
                val stop =
                    com.mwbm.clearlist.core.model.ClearList(
                        id = id(2),
                        name = "Rome",
                        layout = TripLayout.ITINERARY,
                        parentListId = id(1),
                        rootListId = id(1),
                        sortOrderInParent = 3,
                        isArchived = true,
                        archiveReason = TripLayout.FILED_REASON,
                    )
                db.clearListDao().upsert(trip.toEntity())
                db.clearListDao().upsert(stop.toEntity())
                val plan =
                    item.copy(
                        startAt = Instant.parse("2026-06-02T08:30:00Z"),
                        durationMinutes = 90,
                        dayDate = "2026-06-02",
                        place = Place("Colosseum", null, 41.89021, 12.492231, null, "Europe/Rome"),
                        bookingRef = "AB12",
                        costMinor = 1_800,
                        currency = "EUR",
                        travelModeToNext = "walk",
                    )
                db.listItemDao().upsert(plan.toEntity(id(2), PERSONAL_SCOPE))
                assertEquals(
                    stop,
                    db
                        .clearListDao()
                        .list(PERSONAL_SCOPE, id(2))!!
                        .toDomain()
                        .copy(createdAt = stop.createdAt, updatedAt = stop.updatedAt),
                )
                assertEquals(plan, db.listItemDao().item(PERSONAL_SCOPE, id(10))!!.toDomain())
                assertEquals(
                    listOf(id(1), id(2)),
                    db
                        .clearListDao()
                        .listsInTree(id(1), "user-a")
                        .map { it.id }
                        .sortedBy { it.toString() },
                )
                // A stop is never on Home.
                assertEquals(
                    listOf(id(1)),
                    db
                        .clearListDao()
                        .observeHomeLists("user-a")
                        .first()
                        .map { it.id },
                )
            } finally {
                db.close()
            }
        }

    /**
     * Personal bills (M7, docs/plans/designs/M7-bills.md §1.6): version 6 adds the five bill tables, empty, and leaves
     * everything that was there; the new tables then hold a bill on that list, its lines, people and claims.
     */
    @Test
    fun `a version 5 database migrates to version 6 with empty bill tables`() =
        runTest {
            helper.createDatabase(5).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, layout, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, " +
                        "recurrenceMinute, reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(
                            1,
                        )}', '', 'Dinner', '🍽️', 'general', '#2DD4BF', " +
                        "0, 0, 0, 0, 'itinerary', '2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                close()
            }

            helper.runMigrationsAndValidate(6, listOf(ClearlistMigrations.MIGRATION_5_6)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertEquals("Dinner", list.name)
                assertEquals(TripLayout.ITINERARY, list.layout)
                assertTrue(db.billDao().allBills().isEmpty())
                assertTrue(db.billDao().settlements().isEmpty())
                val store = RoomBillStore(db)
                val draft =
                    com.mwbm.clearlist.core.featureslogic.BillDraft(
                        lines =
                            listOf(
                                com.mwbm.clearlist.core.featureslogic.BillDraft
                                    .Line(name = "Pasta", totalMinor = 1200),
                            ),
                    )
                val bill =
                    store.create(
                        draft,
                        id(1),
                        listOf(
                            com.mwbm.clearlist.core.featureslogic.BillPerson
                                .Guest("Sam"),
                        ),
                        com.mwbm.clearlist.core.featureslogic.BillPerson.Me,
                        com.mwbm.clearlist.core.featureslogic.BillMode.ONE_PAID,
                    )
                store.setClaim(
                    com.mwbm.clearlist.core.featureslogic.BillMath.PARTS_PER_UNIT,
                    bill.lines[0].id,
                    bill.participants[1].id,
                    bill.id,
                )
                val stored = store.bills(id(1)).single()
                assertEquals(listOf("Pasta"), stored.lines.map { it.name })
                assertEquals(2, stored.participants.size)
                assertEquals(1, stored.claims.size)
            } finally {
                db.close()
            }
        }

    /**
     * Settle up (M8, docs/plans/designs/M8-balances.md §2.6, §10): version 7 adds four optional columns to the settlements, the
     * group and the paid fields, and leaves every row that was there: a settlement recorded before reads with no group and no paid
     * fields, as confirmed as ever; a plan recorded after (a converted settle-up, in one group) reads back whole.
     */
    @Test
    fun `a version 6 database migrates to version 7 keeping its settlements`() =
        runTest {
            helper.createDatabase(6).apply {
                execSQL(
                    "INSERT INTO bill_settlements (id, listId, billId, fromIsMe, fromName, toIsMe, toName, amountMinor, currency, " +
                        "settledAt, createdAt) VALUES ('${id(31)}', '${id(1)}', NULL, 0, 'Sam', 1, NULL, 1710, 'GBP', " +
                        "'2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z')",
                )
                close()
            }

            helper.runMigrationsAndValidate(7, listOf(ClearlistMigrations.MIGRATION_6_7)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val kept = db.billDao().settlements().single()
                assertEquals(id(31), kept.id)
                assertEquals(1710L, kept.amountMinor)
                assertEquals("Sam", kept.fromName)
                assertNull(kept.groupId)
                assertNull(kept.paidAmountMinor)
                assertNull(kept.paidCurrency)
                assertNull(kept.fxDate)
                val shown = kept.snapshot()
                assertNull(shown.groupId)
                assertNull(shown.paidMinor)
                assertEquals(BillSettlementStatus.CONFIRMED, shown.status)
                // A converted settle-up after the migration: two rows, one group, the paid fields on each.
                val group = id(90)
                val plan =
                    SettlementPlan(
                        rows =
                            listOf(
                                SettlementPlan.Row(
                                    BillSettlementSnapshot.Party.Me,
                                    BillSettlementSnapshot.Party.Guest("Sam"),
                                    2340,
                                    "GBP",
                                ),
                                SettlementPlan.Row(
                                    BillSettlementSnapshot.Party.Guest("Sam"),
                                    BillSettlementSnapshot.Party.Me,
                                    1000,
                                    "EUR",
                                ),
                            ),
                        groupId = group,
                        paid = SettlementPlan.Paid(1504, "GBP", "2026-11-12"),
                    )
                val store = RoomBillStore(db)
                store.record(plan, id(1))
                val rows = store.settlements(id(1))
                assertEquals(3, rows.size)
                assertEquals(2, rows.count { it.groupId == group && it.paidMinor == 1504L && it.fxDate == "2026-11-12" })
                assertEquals(1, rows.count { it.groupId == null })
            } finally {
                db.close()
            }
        }

    /**
     * "I didn't have any" (M9d, docs/plans/designs/M9d-grocery-splits-optout-price.md §2.4): version 8 adds `bill_claims.hadNone`
     * (not null, default 0). A claim recorded before keeps its parts and reads as a claim, not a mark; after the migration a mark is
     * written, read back and cleared by a claim, as the stores do it.
     */
    @Test
    fun `a version 7 database migrates to version 8 keeping its claims as claims`() =
        runTest {
            val unit = com.mwbm.clearlist.core.featureslogic.BillMath.PARTS_PER_UNIT
            helper.createDatabase(7).apply {
                execSQL(
                    "INSERT INTO bills (id, listId, source, mode, currency, serviceMinor, serviceSplit, tipMinor, tipSplit, taxMinor, " +
                        "taxSplit, discountMinor, discountSplit, status, createdAt, updatedAt) VALUES ('${id(1)}', NULL, 'manual', " +
                        "'one_paid', 'GBP', 0, 'pro_rata', 0, 'pro_rata', 0, 'pro_rata', 0, 'pro_rata', 'open', " +
                        "'2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z')",
                )
                for ((index, name) in listOf("Pasta", "Wine").withIndex()) {
                    execSQL(
                        "INSERT INTO bill_lines (id, billId, name, quantity, totalMinor, position) VALUES " +
                            "('${id(11 + index)}', '${id(1)}', '$name', 1, 1200, $index)",
                    )
                }
                execSQL("INSERT INTO bill_participants (id, billId, isMe, position) VALUES ('${id(21)}', '${id(1)}', 1, 0)")
                execSQL(
                    "INSERT INTO bill_claims (lineId, participantId, billId, parts, updatedAt) VALUES " +
                        "('${id(11)}', '${id(21)}', '${id(1)}', $unit, '2026-10-28T09:15:30.000000000Z')",
                )
                close()
            }

            helper.runMigrationsAndValidate(8, listOf(ClearlistMigrations.MIGRATION_7_8)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val kept =
                    db
                        .billDao()
                        .bill(id(1))!!
                        .claims
                        .single()
                assertEquals(unit.toInt(), kept.parts)
                assertEquals(false, kept.hadNone)
                val store = RoomBillStore(db)
                val before = store.bill(id(1))!!
                assertEquals(
                    listOf(
                        com.mwbm.clearlist.core.featureslogic.BillMath
                            .Claim(id(11), id(21), unit),
                    ),
                    before.claims,
                )
                assertTrue(before.hadNone.isEmpty())
                // A mark on the other line, kept through a read back; a claim on it clears it.
                store.setHadNone(true, id(12), id(21), id(1))
                val marked = store.bill(id(1))!!
                assertEquals(
                    setOf(
                        com.mwbm.clearlist.core.featureslogic.BillMath
                            .LinePerson(id(12), id(21)),
                    ),
                    marked.hadNone,
                )
                assertEquals(1, marked.claims.size)
                assertEquals(
                    true,
                    db
                        .billDao()
                        .bill(id(1))!!
                        .claims
                        .single { it.lineId == id(12) }
                        .hadNone,
                )
                store.setClaim(unit, id(12), id(21), id(1))
                assertTrue(store.bill(id(1))!!.hadNone.isEmpty())
                assertEquals(
                    false,
                    db
                        .billDao()
                        .bill(id(1))!!
                        .claims
                        .single { it.lineId == id(12) }
                        .hadNone,
                )
            } finally {
                db.close()
            }
        }

    /**
     * The link price check (M9e, docs/plans/designs/M9e-link-price-check.md §2.3): version 9 adds `list_items.linkPriceMinor`,
     * `linkPriceCurrency`, `linkPriceAt` and `linkPriceKey`, null for every item that was there, so none has a starting price;
     * each item keeps its link, plan cost and cross-out, and the new columns then hold a baseline, read back whole.
     */
    @Test
    fun `a version 8 database migrates to version 9 with no link price on any item`() =
        runTest {
            val kettle = "https://www.johnlewis.com/le-creuset-casserole/p123"
            helper.createDatabase(8).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Wedding gifts', '🎁', 'general', " +
                        "'#34C759', 0, 0, 0, 0, '2026-10-28T09:15:30.000000000Z', '2026-10-28T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, link, estimatedPrice) VALUES ('${id(10)}', '', '${id(1)}', 'Casserole', '', 1.0, 'each', " +
                        "'other', 0, 0, 0, '2026-10-28T09:15:30.000000000Z', '$kettle', 239.0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, costMinor, currency, crossedOutAt, crossedOutBy) VALUES ('${id(11)}', '', '${id(1)}', " +
                        "'Dinner', '', 1.0, 'each', 'other', 0, 0, 1, '2026-10-28T09:15:30.000000000Z', 4500, 'EUR', " +
                        "'2026-11-07T09:00:00.000000000Z', 'Sam')",
                )
                close()
            }

            helper.runMigrationsAndValidate(9, listOf(ClearlistMigrations.MIGRATION_8_9)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val stored = db.listItemDao().items(PERSONAL_SCOPE, id(1)).sortedBy { it.sortOrder }
                assertEquals(listOf("Casserole", "Dinner"), stored.map { it.name })
                for (row in stored) {
                    assertNull(row.linkPriceMinor)
                    assertNull(row.linkPriceCurrency)
                    assertNull(row.linkPriceAt)
                    assertNull(row.linkPriceKey)
                }
                val (casserole, dinner) = stored.map { it.toDomain() }
                assertNull(casserole.linkPrice)
                assertNull(dinner.linkPrice)
                assertEquals(kettle, casserole.link)
                assertEquals(239.0, casserole.estimatedPrice)
                assertEquals(4500L, dinner.costMinor)
                assertEquals("EUR", dinner.currency)
                assertEquals("Sam", dinner.crossedOutBy)
                // The new columns hold a starting price, all four read back as one baseline.
                val baseline = LinkPriceBaseline(23_900, "GBP", Instant.parse("2026-10-03T09:41:00Z"), "427696a74965f92b")
                db.listItemDao().upsert(casserole.copy(linkPrice = baseline).toEntity(id(1), PERSONAL_SCOPE))
                val priced = db.listItemDao().item(PERSONAL_SCOPE, id(10))!!
                assertEquals(23_900L, priced.linkPriceMinor)
                assertEquals("427696a74965f92b", priced.linkPriceKey)
                assertEquals(baseline, priced.toDomain().linkPrice)
                assertTrue(priced.toDomain().linkPrice!!.appliesTo(kettle))
            } finally {
                db.close()
            }
        }

    /**
     * List groups and item rules (docs/groups/DESIGN.md §5.1): version 10 adds the group id and the List Rules to `lists` and
     * who added and ticked an item, and its pending tick, to `list_items`. Every list that was there has no group and the Everyday
     * rules, every item no known author; the new columns then hold a group, Chores rules and a pending tick, read back whole.
     */
    @Test
    fun `a version 9 database migrates to version 10 with no group and the Everyday rules`() =
        runTest {
            helper.createDatabase(9).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute) VALUES ('${id(1)}', '', 'Chores', '🧹', 'general', " +
                        "'#34C759', 0, 0, 0, 0, '2026-12-18T09:15:30.000000000Z', '2026-12-18T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt) VALUES ('${id(10)}', '', '${id(1)}', 'Bins', '', 1.0, 'each', 'other', 0, 0, 0, " +
                        "'2026-12-18T09:15:30.000000000Z')",
                )
                close()
            }

            helper.runMigrationsAndValidate(10, listOf(ClearlistMigrations.MIGRATION_9_10)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertNull(list.groupId)
                assertEquals(ListRules.EVERYDAY, list.rules)
                assertTrue(list.rulesFollowGroup)
                assertEquals(0, list.rulesRev)
                val bins = db.listItemDao().item(PERSONAL_SCOPE, id(10))!!.toDomain()
                assertNull(bins.addedByUserId)
                assertFalse(bins.isTickPending)
                // The new columns hold what the server wrote.
                val group = id(2)
                db.clearListDao().upsert(
                    list.copy(groupId = group, rules = ListRules.CHORES, rulesFollowGroup = false, rulesRev = 3).toEntity(),
                )
                val stored = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertEquals(group, stored.groupId)
                assertEquals(ListRules.CHORES, stored.rules)
                assertFalse(stored.rulesFollowGroup)
                assertEquals(3, stored.rulesRev)
                val pending =
                    bins.copy(
                        addedByUserId = "u-1",
                        tickPendingBy = "u-2",
                        tickPendingAt = Instant.parse("2026-12-18T10:00:00Z"),
                        tickPendingName = "Sam",
                    )
                db.listItemDao().upsert(pending.toEntity(id(1), PERSONAL_SCOPE))
                assertEquals(pending, db.listItemDao().item(PERSONAL_SCOPE, id(10))!!.toDomain())
            } finally {
                db.close()
            }
        }

    /**
     * ClearList V2 Phase 6 (docs/clearlist-v2/ARCHITECTURE.md A6): version 11 adds a planned meal and what a meal plan put on an
     * item to `list_items`, and the structured recipe and its server revision to `recipes`. Every row that was there keeps its
     * values and its list, and reads as having none. V1's rule is as it was: a list still takes its recipes with it.
     */
    @Test
    fun `a version 10 database migrates to version 11 with no meals and its recipes on their lists`() =
        runTest {
            helper.createDatabase(10).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute, ruleMembersAdd, ruleMembersTick, ruleTickApproval, " +
                        "ruleMembersClear, ruleMembersDeleteOwn, rulesFollowGroup, rulesRev) VALUES ('${id(1)}', '', 'Dinner', '🥧', " +
                        "'grocery', '#34C759', 0, 0, 0, 0, '2026-12-18T09:15:30.000000000Z', '2026-12-18T09:15:30.000000000Z', " +
                        "0, 0, 20, 0, 0, 17, 0, 1, 1, 0, 1, 1, 1, 0)",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, recipeSource) " +
                        "VALUES ('${id(10)}', '', '${id(1)}', 'Leeks', '', 2.0, 'each', 'produce', 0, 0, 0, " +
                        "'2026-12-18T09:15:30.000000000Z', 'Pie')",
                )
                for ((recipe, name, list) in listOf(Triple(30, "Pie", "'', '${id(1)}'"), Triple(31, "Inbox soup", "NULL, NULL"))) {
                    execSQL(
                        "INSERT INTO recipes (id, name, servings, ingredientsJSON, instructionsJSON, createdAt, updatedAt, " +
                            "listAccountScope, listId) VALUES ('${id(recipe)}', '$name', '4', '[\"2 leeks\"]', '[]', " +
                            "'2026-12-18T09:15:30.000000000Z', '2026-12-18T09:15:30.000000000Z', $list)",
                    )
                }
                close()
            }

            helper.runMigrationsAndValidate(11, listOf(ClearlistMigrations.MIGRATION_10_11)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val leeks = db.listItemDao().item(PERSONAL_SCOPE, id(10))!!.toDomain()
                assertEquals("Leeks 2.0 Pie", "${leeks.name} ${leeks.quantity} ${leeks.recipeSource}")
                assertNull(leeks.mealJson)
                assertNull(leeks.mealShoppingJson)
                val pie = db.recipeDao().recipe(id(30))!!
                assertEquals(id(1), pie.listId)
                assertEquals(listOf("2 leeks"), pie.toDomain().ingredients)
                assertNull(pie.documentJSON)
                assertNull(pie.sharedRevision)
                // The new columns hold what they are given.
                val planned = leeks.copy(mealJson = "{}", mealShoppingJson = "[]")
                db.listItemDao().upsert(planned.toEntity(id(1), PERSONAL_SCOPE))
                assertEquals(planned, db.listItemDao().item(PERSONAL_SCOPE, id(10))!!.toDomain())
                val written = pie.copy(documentJSON = "{}", sharedRevision = 2)
                db.recipeDao().upsert(written)
                assertEquals(written, db.recipeDao().recipe(id(30)))
                // V1's rule.
                db.clearListDao().delete(PERSONAL_SCOPE, id(1))
                assertEquals(listOf("Inbox soup"), db.recipeDao().all().map { it.name })
            } finally {
                db.close()
            }
        }

    /**
     * ClearList V2 projects (iOS `ProjectStorageTests`): version 12 adds a project's type, budget and on-device links to
     * `lists`. A list that was there is no project; the new columns then hold one, read back whole.
     */
    @Test
    fun `a version 11 database migrates to version 12 with no project`() =
        runTest {
            helper.createDatabase(11).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute, ruleMembersAdd, ruleMembersTick, ruleTickApproval, " +
                        "ruleMembersClear, ruleMembersDeleteOwn, rulesFollowGroup, rulesRev) VALUES ('${id(1)}', '', 'Groceries', '🛒', " +
                        "'grocery', '#34C759', 0, 0, 0, 0, '2026-12-22T09:15:30.000000000Z', '2026-12-22T09:15:30.000000000Z', 0, 0, " +
                        "20, 0, 0, 17, 0, 1, 1, 0, 1, 1, 1, 0)",
                )
                close()
            }

            helper.runMigrationsAndValidate(12, listOf(ClearlistMigrations.MIGRATION_11_12)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val list = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain()
                assertEquals("Groceries", list.name)
                assertNull(list.projectType)
                assertNull(list.projectBudgetMinor)
                assertNull(list.projectBudgetCurrency)
                assertTrue(list.projectLinks.isEmpty())
                assertFalse(list.isProject)
                val project =
                    list.copy(
                        layout = ProjectLayout.PROJECT,
                        projectType = "dinner_party",
                        projectBudgetMinor = 500,
                        projectBudgetCurrency = "GBP",
                        projectLinks =
                            listOf(LocalProjectLink(role = ProjectRole.SHOPPING, kind = LocalProjectLink.Kind.LIST, target = id(2))),
                    )
                db.clearListDao().upsert(project.toEntity())
                assertEquals(project, db.clearListDao().list(PERSONAL_SCOPE, id(1))!!.toDomain())
            } finally {
                db.close()
            }
        }

    /**
     * ClearList V2 Phase 7 (docs/clearlist-v2/ARCHITECTURE.md A11): version 13 adds a trip's travellers and stay draft to
     * `lists`, and a booking's cancel-by date and last confirmation to `list_items`. Every row that was there reads as having
     * none.
     */
    @Test
    fun `a version 12 database migrates to version 13 with nothing in the trip hub`() =
        runTest {
            helper.createDatabase(12).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, recurrenceMinute, " +
                        "reminderEnabled, reminderHour, reminderMinute, ruleMembersAdd, ruleMembersTick, ruleTickApproval, " +
                        "ruleMembersClear, ruleMembersDeleteOwn, rulesFollowGroup, rulesRev, layout) VALUES ('${id(1)}', '', 'Lisbon', " +
                        "'🧳', 'event', '#34C759', 0, 0, 0, 0, '2026-12-18T09:15:30.000000000Z', '2026-12-18T09:15:30.000000000Z', " +
                        "0, 0, 20, 0, 0, 17, 0, 1, 1, 0, 1, 1, 1, 0, 'itinerary')",
                )
                execSQL(
                    "INSERT INTO list_items (id, accountScope, listId, name, emoji, quantity, unit, category, isChecked, isRecurring, " +
                        "sortOrder, createdAt, bookingRef) " +
                        "VALUES ('${id(10)}', '', '${id(1)}', 'Hotel', '', 1.0, 'each', 'other', 0, 0, 0, " +
                        "'2026-12-18T09:15:30.000000000Z', 'ABC123')",
                )
                close()
            }

            helper.runMigrationsAndValidate(13, listOf(ClearlistMigrations.MIGRATION_12_13)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val hotel = db.listItemDao().item(PERSONAL_SCOPE, id(10))!!.toDomain()
                assertEquals("Hotel ABC123", "${hotel.name} ${hotel.bookingRef}")
                assertNull(hotel.cancelByText)
                assertNull(hotel.bookingSaidJson)
                val trip = db.clearListDao().list(PERSONAL_SCOPE, id(1))!!
                assertEquals("Lisbon itinerary", "${trip.name} ${trip.layout}")
                assertEquals(
                    listOf(null, null, null, null),
                    trip.run { listOf(travellers, stayDraftJSON, projectBudgetMinor, projectBudgetCurrency) },
                )
                // The new columns hold what they are given.
                val booked = hotel.copy(cancelByText = "2027-03-01 Europe/Lisbon", bookingSaidJson = "{}")
                db.listItemDao().upsert(booked.toEntity(id(1), PERSONAL_SCOPE))
                assertEquals(booked, db.listItemDao().item(PERSONAL_SCOPE, id(10))!!.toDomain())
                val filled = trip.copy(travellers = 2, stayDraftJSON = "{}", projectBudgetMinor = 90_000, projectBudgetCurrency = "EUR")
                db.clearListDao().upsert(filled)
                assertEquals(filled, db.clearListDao().list(PERSONAL_SCOPE, id(1)))
            } finally {
                db.close()
            }
        }

    /** ClearList V2's recipe library: version 14 adds a favourite, tags and notes to `recipes`; every recipe keeps its values. */
    @Test
    fun `a version 13 database migrates to version 14 with its recipes as they were`() =
        runTest {
            helper.createDatabase(13).apply {
                execSQL(
                    "INSERT INTO recipes (id, name, ingredientsJSON, instructionsJSON, createdAt, updatedAt, sharedRevision) " +
                        "VALUES ('${id(20)}', 'Leek pie', '[\"2 leeks\"]', '[]', '2026-12-18T09:15:30.000000000Z', " +
                        "'2026-12-18T09:15:30.000000000Z', 3)",
                )
                close()
            }

            helper.runMigrationsAndValidate(14, listOf(ClearlistMigrations.MIGRATION_13_14)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val pie = db.recipeDao().recipe(id(20))!!
                assertEquals("Leek pie", pie.name)
                assertEquals(3, pie.sharedRevision)
                assertEquals(listOf(false, null, null), listOf(pie.isFavourite, pie.tagsJSON, pie.notes))
                val kept = pie.copy(isFavourite = true, tagsJSON = "[\"pie\"]", notes = "Good cold")
                db.recipeDao().upsert(kept)
                assertEquals(kept, db.recipeDao().recipe(id(20)))
            } finally {
                db.close()
            }
        }

    /** ClearList V2 A12: version 15 adds a list's purpose and an item's details; every row reads as having neither. */
    @Test
    fun `a version 14 database migrates to version 15 with no purpose and no details`() =
        runTest {
            helper.createDatabase(14).apply {
                execSQL(
                    "INSERT INTO recipes (id, name, ingredientsJSON, instructionsJSON, createdAt, updatedAt, sharedRevision) " +
                        "VALUES ('${id(20)}', 'Leek pie', '[]', '[]', '2026-12-18T09:15:30.000000000Z', " +
                        "'2026-12-18T09:15:30.000000000Z', 0)",
                )
                close()
            }

            helper.runMigrationsAndValidate(15, listOf(ClearlistMigrations.MIGRATION_14_15)).close()

            val db = ClearlistDatabase.open(context)
            try {
                assertEquals("Leek pie", db.recipeDao().recipe(id(20))!!.name)
                val list = ClearList(name = "Bathroom", purpose = "Ideas")
                val item = ListItem(name = "Tile", factsJson = "{\"v\":1}")
                db.clearListDao().upsert(list.toEntity())
                db.listItemDao().upsert(item.toEntity(list.id, PERSONAL_SCOPE))
                assertEquals(
                    "Ideas",
                    db
                        .clearListDao()
                        .list(PERSONAL_SCOPE, list.id)!!
                        .toDomain()
                        .purpose,
                )
                assertEquals(
                    "{\"v\":1}",
                    db
                        .listItemDao()
                        .item(PERSONAL_SCOPE, item.id)!!
                        .toDomain()
                        .factsJson,
                )
            } finally {
                db.close()
            }
        }

    /** D46: version 17 adds the person's own folder; every list reads as in none, and keeps its `group_id`. */
    @Test
    fun `a version 16 database migrates to version 17 with no list in a folder of its own`() =
        runTest {
            val list = ClearList(name = "Packing")
            helper.createDatabase(16).apply {
                execSQL(
                    "INSERT INTO lists (id, accountScope, name, emoji, listType, accentColorHex, isPinned, isArchived, isPermanent, " +
                        "isTemplate, ruleMembersAdd, ruleMembersTick, ruleTickApproval, ruleMembersClear, ruleMembersDeleteOwn, " +
                        "rulesFollowGroup, rulesRev, createdAt, updatedAt, isSharedRemotely, recurrenceFrequency, recurrenceHour, " +
                        "recurrenceMinute, reminderEnabled, reminderHour, reminderMinute, groupId) VALUES ('${list.id}', " +
                        "'$PERSONAL_SCOPE', 'Packing', '📝', 'general', '#007AFF', 0, 0, 0, 0, 1, 1, 0, 1, 1, 1, 0, " +
                        "'2026-12-18T09:15:30.000000000Z', '2026-12-18T09:15:30.000000000Z', 0, 0, 20, 0, 0, 17, 0, '${id(5)}')",
                )
                close()
            }

            helper.runMigrationsAndValidate(17, listOf(ClearlistMigrations.MIGRATION_16_17)).close()

            val db = ClearlistDatabase.open(context)
            try {
                val kept = db.clearListDao().list(PERSONAL_SCOPE, list.id)!!.toDomain()
                assertEquals(id(5), kept.groupId)
                assertNull(kept.folderId)
                db.clearListDao().upsert(kept.copy(folderId = id(6)).toEntity())
                assertEquals(
                    id(6),
                    db
                        .clearListDao()
                        .list(PERSONAL_SCOPE, list.id)!!
                        .toDomain()
                        .folderId,
                )
            } finally {
                db.close()
            }
        }
}
