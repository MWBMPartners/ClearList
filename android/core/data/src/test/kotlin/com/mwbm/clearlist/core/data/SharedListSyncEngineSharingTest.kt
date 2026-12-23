package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.SyncedItemFields
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Share, join, leave, stop sharing, delete and member management (iOS `ServicesSharedListSyncEngine.swift` :364-618). */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedListSyncEngineSharingTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val topics = mutableListOf<String>()
    private val personal = ClearList(name = "Party", listType = ListType.GIFT, isPinned = true, budget = 40.0)
    private val milk = ListItem(name = "Milk", emoji = "🥛", sortOrder = 0)
    private val eggs = ListItem(name = "Eggs", emoji = "🥚", sortOrder = 1, addedBy = "Grandma")

    private fun TestScope.auth(session: SupabaseSession? = SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")): AuthClient {
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        return AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
    }

    private suspend fun TestScope.started(auth: AuthClient = auth()): SharedListSyncEngine {
        val sockets =
            RealtimeSocketFactory { _, _, _ ->
                RecordingRealtimeSocket(onSend = { text ->
                    val frame = Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
                    if ((frame["event"] as JsonPrimitive).content == "phx_join") topics += (frame["topic"] as JsonPrimitive).content
                })
            }
        val realtime = RealtimeClient(backgroundScope, sockets, "https://example.invalid", "anon") { "jwt" }
        val engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope, realtime = realtime)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        return engine
    }

    private fun member(
        listId: UUID,
        role: String,
        user: String = "user-a",
    ) = ListShareMember("row-$user", listId.toString(), user, role)

    @Test
    fun `sharing uploads the list, the owner membership and every item, then hands back an invite`() =
        runTest {
            store.put(personal, milk, eggs)
            val engine = started()
            backend.members = listOf(member(personal.id, "owner"))
            backend.remoteLists[personal.id] =
                RemoteList(personal.id.toString(), "user-a", "Party", "🎁", "gift", "#007AFF", 40.0, updatedAt = "t")
            val invite = engine.shareList(personal.id, InviteRole.VIEWER)
            assertEquals("viewer", invite.role)
            // The server holds the list (its backup), so its items go before its row, then again with the share.
            assertEquals(listOf("listRows", "items", "upsert", "listRow", "owner", "upsert", "invite"), backend.requests().take(7))
            val listRow = backend.listRows.single()
            assertEquals(JsonPrimitive("user-a"), listRow["user_id"])
            assertEquals(JsonPrimitive(true), listRow["is_pinned"])
            assertEquals(personal.id to "Sam", backend.owners.single())
            assertEquals(listOf("Sam", "Grandma", "Sam", "Grandma"), backend.upserted.map { (it["added_by"] as JsonPrimitive).content })
            // The rows are still the owner's alone, so every optional column goes, null when unset (`SoleWriterRowsTest`).
            assertEquals(JsonNull, listRow["event_at"])
            assertEquals(JsonNull, listRow["event_place"])
            for (column in SyncedItemFields.OPTIONAL_COLUMNS) assertTrue(backend.upserted.all { it[column] == JsonNull }, column)
            val shared = store.lists.getValue(personal.id)
            assertTrue(shared.isSharedRemotely)
            assertEquals(ShareRole.OWNER, shared.shareRole)
            assertEquals("user-a", shared.sharedAccountScope)
            assertEquals("user-a", shared.backupAccountScope)
            assertEquals("Sam", store.item(milk.id)?.addedBy)
            assertEquals(listOf(CoopChannel.topic(personal.id)), topics)

            // The server now holds every item: the next edit sends only itself.
            runCurrent()
            backend.calls.clear()
            val more = milk.copy(quantity = 2.0)
            store.put(shared, more)
            engine.itemEdited(more, shared)
            advanceTimeBy(401)
            assertEquals(Json.parseToJsonElement("""{"quantity":2.0}"""), backend.patches.single().second)
        }

    @Test
    fun `a share that fails once the server holds the list still marks the copy shared`() =
        runTest {
            store.put(personal, milk)
            val engine = started()
            backend.failAt = "upsert"
            assertFailsWith<Exception> { engine.shareList(personal.id) }
            assertEquals(ShareRole.OWNER, store.lists.getValue(personal.id).shareRole)
            assertTrue(store.lists.getValue(personal.id).isSharedRemotely)
        }

    /** Security review 2, F1: a backed-up list's items are cut before its row moves or anyone can join. */
    @Test
    fun `sharing a backed-up list sends its items first, and shares nothing if they don't land`() =
        runTest {
            store.put(personal, milk)
            val engine = started()
            backend.remoteLists[personal.id] =
                RemoteList(personal.id.toString(), "user-a", "Party", "🎁", "gift", "#007AFF", 40.0, updatedAt = "t")
            backend.failAt = "upsert"
            assertFailsWith<Exception> { engine.shareList(personal.id) }
            assertTrue(backend.listRows.isEmpty())
            assertTrue(backend.owners.isEmpty())
            assertFalse(store.lists.getValue(personal.id).isSharedRemotely)

            backend.failAt = null
            backend.calls.clear()
            engine.shareList(personal.id)
            assertEquals(
                listOf("upsert", "listRow", "owner"),
                backend.requests().filter { it in setOf("upsert", "listRow", "owner") }.take(3),
            )
        }

    @Test
    fun `a share that fails before the server holds anything stays personal`() =
        runTest {
            store.put(personal, milk)
            val engine = started()
            backend.failAt = "listRow"
            assertFailsWith<Exception> { engine.shareList(personal.id) }
            assertFalse(store.lists.getValue(personal.id).isSharedRemotely)
            assertTrue(topics.isEmpty())
        }

    @Test
    fun `another account's backed-up list can't be shared from this one`() =
        runTest {
            store.put(personal.copy(backupAccountScope = "user-b"))
            val engine = started()
            val error = assertFailsWith<SharedListError.JoinFailed> { engine.shareList(personal.id) }
            assertEquals(
                "This list belongs to another backup account. Make a personal copy before sharing it from this account.",
                error.message,
            )
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `signed out, sharing asks to sign in`() =
        runTest {
            store.put(personal)
            val engine = started(auth(session = null))
            val error = assertFailsWith<SharedListError.NotAuthenticated> { engine.shareList(personal.id) }
            assertEquals("Sign in to use shared lists. Open a list and tap the share button to sign in.", error.message)
        }

    @Test
    fun `joining makes a shared copy from the invite's details and opens its channel`() =
        runTest {
            val listId = UUID.randomUUID()
            val engine = started()
            backend.acceptResult =
                AcceptInviteResult(
                    success = true,
                    role = "viewer",
                    listId = listId.toString(),
                    listName = "Holiday",
                    listEmoji = "🧳",
                    listType = "packing",
                    accentColorHex = "#FF9500",
                    budget = 120.0,
                    ownerId = "user-b",
                )
            backend.remoteLists[listId] =
                RemoteList(listId.toString(), "user-b", "Holiday", "🧳", "packing", "#FF9500", 120.0, updatedAt = "t")
            backend.members = listOf(member(listId, "viewer"))
            assertEquals(listId, engine.joinList("0123456789abcdef0123456789abcdef"))
            val joined = store.lists.getValue(listId)
            assertEquals("Holiday", joined.name)
            assertEquals(ListType.PACKING, joined.listType)
            assertEquals("🧳", joined.emoji)
            assertEquals("#FF9500", joined.accentColorHex)
            assertEquals(120.0, joined.budget)
            assertEquals(ShareRole.VIEWER, joined.shareRole)
            assertEquals("user-b", joined.shareOwnerId)
            assertTrue(joined.isSharedRemotely)
            assertEquals(listOf(CoopChannel.topic(listId)), topics)
            runCurrent()
            assertEquals(null, backend.pulls.single().second)
        }

    @Test
    fun `a refused invite says why`() =
        runTest {
            val engine = started()
            backend.acceptResult = AcceptInviteResult(error = "This invite has expired")
            assertEquals("This invite has expired", assertFailsWith<SharedListError.JoinFailed> { engine.joinList("t") }.message)
            backend.acceptResult = AcceptInviteResult(error = SupabaseError.ACCOUNT_UNAVAILABLE)
            assertEquals(
                SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE,
                assertFailsWith<SharedListError.JoinFailed> { engine.joinList("t") }.message,
            )
            backend.acceptResult = AcceptInviteResult(success = true)
            assertEquals("Couldn't join this list.", assertFailsWith<SharedListError.JoinFailed> { engine.joinList("t") }.message)
            assertTrue(store.lists.isEmpty())
        }

    @Test
    fun `joining again restores a revoked copy with the server's details`() =
        runTest {
            val revoked =
                ClearList(
                    name = "Old name",
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.REVOKED,
                    isArchived = true,
                )
            store.put(revoked, milk)
            val engine = started()
            backend.acceptResult =
                AcceptInviteResult(success = true, role = "editor", listId = revoked.id.toString(), listName = "New name")
            engine.joinList("t")
            val restored = store.lists.getValue(revoked.id)
            assertEquals("New name", restored.name)
            assertEquals(ShareRole.EDITOR, restored.shareRole)
            assertFalse(restored.isArchived)
            assertEquals("Milk", store.item(milk.id)?.name)
        }

    @Test
    fun `leaving records it in the feed first, then removes the local copy`() =
        runTest {
            val shared = personal.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
            store.put(shared, milk)
            val engine = started()
            engine.loadMyDisplayName()
            engine.leaveList(shared.id)
            assertEquals(listOf("leave"), backend.requests())
            assertEquals(Logged(com.mwbm.clearlist.core.model.ActivityAction.LEFT, "Sam"), backend.activity.single())
            assertNull(store.lists[shared.id])
            assertNull(store.item(milk.id))
        }

    @Test
    fun `stopping sharing keeps the list here as a personal copy with new ids`() =
        runTest {
            val shared =
                personal.copy(
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.OWNER,
                    shareOwnerId = "user-a",
                )
            store.put(shared, milk, eggs)
            val engine = started()
            val newId = engine.stopSharing(shared.id)
            assertEquals(listOf("unshare"), backend.requests())
            assertNull(store.lists[shared.id])
            val detached = store.lists.getValue(newId)
            assertFalse(detached.isSharedRemotely)
            assertNull(detached.shareRole)
            assertNull(detached.sharedAccountScope)
            assertEquals("Party", detached.name)
            val items =
                store.items.values
                    .filter { it.first == newId }
                    .map { it.second }
            assertEquals(setOf("Milk", "Eggs"), items.map { it.name }.toSet())
            assertTrue(items.none { it.id == milk.id || it.id == eggs.id })
            // Screens showing it follow it to its new id.
            assertEquals(newId, engine.rekeyedId(shared.id))
        }

    @Test
    fun `a failed stop sharing changes nothing and can be retried`() =
        runTest {
            val shared = personal.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER)
            store.put(shared, milk)
            val engine = started()
            backend.failAt = "unshare"
            val error = assertFailsWith<SharedListError.StopSharingFailed> { engine.stopSharing(shared.id) }
            assertEquals("Couldn't stop sharing, so the list is still shared. Check your connection and try again.", error.message)
            assertEquals(shared, store.lists.getValue(shared.id))
            assertNull(engine.rekeyedId(shared.id))
        }

    @Test
    fun `deleting a shared list never tombstones items for everyone`() =
        runTest {
            val owned = personal.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER)
            val membership = ClearList(name = "Jo's", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
            val revoked = ClearList(name = "Old", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.REVOKED)
            store.put(owned, milk)
            store.put(membership)
            store.put(revoked)
            val engine = started()
            engine.deleteList(owned.id)
            assertEquals(listOf("unshare", "softDeleteList"), backend.requests())
            backend.calls.clear()
            engine.deleteList(membership.id)
            assertEquals(listOf("leave"), backend.requests())
            backend.calls.clear()
            engine.deleteList(revoked.id)
            assertTrue(backend.requests().isEmpty())
            assertTrue(store.lists.isEmpty() && store.items.isEmpty())
            assertFalse("delete" in backend.calls)
        }

    @Test
    fun `owners change roles and remove members, then see the new member list`() =
        runTest {
            val owned = personal.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER)
            store.put(owned)
            val engine = started()
            val jo = member(owned.id, "editor", user = "user-b")
            backend.members = listOf(member(owned.id, "owner"), jo)
            engine.updateRole(jo, InviteRole.VIEWER, owned.id)
            backend.members = listOf(member(owned.id, "owner"))
            engine.removeMember(jo, owned.id)
            assertEquals(listOf("role:viewer", "members", "removeMember", "members"), backend.requests())
            assertEquals(
                listOf("user-a"),
                engine.members.value
                    .getValue(owned.id)
                    .map { it.userId },
            )
        }

    @Test
    fun `muting a list's alerts asks the server, then reads the members again, and a refused call says so`() =
        runTest {
            // iOS `ListDetailView.setAlertsMuted`: `setListMuted`, then `try? refreshMembers`.
            val shared = personal.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
            store.put(shared)
            val engine = started()
            backend.members = listOf(member(shared.id, "editor").copy(alertsMuted = true))
            engine.setAlertsMuted(shared.id, muted = true)
            assertEquals(listOf("mute:true", "members"), backend.requests())
            assertEquals(
                true,
                engine.members.value
                    .getValue(shared.id)
                    .single()
                    .alertsMuted,
            )

            // The members can't be read again: the change still stands, the next refresh picks it up.
            backend.calls.clear()
            backend.failMembers = true
            engine.setAlertsMuted(shared.id, muted = false)
            assertEquals(listOf("mute:false"), backend.requests())
            backend.failMembers = false

            backend.calls.clear()
            backend.failAt = "mute:true"
            assertFailsWith<java.io.IOException> { engine.setAlertsMuted(shared.id, muted = true) }
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `an event's replies are read and the user's reply is saved, and a refused one says so`() =
        runTest {
            // iOS `fetchRSVPs` and `setRSVP` (ServicesSupabaseManager.swift:779-791), as the Event sheet calls them.
            val shared = personal.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
            store.put(shared)
            val engine = started()
            backend.rsvps[shared.id] = mapOf("user-a" to "going", "user-b" to "maybe")
            assertEquals(mapOf("user-a" to "going", "user-b" to "maybe"), engine.fetchRsvps(shared.id))
            engine.setRsvp(shared.id, RsvpStatus.NOT_GOING)
            engine.setRsvp(shared.id, null)
            assertEquals(listOf("rsvps", "rsvp:not_going", "rsvp:null"), backend.requests())

            backend.calls.clear()
            backend.failAt = "rsvp:going"
            assertFailsWith<java.io.IOException> { engine.setRsvp(shared.id, RsvpStatus.GOING) }
            backend.offline = true
            assertFailsWith<java.io.IOException> { engine.fetchRsvps(shared.id) }
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `invites are listed, made and revoked for the list`() =
        runTest {
            val owned = personal.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER)
            store.put(owned)
            val engine = started()
            val made = engine.createInvite(owned.id, InviteRole.EDITOR)
            assertEquals(owned.id.toString(), made.listId)
            assertEquals(1, engine.refreshInvites(owned.id).size)
            engine.revokeInvite(made)
            assertEquals(listOf("invite", "invites", "revoke"), backend.requests())
        }

    @Test
    fun `before start-up, sharing actions say sharing isn't ready`() =
        runTest {
            val engine = SharedListSyncEngine(auth(), backend, store, prefs, backgroundScope)
            assertFailsWith<SharedListError.NotConfigured> { engine.joinList("t") }
            assertFailsWith<SharedListError.NotConfigured> { engine.shareList(personal.id) }
            assertFailsWith<SharedListError.NotConfigured> { engine.fetchRsvps(personal.id) }
            assertFailsWith<SharedListError.NotConfigured> { engine.setRsvp(personal.id, RsvpStatus.GOING) }
        }
}
