package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The engine's outbound path and offline queues (SYNC_SPEC §2.9, §3, §5.2–5.4, §5.7–5.8, §8.3) against a fake server. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedListSyncEngineOutboundTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val list = ClearList(name = "Party", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
    private val milk = ListItem(name = "Milk", emoji = "🥛", sortOrder = 0)
    private val eggs = ListItem(name = "Eggs", emoji = "🥚", sortOrder = 1)

    private fun TestScope.auth(): AuthClient {
        val session = SupabaseSession("access", "refresh", 4_102_444_800, "USER-A")
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        return AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
    }

    private fun TestScope.engine(
        auth: AuthClient = auth(),
        alerts: ListAlerts? = null,
    ) = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope, alerts)

    /**
     * An engine after start-up. The server is unreachable while it starts, so
     * the start-up pull (tested in SharedListSyncEngineReconcileTest) leaves the
     * local copies alone and these tests see only the outbound path.
     */
    private suspend fun TestScope.configured(
        auth: AuthClient = auth(),
        alerts: ListAlerts? = null,
    ): SharedListSyncEngine {
        val wasOffline = backend.offline
        backend.offline = true
        val engine = engine(auth, alerts)
        engine.configure()
        runCurrent()
        backend.offline = wasOffline
        backend.calls.clear()
        return engine
    }

    /** A list and item the server already holds, as after a completed sync. */
    private suspend fun TestScope.syncedEngine(): SharedListSyncEngine {
        store.put(list, milk)
        val engine = configured()
        backend.calls.clear()
        return engine
    }

    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun `an added item is journalled before any request, then inserted with attribution`() =
        runTest {
            store.put(list)
            val engine = configured()
            store.put(list, milk)
            engine.itemAdded(milk, list)
            // Durable before the request starts.
            assertNotNull(prefs.getString("clearlist.coopQueue.user-a.itemJournal")?.takeIf { milk.id.toString() in it })
            assertEquals(listOf(milk.id.toString()), engine.pendingUpserts)
            assertTrue(backend.requests().isEmpty())
            runCurrent()
            val row = backend.upserted.single()
            assertEquals(JsonPrimitive("Sam"), row["added_by"])
            assertEquals(JsonPrimitive("user-a"), row["user_id"])
            assertEquals(JsonPrimitive(list.id.toString()), row["list_id"])
            assertEquals(JsonPrimitive("Milk"), row["name"])
            assertEquals("Sam", store.item(milk.id)?.addedBy)
            assertEquals(listOf(Logged(ActivityAction.ADDED, "Milk")), backend.activity)
            assertTrue(engine.pendingUpserts.isEmpty())
            assertTrue(engine.journal.entries.isEmpty())
            assertFalse(engine.hasUnsentItems(list.id))
        }

    @Test
    fun `later edits send only the changed columns, and a vanished row is inserted again`() =
        runTest {
            val engine = syncedEngine()
            val more = milk.copy(quantity = 3.0)
            store.put(list, more)
            engine.itemEdited(more, list)
            advanceTimeBy(401)
            assertEquals(listOf("patch"), backend.requests())
            assertEquals(json("""{"quantity":3.0}"""), backend.patches.single().second)

            backend.patchMatches = false
            val renamed = more.copy(name = "Oat milk")
            store.put(list, renamed)
            engine.itemEdited(renamed, list)
            advanceTimeBy(401)
            assertEquals(listOf("patch", "patch", "upsert"), backend.requests())
            assertEquals(JsonPrimitive("Oat milk"), backend.upserted.single()["name"])
            assertNull(backend.upserted.single()["deleted_at"])
        }

    @Test
    fun `edits within a 400 ms pause go as one request with the final values`() =
        runTest {
            val engine = syncedEngine()
            listOf(2.0, 3.0, 4.0).forEach { quantity ->
                val edited = milk.copy(quantity = quantity)
                store.put(list, edited)
                engine.itemEdited(edited, list)
                advanceTimeBy(100)
            }
            assertTrue(backend.requests().isEmpty())
            assertTrue(engine.hasUnsentItems(list.id))
            advanceTimeBy(301)
            assertEquals(json("""{"quantity":4.0}"""), backend.patches.single().second)
        }

    @Test
    fun `an edit made while the item's request is in flight follows it, relative to what was sent`() =
        runTest {
            store.put(list)
            val engine = configured()
            val gate = CompletableDeferred<Unit>()
            backend.upsertGate = gate
            store.put(list, milk)
            engine.itemAdded(milk, list)
            runCurrent()
            assertEquals(listOf("upsert-started"), backend.calls)
            val ticked = milk.copy(isChecked = true, checkedBy = "Sam")
            store.put(list, ticked)
            engine.itemToggled(ticked, list)
            runCurrent()
            assertEquals(listOf("upsert-started"), backend.calls)
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("upsert", "patch"), backend.requests())
            assertEquals(
                setOf("is_checked", "checked_by", "checked_at"),
                backend.patches
                    .single()
                    .second.keys,
            )
            assertTrue(engine.journal.entries.isEmpty())
        }

    @Test
    fun `offline work survives a restart and replays metadata, then deletes, then upserts`() =
        runTest {
            store.put(list, milk, eggs)
            val first = configured()
            backend.offline = true
            val renamed = list.copy(name = "Birthday")
            store.put(renamed)
            first.pushListMetadata(renamed)
            first.itemWillBeDeleted(eggs, renamed)
            store.items.remove(eggs.id)
            val more = milk.copy(quantity = 6.0)
            store.put(renamed, more)
            first.pushItem(more, renamed)
            runCurrent()
            assertTrue(backend.requests().isEmpty())

            backend.offline = false
            val second = configured()
            second.flushQueues()
            assertEquals(listOf("metadata", "delete", "patch"), backend.requests())
            assertEquals(json("""{"name":"Birthday"}"""), backend.metadataPatches.single().second)
            assertEquals(json("""{"quantity":6.0}"""), backend.patches.single().second)
            assertTrue(second.pendingDeletes.isEmpty() && second.pendingUpserts.isEmpty())
            assertTrue(second.metadataJournal.pending.isEmpty())
        }

    @Test
    fun `a restart puts unsent edits back on the local copies`() =
        runTest {
            store.put(list, milk)
            val first = configured()
            backend.offline = true
            val renamed = milk.copy(name = "Oat milk")
            store.put(list, renamed)
            first.pushItem(renamed, list)
            val added = ListItem(name = "Bread", sortOrder = 2)
            store.put(list, added)
            first.itemAdded(added, list)
            runCurrent()
            // The database write was lost: the old name is back and the new item is gone.
            store.put(list, milk)
            store.items.remove(added.id)

            configured()
            assertEquals("Oat milk", store.item(milk.id)?.name)
            assertEquals("Bread", store.item(added.id)?.name)
        }

    @Test
    fun `a delete waits for the item's insert to finish`() =
        runTest {
            store.put(list)
            val engine = configured()
            val gate = CompletableDeferred<Unit>()
            backend.upsertGate = gate
            store.put(list, milk)
            engine.itemAdded(milk, list)
            runCurrent()
            engine.itemWillBeDeleted(milk, list)
            store.items.remove(milk.id)
            runCurrent()
            assertEquals(listOf("upsert-started"), backend.calls)
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("upsert", "delete"), backend.requests())
            assertTrue(engine.pendingDeletes.isEmpty())
        }

    @Test
    fun `a delete that changed nothing is done without a live row, and kept with one`() =
        runTest {
            store.put(list, milk, eggs)
            val engine = configured()
            backend.deleteMatches = false
            backend.itemIsLive = null
            engine.itemWillBeDeleted(milk, list)
            runCurrent()
            assertEquals(listOf("delete", "isLive"), backend.requests())
            assertTrue(engine.pendingDeletes.isEmpty())

            backend.calls.clear()
            backend.itemIsLive = true
            // Still an editor as far as the server says, so only the tombstone's fate is in question.
            backend.members = listOf(ListShareMember("row-me", list.id.toString(), "user-a", "editor"))
            engine.itemWillBeDeleted(eggs, list)
            runCurrent()
            // A live row we couldn't change: we may have lost edit rights, so check our role and keep the tombstone.
            assertEquals(listOf("delete", "isLive", "members"), backend.requests())
            assertEquals(listOf(eggs.id.toString()), engine.pendingDeletes.map { it.itemID })
        }

    @Test
    fun `deleting an item drops its unsent edit, so only the tombstone is replayed`() =
        runTest {
            store.put(list, milk)
            val first = configured()
            backend.offline = true
            val more = milk.copy(quantity = 9.0)
            store.put(list, more)
            first.pushItem(more, list)
            first.itemWillBeDeleted(more, list)
            store.items.remove(milk.id)
            runCurrent()
            assertFalse(first.hasUnsentItems(list.id))
            backend.offline = false
            configured().flushQueues()
            assertEquals(listOf("delete"), backend.requests())
        }

    @Test
    fun `a viewer's deletes and edits are never sent`() =
        runTest {
            val viewing = list.copy(shareRole = ShareRole.VIEWER)
            store.put(viewing, milk)
            prefs.putString("clearlist.sharedSync.user-a.${viewing.id}", "2026-10-27T12:00:00Z")
            val engine = configured()
            engine.itemWillBeDeleted(milk, viewing)
            // The next pull is a full one, which restores the item.
            assertNull(prefs.getString("clearlist.sharedSync.user-a.${viewing.id}"))
            engine.itemEdited(milk.copy(name = "Changed"), viewing)
            engine.listEdited(viewing.copy(name = "Changed"))
            engine.pushListMetadata(viewing.copy(name = "Changed"))
            advanceTimeBy(1_000)
            assertTrue(backend.requests().isEmpty())
            assertTrue(engine.pendingDeletes.isEmpty() && engine.pendingUpserts.isEmpty())
        }

    @Test
    fun `an edit queued before a demotion to viewer is dropped on the next flush`() =
        runTest {
            store.put(list, milk)
            val engine = configured()
            backend.offline = true
            val more = milk.copy(quantity = 2.0)
            store.put(list, more)
            engine.pushItem(more, list)
            runCurrent()
            store.put(list.copy(shareRole = ShareRole.VIEWER))
            backend.offline = false
            engine.flushQueues()
            assertTrue(backend.requests().isEmpty())
            assertTrue(engine.pendingUpserts.isEmpty() && engine.journal.entries.isEmpty())
        }

    @Test
    fun `the feed says checked, unchecked, claimed, assigned and unassigned, but not bulk hand-outs`() =
        runTest {
            val engine = syncedEngine()
            val ticked = milk.copy(isChecked = true)
            engine.itemToggled(ticked, list)
            engine.itemToggled(ticked.copy(isChecked = false), list)
            engine.itemAssigned(milk.copy(assignedTo = "Sam", assignedToUserId = "USER-A"), list)
            engine.itemAssigned(milk.copy(assignedTo = "Jo", assignedToUserId = "user-b"), list)
            engine.itemAssigned(milk.copy(assignedTo = "Grandma"), list)
            engine.itemAssigned(milk.copy(), list)
            engine.itemsAssigned(listOf(milk.copy(assignedTo = "Jo", assignedToUserId = "user-b")), list)
            runCurrent()
            assertEquals(
                listOf(
                    Logged(ActivityAction.CHECKED, "Milk"),
                    Logged(ActivityAction.UNCHECKED, "Milk"),
                    Logged(ActivityAction.CLAIMED, "Milk"),
                    Logged(ActivityAction.ASSIGNED, "Milk", "Jo"),
                    Logged(ActivityAction.ASSIGNED, "Milk", "Grandma"),
                    Logged(ActivityAction.UNASSIGNED, "Milk"),
                ),
                backend.activity,
            )
        }

    /**
     * Crossing out (docs/plans/designs/M2-cross-out.md §2.3, §9.2): a hot-path push of the pair alone, whole-second UTC Z,
     * with no feed entry (decision D8), as `ListRepository.toggleCrossedOut` sends it.
     */
    @Test
    fun `crossing out a shared item sends one PATCH with both columns and no feed entry`() =
        runTest {
            val engine = syncedEngine()
            val crossed = milk.withCrossedOut(true, "Sam", Instant.parse("2026-11-07T09:00:00.700Z"))
            store.put(list, crossed)
            engine.pushItem(crossed, list)
            runCurrent()
            assertEquals(listOf("patch"), backend.requests())
            assertEquals(json("""{"crossed_out_at":"2026-11-07T09:00:00Z","crossed_out_by":"Sam"}"""), backend.patches.single().second)
            assertTrue(backend.activity.isEmpty())
            assertTrue(engine.journal.entries.isEmpty())
        }

    @Test
    fun `restoring sends both as null`() =
        runTest {
            val engine = syncedEngine()
            val crossed = milk.withCrossedOut(true, "Sam", Instant.parse("2026-11-07T09:00:00Z"))
            store.put(list, crossed)
            engine.pushItem(crossed, list)
            runCurrent()
            val restored = crossed.withCrossOutCleared()
            store.put(list, restored)
            engine.pushItem(restored, list)
            runCurrent()
            assertEquals(listOf("patch", "patch"), backend.requests())
            assertEquals(json("""{"crossed_out_at":null,"crossed_out_by":null}"""), backend.patches[1].second)
            // Ticking a crossed-out item sends both groups in one PATCH (design §2.4 rule 1).
            store.put(list, crossed)
            engine.pushItem(crossed, list)
            runCurrent()
            val ticked = crossed.withChecked(true, "Sam", Instant.parse("2026-11-07T09:05:00Z"))
            store.put(list, ticked)
            engine.itemToggled(ticked, list)
            runCurrent()
            assertEquals(
                json(
                    """{"is_checked":true,"checked_by":"Sam","checked_at":"2026-11-07T09:05:00Z",""" +
                        """"crossed_out_at":null,"crossed_out_by":null}""",
                ),
                backend.patches.last().second,
            )
            assertEquals(listOf(Logged(ActivityAction.CHECKED, "Milk")), backend.activity)
        }

    /** The "list is done" alert counts a crossed-out item as nothing left to get (iOS `list.allCollected`, design §2.3). */
    @Test
    fun `ticking the last open item next to a crossed-out one reports the list as done`() =
        runTest {
            val notified = mutableListOf<ListAlertKind>()
            val host =
                object : ListAlertsHost {
                    override val isAuthenticated = true
                    override val accountScope = "user-a"

                    override suspend fun notifyList(
                        listId: UUID,
                        kind: ListAlertKind,
                        itemIds: List<UUID>,
                    ): NotifyReply {
                        notified += kind
                        return NotifyReply(200, "{}")
                    }

                    override suspend fun registerPushDevice(
                        token: String,
                        environment: String,
                        platform: PushPlatform,
                    ) = Unit

                    override suspend fun unregisterPushDevice(token: String) = Unit

                    override fun hasUnsentItems(listId: UUID) = false
                }
            val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
            val crossedEggs = eggs.withCrossedOut(true, "Sam", Instant.parse("2026-11-07T09:00:00Z"))
            store.put(list, milk, crossedEggs)
            val engine = configured(alerts = alerts)
            val ticked = milk.withChecked(true, "Sam", Instant.parse("2026-11-07T09:05:00Z"))
            store.put(list, ticked, crossedEggs)
            engine.itemToggled(ticked, list)
            runCurrent()
            assertEquals(setOf(list.id), alerts.waiting.collected)
            // A finished list goes after the short pause, not the 90 s one (ListAlerts.FINISHED_PAUSE).
            advanceTimeBy(ListAlerts.FINISHED_PAUSE.inWholeMilliseconds + 1)
            runCurrent()
            assertEquals(listOf(ListAlertKind.COLLECTED), notified)
        }

    @Test
    fun `ticks, hand-offs and notes on someone else's item are reported to the alert batcher`() =
        runTest {
            val host =
                object : ListAlertsHost {
                    override val isAuthenticated = true
                    override val accountScope = "user-a"

                    override suspend fun notifyList(
                        listId: UUID,
                        kind: ListAlertKind,
                        itemIds: List<UUID>,
                    ) = NotifyReply(200, "{}")

                    override suspend fun registerPushDevice(
                        token: String,
                        environment: String,
                        platform: PushPlatform,
                    ) = Unit

                    override suspend fun unregisterPushDevice(token: String) = Unit

                    override fun hasUnsentItems(listId: UUID) = true
                }
            val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
            store.put(list, milk)
            val engine = configured(alerts = alerts)
            val given = milk.copy(assignedTo = "Jo", assignedToUserId = "user-b")
            store.put(list, given)
            engine.itemAssigned(given, list)
            runCurrent()
            val noted = given.copy(notes = "the oat one")
            store.put(list, noted)
            engine.pushItem(noted, list)
            runCurrent()
            val ticked = noted.copy(isChecked = true)
            store.put(list, ticked)
            engine.itemToggled(ticked, list)
            runCurrent()
            assertEquals(setOf(list.id), alerts.waiting.collected)
            assertEquals(mapOf(list.id to setOf(milk.id)), alerts.waiting.given)
            assertEquals(mapOf(list.id to setOf(milk.id)), alerts.waiting.noted)
        }

    @Test
    fun `my own claims and blank notes don't alert anyone`() =
        runTest {
            val host =
                object : ListAlertsHost {
                    override val isAuthenticated = true
                    override val accountScope = "user-a"

                    override suspend fun notifyList(
                        listId: UUID,
                        kind: ListAlertKind,
                        itemIds: List<UUID>,
                    ) = NotifyReply(200, "{}")

                    override suspend fun registerPushDevice(
                        token: String,
                        environment: String,
                        platform: PushPlatform,
                    ) = Unit

                    override suspend fun unregisterPushDevice(token: String) = Unit

                    override fun hasUnsentItems(listId: UUID) = true
                }
            val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
            store.put(list, milk)
            val engine = configured(alerts = alerts)
            val mine = milk.copy(assignedTo = "Sam", assignedToUserId = "USER-A", notes = "  ")
            store.put(list, mine)
            engine.itemAssigned(mine, list)
            runCurrent()
            assertTrue(alerts.waiting.isEmpty)
        }

    @Test
    fun `list edits send only the changed fields and keep a failed one for later`() =
        runTest {
            val engine = syncedEngine()
            backend.offline = true
            val budgeted = list.copy(budget = 40.0)
            store.put(budgeted)
            engine.listEdited(budgeted)
            advanceTimeBy(401)
            assertEquals(1, engine.metadataJournal.pending.size)
            backend.offline = false
            engine.flushQueues()
            assertEquals(json("""{"budget":40.0}"""), backend.metadataPatches.single().second)
            assertTrue(engine.metadataJournal.pending.isEmpty())
        }

    @Test
    fun `after an account change, queued work sends nothing`() =
        runTest {
            store.put(list)
            val auth = auth()
            val engine = configured(auth)
            store.put(list, milk)
            engine.itemAdded(milk, list)
            auth.signOut()
            runCurrent()
            assertTrue(backend.requests().isEmpty())
            assertTrue(backend.activity.isEmpty())
            // The edit stays saved under the old account for when it signs back in.
            assertNotNull(prefs.getString("clearlist.coopQueue.user-a.itemJournal")?.takeIf { milk.id.toString() in it })
        }

    @Test
    fun `a synced item with no baseline sends only real edits, and the next pull is a full one`() =
        runTest {
            prefs.putString("clearlist.sharedSync.user-a.${list.id}", "2026-10-27T12:00:00Z")
            val engine = syncedEngine()
            assertNull(prefs.getString("clearlist.sharedSync.user-a.${list.id}"))
            val edited = milk.copy(notes = "semi-skimmed")
            store.put(list, edited)
            engine.itemEdited(edited, list)
            advanceTimeBy(401)
            assertEquals(json("""{"notes":"semi-skimmed"}"""), backend.patches.single().second)
        }

    @Test
    fun `personal lists and other accounts' copies are never synced`() =
        runTest {
            val personal = ClearList(name = "Mine")
            val theirs = list.copy(id = UUID.randomUUID(), sharedAccountScope = "user-b")
            store.put(personal, milk)
            store.put(theirs, eggs)
            val engine = configured()
            engine.itemAdded(milk, personal)
            engine.itemAdded(eggs, theirs)
            engine.itemWillBeDeleted(eggs, theirs)
            engine.pushItem(milk, personal)
            engine.pushItem(eggs, theirs)
            runCurrent()
            assertTrue(backend.requests().isEmpty() && backend.activity.isEmpty())
            assertTrue(engine.pendingUpserts.isEmpty() && engine.pendingDeletes.isEmpty())
        }
}
