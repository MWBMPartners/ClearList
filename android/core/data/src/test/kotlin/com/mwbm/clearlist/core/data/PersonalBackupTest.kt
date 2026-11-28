package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS PersonalBackupTests (Cycle2SyncTests :123-190), plus which lists are backed up and how fingerprints behave. */
class PersonalBackupTest {
    /** Counts requests; [failure] decides what each list request does. */
    private class Server {
        var listRequests = 0
        var itemRequests = 0
        var failure: (List<JsonObject>) -> Exception? = { null }
        val total get() = listRequests + itemRequests

        val uploader =
            PersonalBackup.Uploader(
                lists = { rows ->
                    listRequests += 1
                    failure(rows)?.let { throw it }
                },
                items = { itemRequests += 1 },
            )
    }

    private fun snapshots(
        count: Int,
        itemsEach: Int = 5,
    ): List<PersonalBackup.Snapshot> =
        (0 until count).map { index ->
            val list = ClearList(name = "List $index")
            PersonalBackup.Snapshot.of(list, (0 until itemsEach).map { ListItem(name = "Item $it") }, "user-1")
        }

    @Test
    fun `unchanged lists cost no requests online or offline`() =
        runTest {
            val lists = snapshots(20)
            val server = Server()
            val uploaded = mutableMapOf<String, String>()
            PersonalBackup.upload(lists, uploaded, server.uploader)
            assertEquals(2, server.total) // first run: one bulk request per table
            assertEquals(20, uploaded.size)

            server.listRequests = 0
            server.itemRequests = 0
            PersonalBackup.upload(lists, uploaded, server.uploader)
            server.failure = { IOException("offline") }
            PersonalBackup.upload(lists, uploaded, server.uploader)
            assertEquals(0, server.total) // unchanged: nothing sent, online or offline
        }

    @Test
    fun `offline stops after one request and records nothing`() =
        runTest {
            val lists = snapshots(20)
            val server = Server()
            server.failure = { IOException("offline") }
            val uploaded = mutableMapOf<String, String>()
            PersonalBackup.upload(lists, uploaded, server.uploader)
            assertEquals(1, server.total) // no per-list fallback on a connectivity error
            assertTrue(uploaded.isEmpty())

            server.failure = { SupabaseError.Http(503, "busy") }
            PersonalBackup.upload(lists, uploaded, server.uploader)
            assertEquals(2, server.total)
            assertTrue(uploaded.isEmpty())
        }

    @Test
    fun `a rejected batch falls back to one bulk upsert per list`() =
        runTest {
            val lists = snapshots(20)
            val bad = lists[7].listId
            val server = Server()
            server.failure = { rows -> if (rows.any { it["id"] == JsonPrimitive(bad) }) SupabaseError.Http(400, "bad row") else null }
            val uploaded = mutableMapOf<String, String>()
            PersonalBackup.upload(lists, uploaded, server.uploader)
            // 1 rejected batch, then 20 list upserts + 19 item upserts (the bad list stops at its list row).
            assertEquals(21, server.listRequests)
            assertEquals(19, server.itemRequests)
            assertEquals(19, uploaded.size)
            assertNull(uploaded[bad]) // retried next foreground
        }

    /**
     * Seams review S3: a shape the tree guard refuses (`23514 clearlist_tree:`; here `has_bills`, a stale copy that would move a
     * stop with bills out of its shared trip) doesn't keep the list from backing up: it goes again without its four structure
     * columns, which the server keeps, then its items, and it's recorded under its fingerprint, so the refused shape isn't sent
     * again at the next foreground. Any other rejection still waits for the next one.
     */
    @Test
    fun `a backup that can't move a stop backs up the rest`() =
        runTest {
            val trip = ClearList(name = "Italy", layout = TripLayout.ITINERARY)
            val stop =
                ClearList(name = "Rome", layout = TripLayout.ITINERARY, parentListId = trip.id, rootListId = trip.id, sortOrderInParent = 0)
            val lists =
                listOf(
                    PersonalBackup.Snapshot.of(trip, emptyList(), "user-1"),
                    PersonalBackup.Snapshot.of(stop, listOf(ListItem(name = "Colosseum")), "user-1"),
                )
            val refusal =
                SupabaseError.http(
                    400,
                    """{"code":"23514","message":"clearlist_tree: a list with bills can't change trips","hint":"has_bills"}""",
                )
            val sent = mutableListOf<List<JsonObject>>()
            var itemRequests = 0
            val uploader =
                PersonalBackup.Uploader(
                    lists = { rows ->
                        sent += rows
                        if (rows.any { it["id"] == JsonPrimitive(stop.id.toString()) && "parent_list_id" in it }) throw refusal
                    },
                    items = { itemRequests += 1 },
                )
            val uploaded = mutableMapOf<String, String>()
            PersonalBackup.upload(lists, uploaded, uploader)

            // The bulk, then the trip on its own, the stop on its own (refused), and the stop without its shape.
            assertEquals(4, sent.size)
            val shapeless = sent.last().single()
            assertEquals(JsonPrimitive("Rome"), shapeless["name"])
            assertTrue(SyncedListMetadata.STRUCTURE_COLUMN_NAMES.none { it in shapeless })
            assertEquals(JsonPrimitive("itinerary"), sent[1].single()["layout"], "The trip's own shape still goes")
            assertEquals(1, itemRequests, "The stop's items still back up")
            assertEquals(lists.associate { it.listId to it.fingerprint }, uploaded)

            sent.clear()
            itemRequests = 0
            PersonalBackup.upload(lists, uploaded, uploader)
            assertTrue(sent.isEmpty() && itemRequests == 0, "Recorded: not sent (and refused) again at every foreground")
            // Only once it changes.
            val renamed =
                PersonalBackup.Snapshot.of(
                    stop.copy(name = "Roma"),
                    listOf(ListItem(name = "Colosseum")),
                    "user-1",
                    uploaded[stop.id.toString()],
                )
            PersonalBackup.upload(listOf(lists[0], renamed), uploaded, uploader)
            assertEquals(JsonPrimitive("Roma"), sent.last().single()["name"])
        }

    @Test
    fun `only changed lists are sent and deleted ones leave the ledger`() =
        runTest {
            val lists = snapshots(3, itemsEach = 1)
            val server = Server()
            val uploaded = mutableMapOf<String, String>()
            PersonalBackup.upload(lists, uploaded, server.uploader)
            uploaded[lists[1].listId] = "stale" // list 1 changed since its backup
            uploaded["gone"] = "deleted-locally"
            val sent = mutableListOf<JsonObject>()
            var listRequests = 0
            val recording =
                PersonalBackup.Uploader(
                    lists = {
                        sent += it
                        listRequests += 1
                    },
                    items = {},
                )
            PersonalBackup.upload(lists, uploaded, recording)
            assertEquals(1, listRequests)
            assertEquals(listOf(JsonPrimitive(lists[1].listId)), sent.map { it["id"] })
            assertEquals(lists.map { it.listId }.toSet(), uploaded.keys)
        }

    @Test
    fun `sign-in rejections and server faults never fall back list by list`() =
        runTest {
            val server = Server()
            server.failure = { SupabaseError.Http(401, "JWT expired") }
            PersonalBackup.upload(snapshots(5), mutableMapOf(), server.uploader)
            assertEquals(1, server.total)
        }

    @Test
    fun `items go in chunks of 400 after their lists`() =
        runTest {
            val order = mutableListOf<String>()
            val uploader =
                PersonalBackup.Uploader(
                    lists = { order += "lists:${it.size}" },
                    items = { order += "items:${it.size}" },
                )
            PersonalBackup.upload(snapshots(3, itemsEach = 300), mutableMapOf(), uploader)
            assertEquals(listOf("lists:3", "items:400", "items:400", "items:100"), order)
        }

    /**
     * The whole fingerprint pipeline on fixed rows: JSON (numbers by `Double.toString`), UTF-8, SHA-256 and Base64.
     * `:compat:device` runs this on ART, whose number printing, digest and encoder must agree with the JDK's. A
     * deliberate change to the rows changes the value (M4: a sole-writer list row gained `event_end_at` and the six `place_*`;
     * M5: a sole-writer item row gained the fourteen plan columns, as nulls; M9e: the four `link_price_*` columns, as nulls).
     */
    @Test
    fun `a fingerprint is the same on every platform`() {
        val at = Instant.parse("2026-10-28T09:30:00Z")
        val list =
            ClearList(
                id = UUID.fromString("6F9619FF-8B86-D011-B42D-00C04FC964FF"),
                name = "Crème brûlée 👨‍👩‍👧",
                createdAt = at,
                updatedAt = at,
            )
        val item =
            ListItem(
                id = UUID.fromString("00000000-0000-4000-8000-000000000001"),
                name = "Jalapeño",
                emoji = "🌶️",
                quantity = 1.5,
                estimatedPrice = 2.675,
                createdAt = at,
            )
        assertEquals("wGGIRzssXIkzRgZ4I7zRt83lVRfZanQ5whh2UsrOWYc=", PersonalBackup.Snapshot.of(list, listOf(item), "user-1").fingerprint)
    }

    /**
     * The backup's counterpart of iOS `ItemLinkTests.aBaselineSavedOnAPulledItemIsPushed` (M9e §3.1, the echo hash at
     * ServicesSharedListSyncEngine.swift:2596): a starting price saved on a personal list's item changes the list's
     * fingerprint, so the next backup sends it, and a rename keeps it.
     */
    @Test
    fun `a baseline saved on a personal list changes its fingerprint`() {
        val list = ClearList(name = "Wedding gifts")
        val link = "https://www.johnlewis.com/le-creuset-casserole/p123"
        val casserole = ListItem(name = "Casserole", link = link)
        val baseline = LinkPriceBaseline(23_900, "GBP", Instant.parse("2026-10-03T09:41:00Z"), "427696a74965f92b")

        fun fingerprint(item: ListItem) = PersonalBackup.Snapshot.of(list, listOf(item), "user-1").fingerprint
        val priced = casserole.copy(linkPrice = baseline)
        assertNotEquals(fingerprint(casserole), fingerprint(priced))
        assertNotEquals(fingerprint(priced), fingerprint(priced.copy(linkPrice = baseline.copy(amountMinor = 19_900))))
        assertEquals(fingerprint(priced), fingerprint(priced.copy(linkPrice = baseline.copy(at = baseline.at.plusMillis(400)))))
        val row =
            PersonalBackup.Snapshot
                .of(list, listOf(priced), "user-1")
                .items
                .single()
        assertEquals(JsonPrimitive("427696a74965f92b"), row["link_price_key"])
    }

    /**
     * iOS `CrossOutSyncTests.bulkItemRowsWithCrossOutGoInTheirOwnColumnGroup` (CrossOutTests.swift:395-401), the backup's
     * part: a personal list's rows are the owner's alone, so every row sends every optional column (null when unset) and
     * the snapshot is one column group; a cross-out is unsigned, and a restore sends the nulls (`SoleWriterRowsTest`).
     */
    @Test
    fun `a personal backup's rows send every optional column in one column group`() {
        val at = Instant.parse("2026-11-07T09:00:00Z")
        val list = ClearList(name = "Party")
        val items =
            listOf(
                ListItem(name = "Cups"),
                ListItem(name = "Cake").toggledCrossedOut(list, "Sam", at),
                ListItem(name = "Dip", dueDate = at),
                ListItem(name = "Plates"),
                ListItem(name = "Candles").withCrossedOut(true, null, at),
            )
        val snapshot = PersonalBackup.Snapshot.of(list, items, "user-1")
        val groups = SupabaseRows.columnGroups(snapshot.items)
        assertEquals(1, groups.size)
        assertEquals(5, groups.single().size)
        val crossed = snapshot.items.filter { it["crossed_out_at"] is JsonPrimitive && it["crossed_out_at"] != JsonNull }
        assertEquals(2, crossed.size)
        assertTrue(crossed.all { it["crossed_out_at"] == JsonPrimitive("2026-11-07T09:00:00Z") && it["crossed_out_by"] == JsonNull })
        assertEquals(3, snapshot.items.count { it["crossed_out_at"] == JsonNull && it["crossed_out_by"] == JsonNull })
        val restored = PersonalBackup.Snapshot.of(list, items.map { it.withCrossOutCleared() }, "user-1")
        assertNotEquals(snapshot.fingerprint, restored.fingerprint)
        assertTrue(restored.items.all { it["crossed_out_at"] == JsonNull && it["crossed_out_by"] == JsonNull })
    }

    @Test
    fun `a fingerprint ignores item order and changes with any field`() {
        val list = ClearList(name = "Groceries")
        val milk = ListItem(name = "Milk")
        val eggs = ListItem(name = "Eggs")
        val a = PersonalBackup.Snapshot.of(list, listOf(milk, eggs), "user-1")
        val b = PersonalBackup.Snapshot.of(list, listOf(eggs, milk), "user-1")
        assertEquals(a.fingerprint, b.fingerprint)
        assertNotEquals(a.fingerprint, PersonalBackup.Snapshot.of(list, listOf(milk, eggs.copy(quantity = 2.0)), "user-1").fingerprint)
        assertNotEquals(a.fingerprint, PersonalBackup.Snapshot.of(list.copy(isPinned = true), listOf(milk, eggs), "user-1").fingerprint)
        // The rows are the sharing rows: pin and archive included, since nobody else owns the list.
        assertNotNull(a.list["is_pinned"])
        assertEquals(
            1000,
            PersonalBackup.Snapshot.of(list.copy(name = "x".repeat(2000)), emptyList(), "user-1").list["name"]!!.let {
                (it as JsonPrimitive).content.length
            },
        )
    }

    @Test
    fun `only this account's active personal lists are backed up, and the ledger is per account`() =
        runTest {
            val store = InMemoryStore()
            val mine = ClearList(name = "Mine", backupAccountScope = "user-a")
            store.put(mine, ListItem(name = "Milk"))
            store.put(ClearList(name = "Unadopted"))
            store.put(ClearList(name = "Archived", backupAccountScope = "user-a", isArchived = true))
            store.put(ClearList(name = "Template", backupAccountScope = "user-a", isTemplate = true))
            store.put(ClearList(name = "Someone else's", backupAccountScope = "user-b"))
            store.put(ClearList(name = "Shared", isSharedRemotely = true, sharedAccountScope = "user-a", backupAccountScope = "user-a"))
            val prefs = InMemoryPreferenceStore()
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> throw IllegalStateException("no network") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val listsSent = mutableListOf<JsonObject>()
            val itemsSent = mutableListOf<JsonObject>()
            PersonalBackup.syncAll(auth, store, prefs, PersonalBackup.Uploader({ listsSent += it }, { itemsSent += it }))
            assertEquals(listOf(JsonPrimitive(mine.id.toString())), listsSent.map { it["id"] })
            assertEquals(JsonPrimitive("user-a"), listsSent.single()["user_id"])
            assertEquals(1, itemsSent.size)
            assertNotNull(prefs.getString("clearlist.backup.user-a.fingerprints"))
            // A second run has nothing to send.
            listsSent.clear()
            PersonalBackup.syncAll(auth, store, prefs, PersonalBackup.Uploader({ listsSent += it }, {}))
            assertTrue(listsSent.isEmpty())
        }

    /** iOS `Snapshot.init` cuts the list and its items before taking their rows (ServicesSupabaseService.swift:30-32). */
    @Test
    fun `a backup cuts the lists and items it takes where they're stored, and nothing else`() =
        runTest {
            val store = InMemoryStore()
            val long = "n".repeat(998) + "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67" + "s"
            val mine = ClearList(name = long, backupAccountScope = "user-a", budget = 1e12)
            val milk = ListItem(name = long, quantity = Double.NaN, estimatedPrice = -1.0)
            store.put(mine, milk)
            val theirs = ClearList(name = long, backupAccountScope = "user-b")
            store.put(theirs, ListItem(name = long))
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> throw IllegalStateException("no network") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val listsSent = mutableListOf<JsonObject>()
            val itemsSent = mutableListOf<JsonObject>()
            PersonalBackup.syncAll(
                auth,
                store,
                InMemoryPreferenceStore(),
                PersonalBackup.Uploader({ listsSent += it }, { itemsSent += it }),
            )

            val storedList = store.lists.getValue(mine.id)
            val storedItem = store.item(milk.id)!!
            assertEquals(mine.copy(name = "n".repeat(998), budget = 99_999_999.99), storedList)
            assertEquals(milk.copy(name = "n".repeat(998), quantity = 1.0, estimatedPrice = 0.0), storedItem)
            // A backup row is a sole-writer row whose tree structure goes only once set (M5 §4.10, ServicesSupabaseService.swift:37-40).
            assertEquals(listOf(SupabaseRows.list(storedList, "user-a", soleWriter = true, backup = true)), listsSent)
            assertEquals(listOf(SupabaseRows.item(storedItem, mine.id, "user-a", soleWriter = true)), itemsSent)
            // Another account's list isn't taken, so it isn't cut either.
            assertEquals(long, store.lists.getValue(theirs.id).name)
        }

    /** Account A signed in; signing in again moves to account B (`user-b`). */
    private fun TestScope.switchingAuth(): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { request, _ ->
                if ("/auth/v1/token" in request.url.toString()) {
                    HttpResponse(200, """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"USER-B"}}""")
                } else {
                    HttpResponse(201, "")
                }
            },
            InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
            backgroundScope,
        )

    /** iOS `syncAll` works for its `AccountOperation`'s account and returns when that isn't current (ServicesSupabaseService.swift:101-104). */
    @Test
    fun `a backup started for an account that has since changed sends nothing and keeps no ledger`() =
        runTest {
            val store = InMemoryStore()
            store.put(ClearList(name = "A's", backupAccountScope = "user-a"), ListItem(name = "Milk"))
            val theirs = ClearList(name = "B's", backupAccountScope = "user-b")
            store.put(theirs, ListItem(name = "Eggs"))
            val prefs = InMemoryPreferenceStore()
            val auth = switchingAuth()
            val leaseA = auth.accountLease
            auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")
            assertEquals("user-b", auth.accountScope)

            val sent = mutableListOf<JsonObject>()
            val uploader = PersonalBackup.Uploader({ sent += it }, { sent += it })
            withContext(AccountOperation(leaseA)) { PersonalBackup.syncAll(auth, store, prefs, uploader) }
            assertTrue(sent.isEmpty())
            assertNull(prefs.getString(PersonalBackup.ledgerKey("user-a")))
            assertNull(prefs.getString(PersonalBackup.ledgerKey("user-b")))

            // Started for B, it backs up B's list.
            withContext(AccountOperation(auth.accountLease)) { PersonalBackup.syncAll(auth, store, prefs, uploader) }
            assertEquals(JsonPrimitive(theirs.id.toString()), sent.first()["id"])
            assertNotNull(prefs.getString(PersonalBackup.ledgerKey("user-b")))
        }

    @Test
    fun `a backup the account changes under keeps no ledger for either account`() =
        runTest {
            val store = InMemoryStore()
            store.put(ClearList(name = "A's", backupAccountScope = "user-a"), ListItem(name = "Milk"))
            val prefs = InMemoryPreferenceStore()
            val auth = switchingAuth()
            // The account changes while the list rows are on their way (the fake server doesn't refuse the rest).
            val uploader =
                PersonalBackup.Uploader(
                    { auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce") },
                    {},
                )
            PersonalBackup.syncAll(auth, store, prefs, uploader)
            assertEquals("user-b", auth.accountScope)
            assertNull(prefs.getString(PersonalBackup.ledgerKey("user-a")))
            assertNull(prefs.getString(PersonalBackup.ledgerKey("user-b")))
        }
}
