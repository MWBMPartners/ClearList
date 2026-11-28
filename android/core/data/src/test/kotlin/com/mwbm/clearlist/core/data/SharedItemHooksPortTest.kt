package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Ports of iOS `SharedItemHookTests` (ListAssignmentsTests.swift, IOS-T21): what the item hooks send on a shared list. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedItemHooksPortTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val list = ClearList(name = "Party", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
    private val cake = ListItem(name = "Cake", emoji = "🎂", sortOrder = 0)

    private fun TestScope.auth(): AuthClient {
        val session = SupabaseSession("access", "refresh", 4_102_444_800, "USER-A")
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        return AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
    }

    /** A shared list this account edits, with one item the server holds (so it has the server's baseline). */
    private suspend fun TestScope.pulled(): SharedListSyncEngine {
        store.put(list, cake)
        backend.offline = true
        val engine = SharedListSyncEngine(auth(), backend, store, prefs, backgroundScope)
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        return engine
    }

    private fun json(text: String) = Json.parseToJsonElement(text)

    /**
     * Giving an item to someone sends the assignee's account and name together and nothing else (one PATCH), and one feed
     * entry: "assigned" to that person, "claimed" when it's this account, "unassigned" when it's nobody.
     */
    @Test
    fun assignSendsAssigneePairOnly() =
        runTest {
            val engine = pulled()
            val olive = cake.copy(assignedTo = "Olive", assignedToUserId = "OLIVE-ID")
            store.put(list, olive)
            engine.itemAssigned(olive, list)
            runCurrent()
            assertEquals(listOf(json("""{"assignee_id":"olive-id","assignee_name":"Olive"}""")), backend.patches.map { it.second })
            assertEquals(listOf(Logged(ActivityAction.ASSIGNED, "Cake", "Olive")), backend.activity)

            backend.patches.clear()
            backend.activity.clear()
            val mine = cake.copy(assignedTo = "Me", assignedToUserId = "USER-A")
            store.put(list, mine)
            engine.itemAssigned(mine, list)
            store.put(list, cake)
            engine.itemAssigned(cake, list)
            runCurrent()
            assertEquals(listOf(Logged(ActivityAction.CLAIMED, "Cake"), Logged(ActivityAction.UNASSIGNED, "Cake")), backend.activity)
            assertEquals(json("""{"assignee_id":null,"assignee_name":null}"""), backend.patches.last().second)
            assertTrue(backend.upserted.isEmpty())
        }

    /**
     * Ticking sends the check group (whether, who and when) and nothing else, with one "checked" entry; unticking clears
     * the group, with one "unchecked". Each is one PATCH.
     */
    @Test
    fun toggleSendsCheckGroupOnly() =
        runTest {
            val engine = pulled()
            val at = Instant.parse("2026-11-12T10:00:00Z")
            val ticked = cake.copy(isChecked = true, checkedBy = "Me", checkedAt = at)
            store.put(list, ticked)
            engine.itemToggled(ticked, list)
            runCurrent()
            val tick = backend.patches.single().second
            assertEquals(setOf("is_checked", "checked_by", "checked_at"), tick.keys)
            assertEquals(JsonPrimitive(true), tick["is_checked"])
            assertEquals(JsonPrimitive("Me"), tick["checked_by"])
            assertEquals(Instant.parse((tick["checked_at"] as JsonPrimitive).content), at)

            store.put(list, cake)
            engine.itemToggled(cake, list)
            runCurrent()
            assertEquals(2, backend.patches.size)
            assertEquals(json("""{"is_checked":false,"checked_by":null,"checked_at":null}"""), backend.patches.last().second)
            assertEquals(listOf(Logged(ActivityAction.CHECKED, "Cake"), Logged(ActivityAction.UNCHECKED, "Cake")), backend.activity)
            assertTrue(backend.upserted.isEmpty())
        }

    /** A new item is one insert (the whole row, with who added it) and one "added" entry; a list the account can't see sends nothing. */
    @Test
    fun addSendsOneInsertAndOneEntry() =
        runTest {
            val engine = pulled()
            val crisps = ListItem(name = "Crisps", emoji = "🥔", sortOrder = 1)
            store.put(list, crisps)
            engine.itemAdded(crisps, list)
            runCurrent()
            val row = backend.upserted.single()
            assertTrue(backend.patches.isEmpty())
            assertEquals(JsonPrimitive(crisps.id.toString()), row["id"])
            assertEquals(JsonPrimitive(list.id.toString()), row["list_id"])
            assertEquals(JsonPrimitive("Crisps"), row["name"])
            assertEquals(JsonPrimitive("Sam"), row["added_by"])
            assertEquals(listOf(Logged(ActivityAction.ADDED, "Crisps")), backend.activity)

            backend.calls.clear()
            backend.activity.clear()
            backend.upserted.clear()
            val elsewhere = ClearList(name = "Someone else's", isSharedRemotely = true, sharedAccountScope = UUID.randomUUID().toString())
            val stray = ListItem(name = "Stray")
            store.put(elsewhere, stray)
            engine.itemAdded(stray, elsewhere)
            engine.itemToggled(stray, elsewhere)
            engine.itemAssigned(stray, elsewhere)
            runCurrent()
            assertTrue(backend.calls.isEmpty() && backend.activity.isEmpty())
        }
}
