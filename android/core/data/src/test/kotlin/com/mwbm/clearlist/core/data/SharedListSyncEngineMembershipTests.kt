package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.LeaveReply
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembersStateMember
import com.mwbm.clearlist.core.network.MembershipError
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Membership authority, leaving, ownership transfer and succession in the engine (client spec §4, §7; API_CONTRACT §2.3, §3.31-§3.35),
 * against a scripted server that has the RPCs ([FakeBackend.membershipPresent]) or lacks them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedListSyncEngineMembershipTests {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val me = "00000000-0000-0000-0000-0000000000a1"
    private val ada = "00000000-0000-0000-0000-0000000000b2"
    private val olive = "00000000-0000-0000-0000-0000000000c3"
    private val milk = ListItem(name = "Milk", emoji = "🥛", sortOrder = 0)

    private fun list(role: ShareRole) =
        ClearList(
            name = "Party",
            listType = ListType.GIFT,
            isSharedRemotely = true,
            sharedAccountScope = me,
            shareRole = role,
            shareOwnerId = if (role == ShareRole.OWNER) me else olive,
        )

    private fun TestScope.auth(): AuthClient {
        val session = SupabaseSession("access", "refresh", 4_102_444_800, me.uppercase())
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        return AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
    }

    private suspend fun TestScope.started(present: Boolean? = true): SharedListSyncEngine {
        backend.membershipPresent = present
        val engine = SharedListSyncEngine(auth(), backend, store, prefs, backgroundScope)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        backend.membershipProbes = 0
        return engine
    }

    private fun stateOf(
        list: ClearList,
        owner: String,
        myRole: String,
        successor: String?,
        isTrip: Boolean,
        vararg members: MembersStateMember,
    ) = MembersState(
        listId = list.id,
        ownerId = UUID.fromString(owner),
        isTrip = isTrip,
        myRole = myRole,
        canManageMembers = myRole == "owner",
        canManageAdmins = myRole == "owner" && isTrip,
        canTransfer = myRole == "owner",
        successorId = successor?.let(UUID::fromString),
        members = members.toList(),
    )

    private fun entry(
        id: String,
        role: String,
        name: String,
        admin: Boolean = false,
    ) = MembersStateMember(id, role, name, "2026-01-01T00:00:00Z", admin)

    private fun row(
        list: ClearList,
        id: String,
        role: String,
    ) = ListShareMember("row-$id", list.id.toString(), id, role, "name-$id")

    private fun serverRow(
        list: ClearList,
        owner: String,
    ) = RemoteList(
        list.id.toString(),
        owner,
        list.name,
        list.emoji,
        list.listType.raw,
        list.accentColorHex,
        updatedAt = "2026-12-17T10:00:00+00:00",
    )

    @Test
    fun ownerLeaveCallsRpcPostsNoLeftRowAndDeletesTheLocalTree() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            val engine = started()
            backend.leaveReply = LeaveReply(owned.id, left = true, newOwnerId = UUID.fromString(ada))
            engine.leaveList(owned.id)
            // The server writes `left` and `became_owner`: the device posts no feed row, and sends no DELETE.
            assertEquals(listOf("leaveRpc"), backend.requests())
            assertTrue(backend.activity.isEmpty())
            assertNull(store.lists[owned.id])
            assertNull(store.item(milk.id))
        }

    @Test
    fun anOwnerCantLeaveWithoutTheRpcs() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            val engine = started(present = false)
            assertFailsWith<SharedListError.NotConfigured> { engine.leaveList(owned.id) }
            assertTrue(backend.requests().isEmpty())
            assertEquals(ShareRole.OWNER, store.lists.getValue(owned.id).shareRole)
        }

    @Test
    fun memberLeaveCallsRpcWhenPresent_fallsBackToDeleteWhen404() =
        runTest {
            val joined = list(ShareRole.EDITOR)
            store.put(joined, milk)
            val engine = started(present = true)
            engine.loadMyDisplayName()
            engine.leaveList(joined.id)
            assertEquals(listOf("leaveRpc"), backend.requests())
            assertTrue(backend.activity.isEmpty())
            assertNull(store.lists[joined.id])

            // A server without the RPCs (404 PGRST202): the member's own feed row and the DELETE, as before.
            engine.resetForAccountTransition()
            val old = list(ShareRole.EDITOR)
            store.put(old, milk.copy(id = UUID.randomUUID()))
            val again = started(present = false)
            again.loadMyDisplayName()
            again.leaveList(old.id)
            assertEquals(listOf("leave"), backend.requests())
            assertEquals(listOf(Logged(ActivityAction.LEFT, "Sam")), backend.activity)
            assertNull(store.lists[old.id])
        }

    @Test
    fun soleMemberRefusalThrowsTheDeleteBackstop() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            val engine = started()
            backend.membershipRefusal = MembershipError(MembershipError.Reason.SOLE_MEMBER, 400, "23514", "sole_member")
            backend.members = listOf(row(owned, me, "owner"))
            val refusal = assertFailsWith<MembershipError> { engine.leaveList(owned.id) }
            assertEquals("You're the only one on this list. Stop sharing or delete it instead.", refusal.text(null, trip = false))
            // The members were read again after the refusal (the scripted refusal fails that read too, quietly); never retried.
            assertEquals(listOf("leaveRpc", "membersState"), backend.requests())
            assertEquals(ShareRole.OWNER, store.lists.getValue(owned.id).shareRole)
        }

    @Test
    fun transferMakesMeEditorAndStopsOwnerOnlyColumns() =
        runTest {
            val root =
                ClearList(name = "Italy", layout = TripLayout.ITINERARY).copy(
                    isSharedRemotely = true,
                    sharedAccountScope = me,
                    shareRole = ShareRole.OWNER,
                    shareOwnerId = me,
                )
            store.put(root, milk)
            val engine = started()
            // An unsent tree-shaping edit (the layout) beside an unsent name edit, queued while offline.
            engine.metadataJournal.adopt(SyncedListMetadata.from(root), root.id)
            backend.offline = true
            val shaped = root.copy(name = "Italy 2027", layout = null)
            store.put(shaped)
            engine.pushListMetadata(shaped)
            advanceTimeBy(401)
            backend.offline = false
            assertTrue(engine.metadataJournal.pending.containsKey(root.id.toString()))

            backend.membersState =
                stateOf(root, ada, "editor", null, true, entry(ada, "owner", "Ada"), entry(me, "editor", "Sam", admin = true))
            engine.transferOwnership(ada, root.id)

            assertEquals(listOf("transfer:$ada"), backend.requests())
            val after = store.lists.getValue(root.id)
            assertEquals(ShareRole.EDITOR, after.shareRole)
            assertEquals(ada, after.shareOwnerId)
            // The queued structure group is dropped: the name still goes, and no structure column with it.
            backend.calls.clear()
            engine.flushQueues()
            runCurrent()
            val patch = backend.metadataPatches.single().second
            assertEquals(setOf("name"), patch.keys)
            // Item edits are kept.
            assertEquals("Milk", store.item(milk.id)?.name)
            assertEquals(
                listOf(ada, me),
                engine.members.value
                    .getValue(root.id)
                    .map { it.userId },
            )
        }

    @Test
    fun becomingOwnerFromMembersRefreshSeedsBaselines() =
        runTest {
            val viewing = list(ShareRole.VIEWER)
            store.put(viewing, milk)
            val engine = started()
            backend.membersState =
                stateOf(viewing, me, "owner", ada, false, entry(me, "owner", "Sam"), entry(ada, "editor", "Ada"))
            engine.refreshMembers(viewing.id)
            val owned = store.lists.getValue(viewing.id)
            assertEquals(ShareRole.OWNER, owned.shareRole)
            assertEquals(me, owned.shareOwnerId)

            // The first edit as the new owner sends only itself: the baselines were seeded, and the tree isn't uploaded again.
            backend.calls.clear()
            val edited = milk.copy(quantity = 2.0)
            store.put(owned, edited)
            engine.itemEdited(edited, owned)
            advanceTimeBy(401)
            assertEquals(listOf(Json.parseToJsonElement("""{"quantity":2.0}""")), backend.patches.map { it.second })
            assertTrue(backend.upserted.isEmpty())
        }

    @Test
    fun emptyListGetRevokesEvenACachedOwner() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            val engine = started()
            engine.reconcile(owned.id)
            assertEquals(ShareRole.REVOKED, store.lists.getValue(owned.id).shareRole)
        }

    @Test
    fun missingOwnMembershipWithAnotherOwnerRevokes() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            // The owner left on another device: the list now names Ada, and this account is on no row of it.
            backend.remoteLists[owned.id] = serverRow(owned, ada)
            val engine = started(present = false)
            backend.members = listOf(row(owned, ada, "owner"), row(owned, olive, "editor"))
            engine.refreshMembers(owned.id)
            assertEquals(ShareRole.REVOKED, store.lists.getValue(owned.id).shareRole)
        }

    // iOS 2145652ce: a list held only through its group has no `list_shares` row of its own to lose.
    @Test
    fun aListHeldOnlyThroughItsGroupIsNotRevokedForLackingItsOwnRow() =
        runTest {
            val group =
                ClearList(
                    name = "Holiday",
                    layout = com.mwbm.clearlist.core.model.GroupLayout.GROUP,
                    isSharedRemotely = true,
                    sharedAccountScope = me,
                    shareRole = ShareRole.EDITOR,
                    shareOwnerId = olive,
                )
            val inGroup = list(ShareRole.EDITOR).copy(groupId = group.id)
            val loose = list(ShareRole.EDITOR)
            store.put(group)
            store.put(inGroup, milk)
            store.put(loose, milk)
            for (present in listOf(false, true)) {
                val engine = started(present = present)
                // With the RPCs the server refuses a read of a list this account holds only through its group.
                backend.membershipRefusal = MembershipError(MembershipError.Reason.FORBIDDEN, 403, "42501", "forbidden")
                // The members of the list: its owner and another member, and not this account (it holds the list through the group).
                backend.members = listOf(row(inGroup, olive, "owner"), row(inGroup, ada, "editor"))
                backend.remoteLists[inGroup.id] = serverRow(inGroup, olive)
                engine.refreshMembers(inGroup.id)
                assertEquals(ShareRole.EDITOR, store.lists.getValue(inGroup.id).shareRole, "present=$present: kept")

                // The same absence on a list outside any group is a removal.
                backend.members = listOf(row(loose, olive, "owner"), row(loose, ada, "editor"))
                backend.remoteLists[loose.id] = serverRow(loose, olive)
                engine.refreshMembers(loose.id)
                assertEquals(ShareRole.REVOKED, store.lists.getValue(loose.id).shareRole, "present=$present: revoked")
                store.put(store.lists.getValue(loose.id).copy(shareRole = ShareRole.EDITOR))
            }

            // Once the group itself is revoked, the list is no longer held through it.
            store.put(store.lists.getValue(group.id).copy(shareRole = ShareRole.REVOKED))
            val engine = started(present = false)
            backend.members = listOf(row(inGroup, olive, "owner"))
            engine.refreshMembers(inGroup.id)
            assertEquals(ShareRole.REVOKED, store.lists.getValue(inGroup.id).shareRole)
        }

    @Test
    fun forbiddenOnTheRpcPathRevokesToo() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            backend.remoteLists[owned.id] = serverRow(owned, ada)
            val engine = started()
            // `403 forbidden`: this account is not on the list any more.
            backend.membershipRefusal = MembershipError(MembershipError.Reason.FORBIDDEN, 403, "42501", "forbidden")
            engine.refreshMembers(owned.id)
            assertEquals(ShareRole.REVOKED, store.lists.getValue(owned.id).shareRole)
        }

    @Test
    fun legacyOwnerWithoutMembershipRowIsNotRevoked() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            // A list made on the website: its row names this account, though no `list_shares` row exists.
            backend.remoteLists[owned.id] = serverRow(owned, me)
            val engine = started(present = false)
            backend.members = emptyList()
            engine.refreshMembers(owned.id)
            engine.reconcile(owned.id)
            assertEquals(ShareRole.OWNER, store.lists.getValue(owned.id).shareRole)
        }

    @Test
    fun roleChangeAndRemovalUseRpcsAndApplyTheReply() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            val engine = started()
            val reply = stateOf(owned, me, "owner", ada, false, entry(me, "owner", "Sam"), entry(ada, "viewer", "Ada"))
            backend.membersState = reply
            engine.updateRole(row(owned, ada, "editor"), InviteRole.VIEWER, owned.id)
            assertEquals(listOf("setRole:$ada:viewer"), backend.requests())
            assertEquals(
                listOf("owner", "viewer"),
                engine.members.value
                    .getValue(owned.id)
                    .map { it.role },
            )
            assertEquals(reply, engine.membersState.value.getValue(owned.id))

            backend.calls.clear()
            val after = stateOf(owned, me, "owner", null, false, entry(me, "owner", "Sam"))
            backend.membersState = after
            engine.removeMember(row(owned, ada, "viewer"), owned.id)
            assertEquals(listOf("remove:$ada"), backend.requests())
            assertEquals(
                listOf(me),
                engine.members.value
                    .getValue(owned.id)
                    .map { it.userId },
            )
        }

    @Test
    fun withoutTheRpcsRoleChangeAndRemovalKeepTheOwnerOnlyPaths() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            val engine = started(present = false)
            backend.members = listOf(row(owned, me, "owner"))
            engine.updateRole(row(owned, ada, "editor"), InviteRole.VIEWER, owned.id)
            engine.removeMember(row(owned, ada, "viewer"), owned.id)
            assertEquals(listOf("role:viewer", "members", "removeMember", "members"), backend.requests())
            assertTrue(engine.membersState.value.isEmpty())
        }

    @Test
    fun aRefusedChangeReadsTheMembersAgainAndIsNeverRetried() =
        runTest {
            val joined = list(ShareRole.EDITOR)
            store.put(joined, milk)
            val engine = started()
            backend.membershipRefusal = MembershipError(MembershipError.Reason.NOT_ADMIN, 403, "42501", "not_admin")
            assertFailsWith<MembershipError> { engine.updateRole(row(joined, ada, "editor"), InviteRole.VIEWER, joined.id) }
            assertEquals(listOf("setRole:$ada:viewer", "membersState"), backend.requests())
        }

    @Test
    fun theProbeIsAskedOncePerSessionAndAgainAfterAnInconclusiveAnswer() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            backend.members = listOf(row(owned, me, "owner"))
            val engine = started(present = null)
            engine.refreshMembers(owned.id)
            assertNull(engine.membershipAvailable.value)
            backend.membershipPresent = false
            engine.refreshMembers(owned.id)
            assertEquals(false, engine.membershipAvailable.value)
            engine.refreshMembers(owned.id)
            assertEquals(2, backend.membershipProbes)
            assertFalse(engine.membersState.value.containsKey(owned.id))
        }

    @Test
    fun aNewOwnerOnTheListRowReadsTheMembersAgain() =
        runTest {
            val owned = list(ShareRole.OWNER)
            store.put(owned, milk)
            backend.remoteLists[owned.id] = serverRow(owned, ada)
            val engine = started()
            backend.membersState =
                stateOf(owned, ada, "editor", null, false, entry(ada, "owner", "Ada"), entry(me, "editor", "Sam"))
            // A pull of the list's row (a reconcile, a realtime UPDATE) shows `user_id` moved: the members are read, which brings the role.
            engine.reconcile(owned.id)
            assertEquals(ShareRole.EDITOR, store.lists.getValue(owned.id).shareRole)
            assertEquals(ada, store.lists.getValue(owned.id).shareOwnerId)
        }
}
