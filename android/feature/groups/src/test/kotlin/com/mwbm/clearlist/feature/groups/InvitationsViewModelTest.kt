package com.mwbm.clearlist.feature.groups

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppLinkRouter
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.InviteRedemption
import com.mwbm.clearlist.core.data.JoinNotice
import com.mwbm.clearlist.core.data.LinkListNames
import com.mwbm.clearlist.core.data.PendingLinkAction
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.AttentionInvites
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.ShareInviteState
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** The Groups tab's Invitations over the real Room store and sync engine, against the engine's scripted server. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class InvitationsViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val settings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val now = Instant.parse("2026-10-28T09:00:00Z")

    private val mine = group(1, "Family", ShareRole.OWNER)
    private val second = group(2, "Flat", ShareRole.OWNER)
    private val theirs = group(3, "Holiday", ShareRole.EDITOR)

    private fun group(
        id: Int,
        name: String,
        role: ShareRole,
    ) = ClearList(
        id = testId(id),
        name = name,
        layout = GroupLayout.GROUP,
        createdAt = now,
        updatedAt = now,
        isSharedRemotely = true,
        sharedAccountScope = account,
        shareRole = role,
        shareOwnerId = if (role == ShareRole.OWNER) account else "00000000-0000-4000-8000-0000000000b1",
    )

    private fun link(
        id: String,
        list: ClearList,
        made: Long,
        runsOut: Long,
        usedBy: String? = null,
    ) = ShareInviteState(
        id,
        list.id.toString(),
        now.plusSeconds(made).toString(),
        now.plusSeconds(runsOut).toString(),
        usedBy = usedBy,
    )

    private class Tab(
        val vm: InvitationsViewModel,
        val router: AppLinkRouter,
        val invites: InviteRedemption,
    )

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.tab(
        signedIn: Boolean = true,
        lists: List<ClearList> = listOf(mine, second, theirs),
    ): Tab {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase()) else null),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        settle()
        // Stored after the engine's first reconcile, which would drop shared copies the scripted server doesn't hold.
        lists.forEach { store.insertList(it, emptyList()) }
        val invites = InviteRedemption(auth, settings, engine, backgroundScope, clock = { now.toEpochMilli() })
        val router =
            AppLinkRouter(settings, OutgoingShare(), invites, listNames = LinkListNames { null }, clock = { now.toEpochMilli() })
        val vm = InvitationsViewModel(store, auth, engine, settings, router, Clock.fixed(now, ZoneOffset.UTC))
        vm.refresh()
        settle()
        return Tab(vm, router, invites)
    }

    private fun TestScope.settle() = repeat(20) { runCurrent() }

    private suspend fun opened(token: String = "abc123") {
        settings.set(AppSetting.PENDING_INVITE_TOKEN, token)
        settings.set(AppSetting.PENDING_INVITE_SAVED_AT, now.epochSecond)
    }

    @Test
    fun `only owned lists are asked about, only the newest link counts, and a dismissal is kept`() =
        runTest {
            backend.inviteStates =
                listOf(
                    link("old", mine, made = -500_000, runsOut = 3_600),
                    link("used", mine, made = -90_000, runsOut = 400_000, usedBy = "someone"),
                    link("soon", second, made = -500_000, runsOut = 3_600),
                )
            val tab = tab()
            assertEquals(listOf(listOf(mine.id, second.id)), backend.inviteStateReads)
            val row =
                tab.vm.state.value.rows
                    .single()
            assertEquals(AttentionInvites.Kind.EXPIRING, row.kind)
            assertEquals("Flat", row.name)
            tab.vm.dismiss(row)
            settle()
            assertTrue(
                tab.vm.state.value.rows
                    .isEmpty(),
            )
            assertEquals("soon", settings[AppSetting.INVITES_DISMISSED])
        }

    @Test
    fun `a failed read or no network shows no links and leaves the opened invitation`() =
        runTest {
            backend.inviteStates = listOf(link("soon", mine, made = -500_000, runsOut = 3_600))
            opened()
            val tab = tab()
            assertEquals(2, tab.vm.state.value.rows.size)
            for (failure in listOf({ backend.failAt = "invite-states" }, { backend.offline = true })) {
                failure()
                tab.vm.refresh()
                settle()
                assertEquals(
                    listOf(AttentionInvites.Kind.OPENED),
                    tab.vm.state.value.rows
                        .map { it.kind },
                )
            }
        }

    @Test
    fun `the opened invitation asks again, and dismissing it forgets the link`() =
        runTest {
            opened()
            val tab = tab()
            tab.vm.openInvitation()
            settle()
            assertTrue(tab.router.pending.value is PendingLinkAction.Join)
            tab.vm.dismiss(
                tab.vm.state.value.rows
                    .single(),
            )
            settle()
            assertNull(tab.router.pending.value)
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertTrue(
                tab.vm.state.value.rows
                    .isEmpty(),
            )
        }

    @Test
    fun `signed out, tapping it says to sign in and keeps the link`() =
        runTest {
            opened()
            val tab = tab(signedIn = false, lists = emptyList())
            tab.vm.openInvitation()
            settle()
            assertEquals(JoinNotice.SignInToJoin, tab.invites.notice.value)
            assertNull(tab.router.pending.value)
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
        }
}
