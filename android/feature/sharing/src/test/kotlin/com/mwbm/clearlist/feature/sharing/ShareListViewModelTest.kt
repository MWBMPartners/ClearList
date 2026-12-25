package com.mwbm.clearlist.feature.sharing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InviteSharing
import com.mwbm.clearlist.core.data.SharedListError
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripAiCache
import com.mwbm.clearlist.core.data.TripAiStore
import com.mwbm.clearlist.core.data.WatchCodeResult
import com.mwbm.clearlist.core.data.WatchCodes
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.MembershipRules
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembersStateMember
import com.mwbm.clearlist.core.network.MembershipError
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.network.TripAiClient
import com.mwbm.clearlist.core.network.TripAiConsent
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiWire
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory

/**
 * Share List's view model over the real Room store and sync engine (J1d's flows), against the engine's scripted server,
 * everything on the test scheduler: sharing a list (after the name prompt), loading members, activity and links, invite
 * links made, sent and revoked, roles changed, members removed, Stop Sharing (the sheet follows the list to its new id)
 * and leaving, each failure in iOS's words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ShareListViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val tokens = InMemoryInviteTokenStore()
    private val outgoing = OutgoingShare()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val t0 = Instant.parse("2026-10-28T09:00:00Z")

    private val party = ClearList(id = testId(1), name = "Party", listType = ListType.GENERAL, createdAt = t0, updatedAt = t0)
    private val owned =
        party.copy(
            isSharedRemotely = true,
            sharedAccountScope = account,
            shareRole = ShareRole.OWNER,
            shareOwnerId = account,
        )
    private val joined =
        party.copy(
            isSharedRemotely = true,
            sharedAccountScope = account,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = "owner",
        )
    private val milk = ListItem(id = testId(10), name = "Milk", createdAt = t0)
    private val cake = ListItem(id = testId(11), name = "Cake", createdAt = t0)
    private val me = ListShareMember("m-1", party.id.toString(), account, "owner", "Sam")
    private val alex = ListShareMember("m-2", party.id.toString(), "00000000-0000-4000-8000-0000000000bb", "editor", "Alex")
    private val invite = ShareInvite("inv-1", party.id.toString(), "editor", "2026-11-04T09:00:00+00:00")

    /** "Code for a Watch" as a test scripts it: the app's switch, and what the server answers. */
    private class FakeWatchCodes(
        override var isOn: Boolean = true,
        var answer: WatchCodeResult = WatchCodeResult.Made("ABCDE-FGHJK", Instant.parse("2026-10-28T09:15:00Z")),
    ) : WatchCodes {
        val asked = mutableListOf<UUID>()

        override suspend fun create(inviteId: UUID): WatchCodeResult {
            asked += inviteId
            return answer
        }
    }

    private val watchCodes = FakeWatchCodes()
    private val inviteId = "00000000-0000-4000-8000-0000000000e1"

    private class Sheet(
        val vm: ShareListViewModel,
        val store: RoomListStore,
        val engine: SharedListSyncEngine,
        val ai: TripAiStore,
    ) {
        val state: ShareListState get() = vm.state.value
    }

    private val cacheDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        cacheDirs.forEach { it.deleteRecursively() }
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.sheet(
        list: ClearList = party,
        items: List<ListItem> = listOf(milk, cake),
        signedIn: Boolean = true,
        transport: HttpTransport = HttpTransport { _, _ -> HttpResponse(500, "") },
    ): Sheet {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        // An owner is on their own list: with no row of theirs a read of the members is a revocation (membership succession), so
        // the scripted server holds theirs unless a test says otherwise.
        if ((list.shareRole == ShareRole.OWNER || !list.isSharedRemotely) && backend.members.isEmpty()) backend.members = listOf(me)
        if (list.shareRole == ShareRole.OWNER) {
            backend.remoteLists.putIfAbsent(
                list.id,
                RemoteList(
                    list.id.toString(),
                    account,
                    list.name,
                    list.emoji,
                    list.listType.raw,
                    list.accentColorHex,
                    updatedAt = "2026-10-28T09:00:00+00:00",
                    layout = list.layout,
                ),
            )
        }
        val db =
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
                .also { opened += it }
        val store = RoomListStore(db)
        store.insertList(list, items)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                transport,
                InMemorySessionStore(if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase()) else null),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        runCurrent()
        backend.calls.clear()
        // The trip's AI planning (AI trips A3): over the same scripted transport, its cache in a folder of its own.
        val directory = File(createTempDirectory("trip-ai").toFile(), "trip-ai").also { cacheDirs += it.parentFile }
        val config = SupabaseConfig("https://example.invalid", "anon")
        val ai =
            TripAiStore(
                auth,
                TripAiClient(SupabaseRest(config, auth, tokens)),
                backgroundScope,
                TripAiCache(directory),
                InMemoryPreferenceStore(),
            )
        val vm =
            ShareListViewModel(
                list.id,
                store,
                engine,
                auth,
                InMemoryPreferenceStore(),
                InviteSharing(tokens, outgoing, backgroundScope),
                ai,
                watchCodes,
            )
        runCurrent()
        return Sheet(vm, store, engine, ai)
    }

    // Share on a list in a group (iOS `ShareEntrySheet`, ViewsGroupPage.swift): the group, or this list only?

    private val holiday = ClearList(id = testId(2), name = "Holiday", layout = GroupLayout.GROUP, createdAt = t0, updatedAt = t0)

    private suspend fun TestScope.entryFor(
        list: ClearList,
        group: ClearList?,
    ): ShareEntry? {
        val sheet = sheet(list)
        group?.let { sheet.store.insertList(it, emptyList()) }
        runCurrent()
        return sheet.vm.entry.value
    }

    @Test
    fun `a list in a group you own asks which to share`() =
        runTest {
            val entry = entryFor(party.copy(groupId = holiday.id), holiday)
            assertEquals(ShareEntry(ShareGroupChoice(holiday.id, "Holiday", "Party")), entry)
        }

    @Test
    fun `a list in someone else's shared group goes straight to the list`() =
        runTest {
            val theirs =
                holiday.copy(isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.EDITOR, shareOwnerId = "owner")
            assertEquals(ShareEntry(), entryFor(party.copy(groupId = holiday.id), theirs))
        }

    @Test
    fun `a list outside a group, or whose group you can't read, asks nothing`() =
        runTest {
            assertEquals(ShareEntry(), entryFor(party, holiday))
            assertEquals(ShareEntry(), entryFor(party.copy(groupId = testId(3)), null))
        }

    @Test
    fun `signed out, the sheet offers sign-in and loads nothing`() =
        runTest {
            val sheet = sheet(owned, signedIn = false)
            assertTrue(sheet.state.loaded)
            assertFalse(sheet.state.isSignedIn)
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `a personal list is shared for the role chosen, and its first link shows at once`() =
        runTest {
            backend.members = listOf(me)
            tokens.save("0123456789abcdef0123456789abcdef", "inv-1")
            val sheet = sheet()
            assertFalse(sheet.state.isShared)
            assertTrue(sheet.state.isOwner)
            assertEquals(2, sheet.state.itemCount)
            assertEquals(InviteRole.EDITOR, sheet.state.newInviteRole)

            sheet.vm.setNewInviteRole(InviteRole.VIEWER)
            // Held at the items' upload: Share This List shows its spinner meanwhile.
            val upload = CompletableDeferred<Unit>()
            backend.upsertGate = upload
            sheet.vm.share()
            runCurrent()
            assertTrue(sheet.state.isWorking)
            upload.complete(Unit)
            runCurrent()
            assertFalse(sheet.state.isWorking)
            // "listRows": what the server already holds of it (the personal backup's copy) is tidied before anyone can join.
            assertEquals(listOf("listRows", "listRow", "owner", "upsert", "invite", "members"), backend.requests())
            assertTrue(sheet.state.isShared)
            assertEquals(ShareRole.OWNER, sheet.state.list!!.shareRole)
            val row = sheet.state.invites.single()
            assertEquals("viewer", row.invite.role)
            assertTrue(row.isViewOnly)
            assertEquals("https://clearl1st.mwbm.io/join?token=0123456789abcdef0123456789abcdef", row.link)
            assertEquals(Instant.parse("2026-11-03T12:00:00Z"), row.expiresAt)
            assertEquals(listOf(me), sheet.state.members)
            assertNull(sheet.state.alert)
        }

    @Test
    fun `a nameless account is asked for its name before the list is shared`() =
        runTest {
            backend.displayName = null
            val sheet = sheet()
            sheet.vm.share()
            runCurrent()
            assertNotNull(sheet.vm.namePrompter.prompt.value)
            assertTrue(backend.requests().isEmpty())
            sheet.vm.namePrompter.save("Sam")
            runCurrent()
            sheet.vm.namePrompter.dismissed()
            runCurrent()
            assertEquals(listOf("setName", "listRows", "listRow", "owner", "upsert", "invite", "members"), backend.requests())
            assertEquals(listOf(party.id to "Sam"), backend.owners)
        }

    @Test
    fun `a share that fails says why, in iOS's words`() =
        runTest {
            val sheet = sheet()
            backend.failAt = "owner"
            sheet.vm.share()
            runCurrent()
            assertEquals(SharingAlert(ErrorText.CONNECTION, step = SharingStep.SHARE), sheet.state.alert)
            assertFalse(sheet.state.isWorking)
            sheet.vm.dismissAlert()
            runCurrent()
            assertNull(sheet.state.alert)
        }

    @Test
    fun `a shared list's members, activity and links load as it shows, its channel held until the sheet goes`() =
        runTest {
            backend.members = listOf(me, alex)
            backend.activityRows = listOf(row("a1", "added"), row("a2", "checked"), row("a3", "joined"), row("a4", "left"))
            backend.invite = invite
            val sheet = sheet(owned)
            assertEquals(
                listOf("members", "activity", "invites"),
                backend
                    .requests()
                    .filter {
                        it in setOf("members", "activity", "invites")
                    }.distinct(),
            )
            assertEquals(listOf(me, alex), sheet.state.members)
            assertEquals(ShareListState.RECENT_ACTIVITY, sheet.state.recentActivity.size)
            assertEquals(listOf(invite.id), sheet.state.invites.map { it.invite.id })
            // Made on another device: no link here.
            assertNull(
                sheet.state.invites
                    .single()
                    .link,
            )
            assertTrue(sheet.state.isMe(me))
            assertFalse(sheet.state.isMe(alex))
        }

    @Test
    fun `a member sees no invite links, and members that can't load offer Try Again`() =
        runTest {
            backend.members = listOf(me.copy(role = "owner", userId = "owner"), alex.copy(userId = account, role = "editor"))
            val sheet = sheet(joined)
            assertFalse(sheet.state.isOwner)
            assertFalse("invites" in backend.requests())

            backend.offline = true
            sheet.vm.retry()
            runCurrent()
            assertTrue(sheet.state.loadFailed)
            backend.offline = false
            sheet.vm.retry()
            runCurrent()
            assertFalse(sheet.state.loadFailed)
        }

    @Test
    fun `a new invite link goes at the top, once, and a revoked one goes`() =
        runTest {
            backend.invite = invite
            val sheet = sheet(owned)
            backend.calls.clear()
            backend.invite = invite.copy(id = "inv-2")
            sheet.vm.createInvite(InviteRole.VIEWER)
            runCurrent()
            assertEquals(listOf("invite"), backend.requests())
            assertEquals(listOf("inv-2", "inv-1"), sheet.state.invites.map { it.invite.id })
            assertEquals(
                "viewer",
                sheet.state.invites
                    .first()
                    .invite.role,
            )
            assertFalse(sheet.state.isWorking)

            sheet.vm.revoke(
                sheet.state.invites
                    .first()
                    .invite,
            )
            runCurrent()
            assertEquals(listOf("inv-1"), sheet.state.invites.map { it.invite.id })
            assertTrue("revoke" in backend.requests())
        }

    // "Code for a Watch" (docs/widgets/DESIGN.md §8.6; API_CONTRACT §3.43)

    @Test
    fun `Code for a Watch asks for a code for the newest link and shows it, forgetting it when the dialog closes`() =
        runTest {
            backend.invite = invite.copy(id = inviteId)
            val sheet = sheet(owned)
            assertTrue(sheet.state.watchCode.available)
            assertNull(sheet.state.watchCode.code)
            sheet.vm.makeWatchCode()
            runCurrent()
            assertEquals(listOf(UUID.fromString(inviteId)), watchCodes.asked)
            assertEquals("ABCDE-FGHJK", sheet.state.watchCode.code)
            assertEquals(Instant.parse("2026-10-28T09:15:00Z"), sheet.state.watchCode.expiresAt)
            assertFalse(sheet.state.watchCode.working)
            assertNull(sheet.state.alert)
            sheet.vm.dismissWatchCode()
            runCurrent()
            assertNull(sheet.state.watchCode.code)
            assertTrue(sheet.state.watchCode.available)
        }

    @Test
    fun `with the app's switch off Code for a Watch is not offered and asks nothing`() =
        runTest {
            watchCodes.isOn = false
            backend.invite = invite.copy(id = inviteId)
            val sheet = sheet(owned)
            assertFalse(sheet.state.watchCode.available)
            sheet.vm.makeWatchCode()
            runCurrent()
            assertTrue(watchCodes.asked.isEmpty())
        }

    @Test
    fun `a member never has Code for a Watch`() =
        runTest {
            backend.members = listOf(me.copy(role = "owner", userId = "owner"), alex.copy(userId = account, role = "editor"))
            assertFalse(sheet(joined).state.watchCode.available)
        }

    @Test
    fun `when the server's switch is off the row goes and nothing is said`() =
        runTest {
            watchCodes.answer = WatchCodeResult.Off
            backend.invite = invite.copy(id = inviteId)
            val sheet = sheet(owned)
            sheet.vm.makeWatchCode()
            runCurrent()
            assertFalse(sheet.state.watchCode.available)
            assertNull(sheet.state.watchCode.code)
            assertNull(sheet.state.alert)
        }

    @Test
    fun `a link that no longer works says so, and any other failure is told in the server's words`() =
        runTest {
            watchCodes.answer = WatchCodeResult.InviteUnusable
            backend.invite = invite.copy(id = inviteId)
            val sheet = sheet(owned)
            sheet.vm.makeWatchCode()
            runCurrent()
            assertEquals(SharingStep.WATCH_CODE, sheet.state.alert?.step)
            assertEquals("This invite link no longer works. Make a new link, then try again.", sheet.state.alert?.message)
            assertTrue("A fresh link makes a fresh code", sheet.state.watchCode.available)
            sheet.vm.dismissAlert()
            watchCodes.answer = WatchCodeResult.Failed(java.io.IOException("offline"))
            sheet.vm.makeWatchCode()
            runCurrent()
            assertEquals(SharingStep.WATCH_CODE, sheet.state.alert?.step)
            assertNull(sheet.state.watchCode.code)
        }

    /** F3 §5: a link just made is offered to the share sheet once; its row stays for sending again. */
    @Test
    fun `a link just made goes to the share sheet once, from Share This List and from New Invite Link`() =
        runTest {
            backend.members = listOf(me)
            tokens.save("0123456789abcdef0123456789abcdef", "inv-1")
            val sheet = sheet()
            assertNull(sheet.state.toSend)
            sheet.vm.share()
            runCurrent()
            val first = sheet.state.toSend
            assertEquals("inv-1", first?.invite?.id)
            assertEquals("https://clearl1st.mwbm.io/join?token=0123456789abcdef0123456789abcdef", sheet.state.toSend?.link)
            sheet.vm.sendTaken()
            runCurrent()
            assertNull(sheet.state.toSend)
            assertEquals(listOf("inv-1"), sheet.state.invites.map { it.invite.id })

            backend.invite = invite.copy(id = "inv-2")
            sheet.vm.createInvite(InviteRole.EDITOR)
            runCurrent()
            val second = sheet.state.toSend
            assertEquals("inv-2", second?.invite?.id)
            sheet.vm.sendTaken()
            runCurrent()
            assertNull(sheet.state.toSend)
            assertEquals(listOf("inv-2", "inv-1"), sheet.state.invites.map { it.invite.id })
        }

    @Test
    fun `a revoke that fails keeps the link and says it may still work`() =
        runTest {
            backend.invite = invite
            val sheet = sheet(owned)
            backend.failAt = "revoke"
            sheet.vm.revoke(invite)
            runCurrent()
            assertEquals(
                SharingAlert(ErrorText.CONNECTION, revokeFailed = true, step = SharingStep.REVOKE_LINK),
                sheet.state.alert,
            )
            assertEquals(listOf("inv-1"), sheet.state.invites.map { it.invite.id })
        }

    @Test
    fun `sending a link holds its token back from joining until shortly after the share sheet closes`() =
        runTest {
            tokens.save("abc123", "inv-1")
            backend.invite = invite
            val sheet = sheet(owned)
            val prepared = checkNotNull(sheet.vm.send(sheet.state.invites.single(), "Tap to join Party on ClearList:"))
            assertEquals("Tap to join Party on ClearList:\nhttps://clearl1st.mwbm.io/join?token=abc123", prepared.text)
            assertTrue(outgoing.isSuppressed("abc123"))
            sheet.vm.sendFinished(prepared)
            advanceTimeBy(OutgoingShare.RELEASE_DELAY.inWholeMilliseconds + 1)
            runCurrent()
            assertFalse(outgoing.isSuppressed("abc123"))
        }

    @Test
    fun `the owner changes a member's role and removes them, the members refreshed after each`() =
        runTest {
            backend.members = listOf(me, alex)
            val sheet = sheet(owned)
            backend.calls.clear()
            sheet.vm.setRole(alex, InviteRole.VIEWER)
            runCurrent()
            assertEquals(listOf("role:viewer", "members"), backend.requests())
            backend.calls.clear()
            backend.members = listOf(me)
            sheet.vm.remove(alex)
            runCurrent()
            assertEquals(listOf("removeMember", "members"), backend.requests())
            assertEquals(listOf(me), sheet.state.members)
        }

    @Test
    fun `Stop Sharing re-keys the list and the sheet follows it, then closes with the list still here`() =
        runTest {
            val sheet = sheet(owned)
            backend.calls.clear()
            sheet.vm.stopSharing()
            runCurrent()
            assertEquals(listOf("unshare"), backend.requests())
            assertEquals(ShareListClose.DONE, sheet.state.close)
            assertFalse(sheet.state.isGone)
            val list = checkNotNull(sheet.state.list)
            assertEquals(sheet.engine.rekeyedId(owned.id), list.id)
            assertFalse(list.isSharedRemotely)
            assertEquals(2, sheet.state.itemCount)
        }

    @Test
    fun `a Stop Sharing that fails changes nothing and says so`() =
        runTest {
            val sheet = sheet(owned)
            backend.failAt = "unshare"
            sheet.vm.stopSharing()
            runCurrent()
            assertEquals(
                SharingAlert(SharedListError.StopSharingFailed().message!!, step = SharingStep.STOP_SHARING),
                sheet.state.alert,
            )
            assertNull(sheet.state.close)
            assertEquals(owned.id, sheet.state.list!!.id)
            assertTrue(sheet.state.isShared)
        }

    @Test
    fun `leaving takes the list off this device and closes the sheet and its screen`() =
        runTest {
            val sheet = sheet(joined)
            backend.calls.clear()
            sheet.vm.leave()
            runCurrent()
            assertEquals(listOf("leave"), backend.requests())
            assertEquals(ShareListClose.LEFT, sheet.state.close)
            assertTrue(sheet.state.isGone)
        }

    @Test
    fun `a list deleted elsewhere is gone`() =
        runTest {
            val sheet = sheet()
            sheet.store.edit(party.key) { deleteList() }
            runCurrent()
            assertTrue(sheet.state.isGone)
            assertNull(sheet.state.close)
        }

    // Trip admins and AI planning privacy (AI trips A3; iOS ShareListSheet.applyAdminChange and privacySection)

    private val sam = "00000000-0000-4000-8000-0000000000cc"
    private val trip = owned.copy(layout = com.mwbm.clearlist.core.model.TripLayout.ITINERARY)

    /** The server of a trip's AI planning: the state it holds and what each call answers; every call is logged. */
    private inner class AiServer(
        var state: TripAiState,
    ) : HttpTransport {
        val paths = mutableListOf<String>()
        var admin: Pair<Int, String> =
            200 to """{"tripId":"${trip.id}","adminIds":["$sam"],"memberRole":"editor"}"""
        var revoke: Pair<Int, String> = 200 to """{"revoked":true}"""

        override suspend fun send(
            request: okhttp3.Request,
            timeout: kotlin.time.Duration,
        ): HttpResponse {
            val path = request.url.encodedPath
            val body = request.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            paths += path
            val answer =
                when {
                    path == TripAiWire.STATE_PATH && TripAiWire.ZERO_ID in body -> 200 to state.toJson().toString()
                    path == TripAiWire.STATE_PATH -> 200 to state.toJson().toString()
                    path == TripAiWire.ADMIN_PATH -> admin
                    path == TripAiWire.REVOKE_PATH -> revoke
                    else -> 500 to ""
                }
            return HttpResponse(answer.first, answer.second)
        }
    }

    private fun aiState(
        admins: List<java.util.UUID> = emptyList(),
        always: Boolean = false,
        available: Boolean = true,
    ) = TripAiState(
        tripId = trip.id,
        mode = TripAiMode.SHARED,
        available = available,
        ownerId = java.util.UUID.fromString(account),
        adminIds = admins,
        memberCount = 3,
        consent = TripAiConsent(always, if (always) t0 else null),
        serverTime = t0,
    )

    @Test
    fun `making a member a trip admin sends it and reads the members again`() =
        runTest {
            val server = AiServer(aiState())
            backend.members = listOf(me, alex.copy(userId = sam))
            val sheet = sheet(trip, transport = server)
            runCurrent()
            assertTrue(sheet.state.ai.showsAdmins)
            val member = sheet.state.members.last()
            backend.calls.clear()
            sheet.vm.setAdmin(member, true)
            runCurrent()
            assertEquals(1, server.paths.count { it == TripAiWire.ADMIN_PATH })
            assertEquals(listOf("members"), backend.requests().filter { it == "members" })
            assertNull(sheet.state.alert)
        }

    @Test
    fun `a refused admin change says why`() =
        runTest {
            val server = AiServer(aiState())
            server.admin = 403 to """{"code":"42501","message":"Only trip admins can do this","hint":"forbidden"}"""
            backend.members = listOf(me, alex.copy(userId = sam))
            val sheet = sheet(trip, transport = server)
            runCurrent()
            sheet.vm.setAdmin(sheet.state.members.last(), true)
            runCurrent()
            assertEquals(SharingAlert("Only trip admins can do this.", step = SharingStep.CHANGE_ADMIN), sheet.state.alert)
        }

    @Test
    fun `revoking AI planning permission asks the server and shows the privacy row only while it is always`() =
        runTest {
            val server = AiServer(aiState(always = true))
            backend.members = listOf(me)
            val sheet = sheet(trip, transport = server)
            runCurrent()
            assertTrue(sheet.state.ai.showsPrivacy)
            server.state = aiState(always = false).copy(serverTime = t0.plusSeconds(5))
            sheet.vm.revokeAiPlanning()
            runCurrent()
            assertEquals(1, server.paths.count { it == TripAiWire.REVOKE_PATH })
            assertFalse(sheet.state.ai.showsPrivacy)
        }

    @Test
    fun `a plain list shows no admin rows`() =
        runTest {
            backend.members = listOf(me)
            val sheet = sheet(owned)
            runCurrent()
            assertFalse(sheet.state.ai.showsAdmins)
        }

    // Membership authority, leaving, transfer and succession (client spec §3, §4, §7)

    private val ada = "00000000-0000-4000-8000-0000000000dd"

    private fun membersState(
        myRole: String,
        owner: String,
        successor: String?,
        vararg people: Pair<String, String>,
    ) = MembersState(
        listId = party.id,
        ownerId = UUID.fromString(owner),
        isTrip = false,
        myRole = myRole,
        canManageMembers = myRole == "owner",
        canManageAdmins = false,
        canTransfer = myRole == "owner",
        successorId = successor?.let(UUID::fromString),
        members = people.map { (id, role) -> MembersStateMember(id, role, "name-$id", "2026-01-01T00:00:00Z", false) },
    )

    @Test
    fun `newOwnerDropsCachedInviteLinks`() =
        runTest {
            tokens.save("0123456789abcdef0123456789abcdef", "inv-1")
            backend.invite = invite
            backend.membershipPresent = true
            backend.membersState = membersState("owner", account, ada, account to "owner", ada to "editor")
            val sheet = sheet(owned)
            assertEquals(listOf("inv-1"), sheet.state.invites.map { it.invite.id })
            assertNotNull(tokens.token("inv-1"))
            // Ada became the owner (a transfer elsewhere, a succession): this account is an editor, and the server revoked the links.
            backend.membersState = membersState("editor", ada, null, account to "editor", ada to "owner")
            sheet.engine.refreshMembers(owned.id)
            runCurrent()
            assertEquals(ShareRole.EDITOR, sheet.state.list!!.shareRole)
            assertTrue(sheet.state.invites.isEmpty())
            assertNull(tokens.token("inv-1"))
        }

    @Test
    fun `a transfer makes this person an editor, forgets the links and reads the trip's AI state again`() =
        runTest {
            tokens.save("0123456789abcdef0123456789abcdef", "inv-1")
            backend.invite = invite
            backend.membershipPresent = true
            backend.membersState = membersState("owner", account, ada, account to "owner", ada to "editor")
            val sheet = sheet(owned)
            backend.calls.clear()
            backend.membersState = membersState("editor", ada, null, account to "editor", ada to "owner")
            sheet.vm.transfer(sheet.state.members.first { it.userId == ada })
            runCurrent()
            assertEquals(listOf("transfer:$ada"), backend.requests())
            assertNull(sheet.state.alert)
            assertFalse(sheet.state.isOwner)
            assertTrue(sheet.state.invites.isEmpty())
            assertNull(tokens.token("inv-1"))
        }

    @Test
    fun `a refused change says why in the server's words and reads the members again`() =
        runTest {
            backend.membershipPresent = true
            backend.membersState = membersState("owner", account, ada, account to "owner", ada to "editor")
            val sheet = sheet(owned)
            backend.calls.clear()
            backend.membershipRefusal = MembershipError(MembershipError.Reason.NOT_MEMBER, 400, "23514", "not_member")
            sheet.vm.setRole(sheet.state.members.first { it.userId == ada }, InviteRole.VIEWER)
            runCurrent()
            assertEquals(SharingAlert("name-$ada isn't on this list any more.", step = SharingStep.CHANGE_ROLE), sheet.state.alert)
            assertEquals(listOf("setRole:$ada:viewer", "membersState"), backend.requests().take(2))
            sheet.vm.dismissAlert()
            // A refusal that says nothing (the list is gone from this account) shows no alert.
            backend.membershipRefusal = MembershipError(MembershipError.Reason.FORBIDDEN, 403, "42501", "forbidden")
            sheet.vm.setRole(sheet.state.members.first { it.userId == ada }, InviteRole.EDITOR)
            runCurrent()
            assertNull(sheet.state.alert)
        }

    @Test
    fun `a transfer refused for a list in a group says to do it on the group`() =
        runTest {
            backend.membershipPresent = true
            backend.membersState = membersState("owner", account, ada, account to "owner", ada to "editor")
            val sheet = sheet(owned)
            backend.membershipRefusal = MembershipError(MembershipError.Reason.IN_GROUP, 400, "23514", "in_group")
            sheet.vm.transfer(sheet.state.members.first { it.userId == ada })
            runCurrent()
            assertEquals(
                SharingAlert("This list is in a folder. Transfer the folder instead.", step = SharingStep.IN_GROUP),
                sheet.state.alert,
            )
        }

    @Test
    fun `the last person leaving is asked to delete, by the rule or the server's refusal, and deletes`() =
        runTest {
            backend.membershipPresent = true
            backend.membersState = membersState("owner", account, null, account to "owner")
            val sheet = sheet(owned)
            assertEquals(MembershipRules.Leave.DeletesList, sheet.state.leave)
            // A server that still answers `sole_member` to a leave the sheet allowed: the same question, never an alert.
            backend.membershipRefusal = MembershipError(MembershipError.Reason.SOLE_MEMBER, 400, "23514", "sole_member")
            sheet.vm.leave()
            runCurrent()
            assertTrue(sheet.state.soleMemberRefused)
            assertNull(sheet.state.alert)
            sheet.vm.dismissDeletePrompt()
            runCurrent()
            assertFalse(sheet.state.soleMemberRefused)

            backend.membershipRefusal = null
            backend.calls.clear()
            sheet.vm.deleteList()
            runCurrent()
            assertEquals(listOf("unshare", "softDeleteList"), backend.requests())
            assertEquals(ShareListClose.LEFT, sheet.state.close)
        }

    private fun row(
        id: String,
        action: String,
    ) = ListActivityRow(id, "u", "Alex", action, "Milk", "🥛", "2026-10-28T08:00:00+00:00")
}
