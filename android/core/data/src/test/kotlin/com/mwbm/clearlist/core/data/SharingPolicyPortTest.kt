package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ports of iOS `SharedListSharingTests` (IOS-T27): minting and revoking invite links, joining, and a member's role change
 * and removal through the real engine. [SharingServer] answers the sharing calls as PostgREST and its policies do (an
 * insert the policy refuses is a 403; an update or delete it doesn't allow touches no row and still succeeds), and keeps a
 * log in the shape of iOS's request log. The wire shapes themselves are SupabaseRestTest's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharingPolicyPortTest {
    /** The `share_invites` table, shared by every device's server in a test. */
    private class Invites {
        class Row(
            val invite: ShareInvite,
            val token: String,
            val invitedBy: String,
            var usedBy: String? = null,
            var revoked: Boolean = false,
        )

        val rows = mutableListOf<Row>()
        var made = 0

        fun seed(
            token: String,
            list: UUID,
            by: String,
            role: String,
        ) = insert(list, by, role, token)

        fun insert(
            list: UUID,
            by: String,
            role: String,
            token: String,
        ): ShareInvite {
            val invite = ShareInvite("invite-${++made}", list.toString(), role, "2099-01-01T00:00:00+00:00")
            rows += Row(invite, token, by)
            return invite
        }
    }

    /** One device's view of the sharing tables: [FakeBackend] for everything else. */
    private class SharingServer(
        val inner: FakeBackend,
        val invites: Invites,
        val me: String,
    ) : SharedListBackend by inner {
        val log = mutableListOf<String>()

        private fun roleOf(
            user: String,
            list: UUID,
        ) = inner.members.firstOrNull { it.listId == list.toString() && it.userId.lowercase() == user.lowercase() }?.role

        override suspend fun createShareInvite(
            listId: UUID,
            role: InviteRole,
        ): ShareInvite {
            log += "POST share_invites"
            if (roleOf(me, listId) != "owner") throw SupabaseError.Http(403, "new row violates row-level security policy")
            return invites.insert(listId, me, role.raw, "token-${invites.made + 1}")
        }

        override suspend fun fetchShareInvites(listId: UUID): List<ShareInvite> {
            log += "GET share_invites"
            if (roleOf(me, listId) != "owner") return emptyList()
            return invites.rows
                .filter { it.invite.listId == listId.toString() && it.usedBy == null && !it.revoked }
                .map { it.invite }
                .reversed()
        }

        override suspend fun revokeShareInvite(inviteId: String) {
            log += "PATCH share_invites?id=eq.$inviteId"
            invites.rows.filter { it.invite.id == inviteId }.forEach {
                if (roleOf(me, UUID.fromString(it.invite.listId)) ==
                    "owner"
                ) {
                    it.revoked = true
                }
            }
        }

        override suspend fun acceptInvite(token: String): AcceptInviteResult {
            log += "POST rpc/accept_invite"
            val row = invites.rows.firstOrNull { it.token == token } ?: return AcceptInviteResult(error = "This invite link is not valid")
            if (row.revoked) return AcceptInviteResult(error = "This invite has been revoked")
            if (row.usedBy != null) return AcceptInviteResult(error = "This invite has already been used")
            val list = UUID.fromString(row.invite.listId)
            val remote = inner.remoteLists[list] ?: return AcceptInviteResult(error = "This list no longer exists")

            fun reply(
                role: String,
                already: Boolean,
            ) = AcceptInviteResult(
                success = true,
                alreadyMember = already,
                role = role,
                listId = list.toString(),
                listName = remote.name,
                listEmoji = remote.emoji,
                listType = remote.listType,
                accentColorHex = remote.accentColorHex,
                budget = remote.budget,
                ownerId = remote.userId,
            )
            roleOf(me, list)?.let { return reply(it, true) }
            inner.members = inner.members + ListShareMember("m-$me", list.toString(), me, row.invite.role, "Sam")
            row.usedBy = me
            return reply(row.invite.role, false)
        }

        override suspend fun removeMember(
            listId: UUID,
            userId: String,
        ) {
            log += "DELETE list_shares ${userId.lowercase()}"
            if (userId.lowercase() == me.lowercase() || roleOf(me, listId) == "owner") {
                inner.members = inner.members.filterNot { it.listId == listId.toString() && it.userId.lowercase() == userId.lowercase() }
            }
        }

        override suspend fun updateMemberRole(
            listId: UUID,
            userId: String,
            role: String,
        ) {
            log += "PATCH list_shares ${userId.lowercase()} $role"
            if (roleOf(me, listId) == "owner") {
                inner.members =
                    inner.members.map {
                        if (it.listId == listId.toString() && it.userId.lowercase() == userId.lowercase()) it.copy(role = role) else it
                    }
            }
        }

        override suspend fun fetchListMembers(listId: UUID): List<ListShareMember> {
            log += "GET list_shares"
            return inner.fetchListMembers(listId)
        }
    }

    private val olive = "00000000-0000-4000-8000-0000000000a1"
    private val ann = "00000000-0000-4000-8000-0000000000a2"
    private val ben = "00000000-0000-4000-8000-0000000000a3"
    private val invites = Invites()

    private class Device(
        val prefs: InMemoryPreferenceStore,
        val store: InMemoryStore,
        val backend: FakeBackend,
        val server: SharingServer,
        val engine: SharedListSyncEngine,
    )

    private suspend fun TestScope.device(
        user: String = "user-a",
        setup: (InMemoryStore, FakeBackend) -> Unit,
    ): Device {
        val prefs = InMemoryPreferenceStore()
        val store = InMemoryStore()
        val backend = FakeBackend()
        setup(store, backend)
        val session = SupabaseSession("access", "refresh", 4_102_444_800, user.uppercase())
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        val auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
        val server = SharingServer(backend, invites, user)
        val realtime =
            RealtimeClient(
                backgroundScope,
                RealtimeSocketFactory {
                    _,
                    _,
                    _,
                    ->
                    RecordingRealtimeSocket()
                },
                "https://example.invalid",
                "anon",
            ) { "jwt" }
        val engine = SharedListSyncEngine(auth, server, store, prefs, backgroundScope, realtime = realtime)
        engine.configure()
        runCurrent()
        backend.calls.clear()
        server.log.clear()
        return Device(prefs, store, backend, server, engine)
    }

    private fun member(
        id: String,
        list: UUID,
        user: String,
        role: String,
        name: String? = null,
    ) = ListShareMember(id, list.toString(), user, role, name)

    private fun remote(
        list: ClearList,
        owner: String,
        budget: Double? = null,
    ) = RemoteList(list.id.toString(), owner, list.name, "🧭", "grocery", "#2DD4BF", budget, updatedAt = "2026-11-12T10:00:00+00:00")

    private fun shared(
        name: String,
        role: ShareRole,
        owner: String,
    ) = ClearList(
        name = name,
        emoji = "🧭",
        accentColorHex = "#2DD4BF",
        isSharedRemotely = true,
        sharedAccountScope = "user-a",
        shareRole = role,
        shareOwnerId = owner,
    )

    private fun roles(
        server: SharedListBackend,
        list: UUID,
    ) = (server as SharingServer)
        .inner.members
        .filter { it.listId == list.toString() }
        .map { "${it.id}:${it.role}" }

    /** A viewer of someone else's list can't hand out links: the server refuses, the refusal is passed on, nothing is kept, and the links can't be read either. */
    @Test
    fun viewerCannotMintAnInvite() =
        runTest {
            val list = shared("Party", ShareRole.VIEWER, olive)
            val d =
                device { store, backend ->
                    store.put(list)
                    backend.remoteLists[list.id] = remote(list, olive)
                    backend.members =
                        listOf(member("m-olive", list.id, olive, "owner", "Olive"), member("m-me", list.id, "user-a", "viewer", "Sam"))
                }

            val error = assertFailsWith<SupabaseError.Http> { d.engine.createInvite(list.id, InviteRole.EDITOR) }
            assertEquals(403, error.status)
            assertEquals(listOf("POST share_invites"), d.server.log)
            assertTrue(invites.rows.isEmpty())
            assertTrue(d.engine.refreshInvites(list.id).isEmpty())
            val kept = d.store.lists.getValue(list.id)
            assertTrue(kept.isSharedRemotely)
            assertEquals(ShareRole.VIEWER, kept.shareRole)
            assertEquals(olive, kept.shareOwnerId)
        }

    /**
     * Accepting a link makes one shared copy from the invite's details (the role it grants, the owner), pulls the list once
     * and writes nothing back. The same link tapped again is a used link: refused, nothing changes and nothing is pulled.
     * Another live link while already a member keeps the member's role and reuses the copy.
     */
    @Test
    fun joinPullsListOnce() =
        runTest {
            val listId = UUID.randomUUID()
            val bread = ListItem(name = "Bread", sortOrder = 0)
            val jam = ListItem(name = "Jam", sortOrder = 1)
            val holiday = ClearList(id = listId, name = "Holiday")
            val d =
                device { _, backend ->
                    backend.remoteLists[listId] = remote(holiday, olive, budget = 120.0)
                    backend.remoteItems[listId] =
                        listOf(bread, jam).map {
                            RemoteListItem(
                                id = it.id.toString(),
                                listId = listId.toString(),
                                name = it.name,
                                emoji = it.emoji,
                                quantity = it.quantity,
                                unit = it.unit,
                                category = it.category.raw,
                                sortOrder = it.sortOrder,
                                isChecked = it.isChecked,
                                updatedAt = "2026-11-12T10:00:00.000001+00:00",
                                lastModifiedBy = olive,
                            )
                        }
                    backend.members = listOf(member("m-olive", listId, olive, "owner", "Olive"))
                }
            invites.seed("editor-link", listId, olive, "editor")
            invites.seed("viewer-link", listId, olive, "viewer")

            val joined = d.engine.joinList("editor-link")
            runCurrent()

            fun copies() =
                d.store.lists.values
                    .filter { it.id == listId }

            assertEquals(listId, joined)
            assertEquals(1, copies().size)
            val copy = copies().single()
            assertEquals("Holiday", copy.name)
            assertEquals("🧭", copy.emoji)
            assertEquals("#2DD4BF", copy.accentColorHex)
            assertEquals(120.0, copy.budget)
            assertTrue(copy.isSharedRemotely)
            assertEquals(ShareRole.EDITOR, copy.shareRole)
            assertEquals(olive, copy.shareOwnerId)
            assertEquals("user-a", copy.sharedAccountScope)
            assertFalse(copy.isArchived)
            assertEquals(
                setOf(bread.id, jam.id),
                d.store.items.values
                    .filter { it.first == listId }
                    .map { it.second.id }
                    .toSet(),
            )
            assertEquals(1, d.server.log.count { it == "POST rpc/accept_invite" })
            assertEquals(1, d.backend.pulls.size)
            assertEquals(listOf("m-olive:owner", "m-user-a:editor"), roles(d.server, listId))

            d.backend.calls.clear()
            d.backend.pulls.clear()
            val used = assertFailsWith<SharedListError.JoinFailed> { d.engine.joinList("editor-link") }
            assertEquals("This invite has already been used", used.message)
            runCurrent()
            assertTrue(d.backend.pulls.isEmpty() && d.backend.calls.none { it == "list" || it == "items" })
            assertEquals(1, copies().size)
            assertEquals(ShareRole.EDITOR, copies().single().shareRole)

            d.backend.calls.clear()
            assertEquals(listId, d.engine.joinList("viewer-link"))
            runCurrent()
            assertEquals(1, copies().size)
            assertEquals(ShareRole.EDITOR, copies().single().shareRole)
            assertEquals(
                2,
                d.store.items.values
                    .count { it.first == listId },
            )
            assertEquals(listOf("m-olive:owner", "m-user-a:editor"), roles(d.server, listId))
        }

    /** The owner removes one member: one DELETE naming that member's account on the list, then the members are read again; the others stay. */
    @Test
    fun ownerRemovesOnlyThatMember() =
        runTest {
            val list = shared("Party", ShareRole.OWNER, "user-a")
            val d =
                device { store, backend ->
                    store.put(list)
                    backend.remoteLists[list.id] = remote(list, "user-a")
                    backend.members =
                        listOf(
                            member("m-me", list.id, "user-a", "owner", "Sam"),
                            member("m-ann", list.id, ann, "editor", "Ann"),
                            member("m-ben", list.id, ben, "viewer", "Ben"),
                        )
                }
            d.engine.refreshMembers(list.id)
            val victim =
                d.engine.members.value
                    .getValue(list.id)
                    .first { it.userId == ann }
            d.server.log.clear()

            d.engine.removeMember(victim, list.id)

            assertEquals(listOf("DELETE list_shares $ann", "GET list_shares"), d.server.log)
            assertEquals(listOf("m-me:owner", "m-ben:viewer"), roles(d.server, list.id))
            assertEquals(
                listOf("m-me", "m-ben"),
                d.engine.members.value
                    .getValue(list.id)
                    .map { it.id },
            )
            val kept = d.store.lists.getValue(list.id)
            assertTrue(kept.isSharedRemotely)
            assertEquals(ShareRole.OWNER, kept.shareRole)
        }

    /** The owner changes one member's role: one PATCH of that member with the role alone, then the members are read again with it; nobody else's role moves. */
    @Test
    fun roleChangePatchesOnlyThatMember() =
        runTest {
            val list = shared("Party", ShareRole.OWNER, "user-a")
            val d =
                device { store, backend ->
                    store.put(list)
                    backend.remoteLists[list.id] = remote(list, "user-a")
                    backend.members =
                        listOf(
                            member("m-me", list.id, "user-a", "owner", "Sam"),
                            member("m-ann", list.id, ann, "editor", "Ann"),
                            member("m-ben", list.id, ben, "viewer", "Ben"),
                        )
                }
            d.engine.refreshMembers(list.id)
            val target =
                d.engine.members.value
                    .getValue(list.id)
                    .first { it.userId == ben }
            d.server.log.clear()

            d.engine.updateRole(target, InviteRole.EDITOR, list.id)

            assertEquals(listOf("PATCH list_shares $ben editor", "GET list_shares"), d.server.log)
            assertEquals(listOf("m-me:owner", "m-ann:editor", "m-ben:editor"), roles(d.server, list.id))
            assertEquals(
                listOf("owner", "editor", "editor"),
                d.engine.members.value
                    .getValue(list.id)
                    .map { it.role },
            )
            assertEquals(
                ShareRole.OWNER,
                d.store.lists
                    .getValue(list.id)
                    .shareRole,
            )
        }

    /** An editor's removal or role change of another member reaches the server, whose policies let only the owner do either: nothing changes, nothing is thrown. */
    @Test
    fun editorCannotRemoveMember() =
        runTest {
            val list = shared("Party", ShareRole.EDITOR, olive)
            val d =
                device { store, backend ->
                    store.put(list)
                    backend.remoteLists[list.id] = remote(list, olive)
                    backend.members =
                        listOf(
                            member("m-olive", list.id, olive, "owner", "Olive"),
                            member("m-me", list.id, "user-a", "editor", "Sam"),
                            member("m-ann", list.id, ann, "editor", "Ann"),
                        )
                }
            d.engine.refreshMembers(list.id)
            val target =
                d.engine.members.value
                    .getValue(list.id)
                    .first { it.userId == ann }
            d.server.log.clear()

            d.engine.removeMember(target, list.id)
            d.engine.updateRole(target, InviteRole.VIEWER, list.id)

            assertEquals(
                listOf("DELETE list_shares $ann", "GET list_shares", "PATCH list_shares $ann viewer", "GET list_shares"),
                d.server.log,
            )
            assertEquals(listOf("m-olive:owner", "m-me:editor", "m-ann:editor"), roles(d.server, list.id))
            assertEquals(
                listOf("m-olive", "m-me", "m-ann"),
                d.engine.members.value
                    .getValue(list.id)
                    .map { it.id },
            )
            assertEquals(
                listOf("owner", "editor", "editor"),
                d.engine.members.value
                    .getValue(list.id)
                    .map { it.role },
            )
            val kept = d.store.lists.getValue(list.id)
            assertTrue(kept.isSharedRemotely)
            assertEquals(ShareRole.EDITOR, kept.shareRole)
            assertFalse(kept.isArchived)
        }

    /** A stop's sheet manages its trip's sharing: links, roles and removals all name the trip's root, never the stop. */
    @Test
    fun aStopsSharingIsItsTrips() =
        runTest {
            val root =
                ClearList(
                    name = "Italy",
                    layout = TripLayout.ITINERARY,
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.OWNER,
                    shareOwnerId = "user-a",
                )
            val rome =
                com.mwbm.clearlist.core.featureslogic.TripTreeEdits.inheritSharing(
                    ClearList(
                        name = "Rome",
                        layout = TripLayout.ITINERARY,
                        parentListId = root.id,
                        rootListId = root.id,
                        sortOrderInParent = 0,
                    ),
                    root,
                )
            val d =
                device { store, backend ->
                    store.put(root)
                    store.put(rome)
                    backend.remoteLists[root.id] = remote(root, "user-a")
                    backend.members =
                        listOf(member("m-me", root.id, "user-a", "owner", "Sam"), member("m-ann", root.id, ann, "editor", "Ann"))
                }
            val target = ListShareMember("m-ann", root.id.toString(), ann, "editor", "Ann")

            val link = d.engine.createInvite(rome.id, InviteRole.VIEWER)
            assertEquals(listOf(link.id), d.engine.refreshInvites(rome.id).map { it.id })
            d.engine.updateRole(target, InviteRole.VIEWER, rome.id)
            d.engine.removeMember(target, rome.id)

            assertEquals(root.id.toString(), link.listId)
            assertEquals(
                root.id.toString(),
                invites.rows
                    .single()
                    .invite.listId,
            )
            assertEquals(1, d.server.log.count { it == "PATCH list_shares $ann viewer" })
            assertEquals(1, d.server.log.count { it == "DELETE list_shares $ann" })
            assertEquals(listOf("m-me:owner"), roles(d.server, root.id))
            assertTrue(d.server.log.none { it.contains(rome.id.toString()) })
        }

    /**
     * Revoking a link: one PATCH of that invite (now revoked); the list's links no longer include it, and the others stay.
     * Someone holding the revoked link can't join with it: their device makes, pulls and writes nothing.
     */
    @Test
    fun revokedInviteGone() =
        runTest {
            val list = shared("Party", ShareRole.OWNER, "user-a")
            val d =
                device { store, backend ->
                    store.put(list)
                    backend.remoteLists[list.id] = remote(list, "user-a")
                    backend.members = listOf(member("m-me", list.id, "user-a", "owner", "Sam"))
                }
            val editorLink = d.engine.createInvite(list.id, InviteRole.EDITOR)
            val viewerLink = d.engine.createInvite(list.id, InviteRole.VIEWER)
            assertEquals("editor", editorLink.role)
            assertEquals("viewer", viewerLink.role)
            assertEquals(listOf(viewerLink.id, editorLink.id), d.engine.refreshInvites(list.id).map { it.id })
            val editorToken = invites.rows.first { it.invite.id == editorLink.id }.token
            d.server.log.clear()

            d.engine.revokeInvite(editorLink)

            assertEquals(listOf("PATCH share_invites?id=eq.${editorLink.id}"), d.server.log)
            assertTrue(invites.rows.first { it.invite.id == editorLink.id }.revoked)
            assertFalse(invites.rows.first { it.invite.id == viewerLink.id }.revoked)
            assertEquals(listOf(viewerLink.id), d.engine.refreshInvites(list.id).map { it.id })

            // The holder's view of the same server: the list and its owner's membership are there, so only the revocation stands between the link and a join.
            val holder =
                device("user-b") { _, backend ->
                    backend.remoteLists[list.id] = remote(list, "user-a")
                    backend.members = listOf(member("m-me", list.id, "user-a", "owner", "Sam"))
                }
            val refused = assertFailsWith<SharedListError.JoinFailed> { holder.engine.joinList(editorToken) }
            assertEquals("This invite has been revoked", refused.message)
            runCurrent()
            assertTrue(holder.store.lists.isEmpty())
            assertEquals(listOf("POST rpc/accept_invite"), holder.server.log)
            assertTrue(holder.backend.pulls.isEmpty())
            assertEquals(listOf("m-me:owner"), roles(d.server, list.id))
        }
}
