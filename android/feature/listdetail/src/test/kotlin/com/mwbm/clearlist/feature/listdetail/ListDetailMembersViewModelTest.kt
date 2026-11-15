package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.data.ItemDeleteUndo
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.designsystem.component.MESSAGE_TOAST_MILLIS
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * A shared list's screen as its membership changes underneath it (SYNC_SPEC §2.11, §6.5–6.6; PLAN §8.3 items 7, 8,
 * 14 and 15), over Room, the real engine, its scripted server and a fake realtime socket: who's shopping it now,
 * losing access (removed, the list deleted, or its row hidden) to a read-only archived copy that stays open, being
 * made a viewer (unsent edits dropped, the next pull a full one that takes the server's copy) or an editor again, an
 * item whose Undo window was still open when its list became view-only, the activity feed, and Mute / Unmute Alerts
 * with their toasts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailMembersViewModelTest : ViewModelTestBase() {
    private val owner = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"
    private val topic = CoopChannel.topic(shared.id)

    private fun me(role: String) = ListShareMember("row-me", shared.id.toString(), account, role, "Sam")

    private val jo = ListShareMember("row-jo", shared.id.toString(), owner, "owner", "Jo")

    private fun serverList(deletedAt: String? = null) =
        RemoteList(
            id = shared.id.toString(),
            userId = owner,
            name = shared.name,
            emoji = shared.emoji,
            listType = shared.listType.raw,
            accentColorHex = shared.accentColorHex,
            deletedAt = deletedAt,
            updatedAt = "2026-10-28T09:00:00+00:00",
            lastModifiedBy = owner,
        )

    /** The server's row for [item], as the owner last wrote it. */
    private fun row(item: ListItem) =
        RemoteListItem(
            id = item.id.toString(),
            listId = shared.id.toString(),
            name = item.name,
            emoji = item.emoji,
            quantity = item.quantity,
            unit = item.unit,
            category = item.category.raw,
            sortOrder = item.sortOrder,
            isChecked = item.isChecked,
            updatedAt = "2026-10-28T09:00:00.000001+00:00",
            lastModifiedBy = owner,
        )

    /** The shared list's screen as [role], shown, its channel joined, with the server holding the same list. */
    private suspend fun TestScope.open(role: ShareRole = ShareRole.EDITOR): Screen {
        val list = shared.copy(shareRole = role, shareOwnerId = owner)
        backend.members = listOf(me(role.raw), jo)
        backend.remoteLists[shared.id] = serverList()
        backend.remoteItems[shared.id] = listOf(row(milk), row(bread))
        val screen = screen(list) { it.insertList(list, listOf(milk, bread)) }
        screen.vm.shown()
        runCurrent()
        joinAccepted(topic)
        backend.calls.clear()
        backend.pulls.clear()
        return screen
    }

    private fun change(
        table: String,
        type: String,
        record: String = "{}",
        old: String = "{}",
    ) = """{"topic":"$topic","event":"postgres_changes",""" +
        """"payload":{"data":{"type":"$type","table":"$table","record":$record,"old_record":$old}}}"""

    /** The owner changed our role, as the server streams it: our `list_shares` row updated. */
    private fun TestScope.ourRoleChanged(role: String) {
        backend.members = listOf(me(role), jo)
        receive(change("list_shares", "UPDATE", record = """{"id":"row-me","list_id":"${shared.id}","role":"$role"}"""))
    }

    private fun presence(vararg members: Triple<String, String, Boolean>) =
        members.joinToString(",") { (id, name, shopping) ->
            """"$id":{"metas":[{"name":"$name","shopping":$shopping,"user_id":"$id"}]}"""
        }

    private suspend fun Screen.stored(item: ListItem): ListItem? = store.items(content.list.key).firstOrNull { it.id == item.id }

    private suspend fun Screen.ticked(item: ListItem): Boolean? = stored(item)?.isChecked

    private fun TestScope.afterThePause() {
        advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
        runCurrent()
    }

    @Test
    fun `the user's name, read after the list shows, names them from the screen's next change`() =
        runTest {
            // Neither the profile's name nor the list's members are known as the screen opens.
            backend.displayName = null
            val screen = screen(shared) { it.insertList(shared, listOf(milk)) }

            fun myName() =
                screen.content.people
                    .single { it.isMe }
                    .name
            assertEquals("Me", myName())

            // The engine reads the name (no flow says so); a keystroke in Find a Place is the next change.
            backend.displayName = "Xavi"
            screen.engine.loadMyDisplayName()
            assertEquals("Me", myName())
            screen.vm.placeQuery("Hall")
            runCurrent()
            assertEquals("Xavi", myName())
        }

    // Presence (iOS `shoppersByList` → `ShoppingNowBanner`)

    @Test
    fun `someone shopping the list shows who, never us, and the banner goes when they stop or the screen does`() =
        runTest {
            val screen = open()
            assertNull(screen.content.shoppingNowText)

            receive(
                """{"topic":"$topic","event":"presence_state","payload":{${
                    presence(Triple(account, "Sam", true), Triple(owner, "Jo", true), Triple("user-c", "Alex", false))
                }}}""",
            )
            // We're shopping too, but the banner is about everyone else.
            assertEquals("Jo is shopping now", screen.content.shoppingNowText)

            receive(
                """{"topic":"$topic","event":"presence_diff","payload":{"joins":{${presence(
                    Triple("user-c", "Alex", true),
                )}},"leaves":{}}}""",
            )
            assertEquals("Jo and Alex are shopping now", screen.content.shoppingNowText)
            receive(
                """{"topic":"$topic","event":"presence_diff","payload":{"joins":{${presence(
                    Triple("user-d", "Kim", true),
                )}},"leaves":{}}}""",
            )
            assertEquals("Jo and 2 others are shopping now", screen.content.shoppingNowText)

            receive(
                """{"topic":"$topic","event":"presence_diff","payload":{"joins":{},"leaves":{${
                    presence(Triple(owner, "Jo", true), Triple("user-c", "Alex", true), Triple("user-d", "Kim", true))
                }}}}""",
            )
            assertNull(screen.content.shoppingNowText)

            receive("""{"topic":"$topic","event":"presence_state","payload":{${presence(Triple(owner, "Jo", true))}}}""")
            assertEquals("Jo is shopping now", screen.content.shoppingNowText)
            // Leaving the screen leaves the channel, and who was shopping goes with it.
            screen.vm.hidden()
            runCurrent()
            assertEquals("phx_leave", joins(topic).last())
            assertNull(screen.content.shoppingNowText)
        }

    // Losing access (iOS `handleRevocation`)

    @Test
    fun `removed from the list while it's open, the screen stays on it as an archived read-only copy`() =
        runTest {
            val screen = open()
            assertEquals(listOf("Jo"), screen.content.otherNames)
            // A tick that hasn't reached the server yet.
            backend.offline = true
            screen.vm.toggle(milk.id)
            runCurrent()
            backend.offline = false

            // The owner removed us: our row is deleted, and the member list no longer has it.
            backend.members = listOf(jo)
            receive(change("list_shares", "DELETE", old = """{"id":"ROW-ME"}"""))

            val state = screen.vm.state.value
            assertFalse(state.isGone)
            val content = checkNotNull(state.content)
            assertEquals(ShareRole.REVOKED, content.list.shareRole)
            assertTrue(content.list.isArchived)
            assertTrue(content.isReadOnly)
            // The items stay as they were here; the people have gone from the header.
            assertEquals(listOf("Sourdough"), content.items.filter { !it.isChecked }.map { it.name })
            assertEquals(listOf("Milk"), content.collected.map { it.name })
            assertNull(content.otherNames)
            assertEquals("phx_leave", joins(topic).last())

            // Nothing is sent from it any more, and it takes no changes.
            backend.calls.clear()
            screen.vm.toggle(bread.id)
            assertFalse(screen.vm.addItem("Eggs"))
            advanceTimeBy(10_000)
            runCurrent()
            assertTrue(backend.patches.isEmpty() && backend.upserted.isEmpty())
            assertEquals(false, screen.ticked(bread))
            // Shown again, it opens no channel.
            screen.vm.hidden()
            screen.vm.shown()
            runCurrent()
            assertEquals(1, joins(topic).count { it == "phx_join" })
            assertTrue(backend.requests().isEmpty())
        }

    @Test
    fun `the owner deleting the list, or its row vanishing from the server, archives this copy read-only too`() =
        runTest {
            val screen = open()
            receive(
                change(
                    "grocery_lists",
                    "UPDATE",
                    record = Json.encodeToString(RemoteList.serializer(), serverList(deletedAt = "2026-10-28T09:30:00+00:00")),
                ),
            )
            assertFalse(screen.vm.state.value.isGone)
            assertEquals(ShareRole.REVOKED, screen.content.list.shareRole)
            assertTrue(screen.content.list.isArchived && screen.content.isReadOnly)
            assertEquals(
                setOf("Milk", "Sourdough"),
                screen.content.items
                    .map { it.name }
                    .toSet(),
            )
            screen.vm.hidden()
            runCurrent()

            // Opened when the server no longer shows us the list: its first pull finds no row.
            val hidden =
                groceries.copy(
                    id = id(5),
                    name = "Gone",
                    isSharedRemotely = true,
                    sharedAccountScope = account,
                    shareRole = ShareRole.EDITOR,
                )
            val other = screen(hidden) { it.insertList(hidden, listOf(milk.copy(id = id(50)))) }
            other.vm.shown()
            runCurrent()
            assertFalse(other.vm.state.value.isGone)
            assertEquals(ShareRole.REVOKED, other.content.list.shareRole)
            assertTrue(other.content.list.isArchived && other.content.isReadOnly)
            assertEquals(listOf("Milk"), other.content.items.map { it.name })
            other.vm.hidden()
            runCurrent()
        }

    // Role changes (iOS `setShareRole`)

    @Test
    fun `made a viewer while it's open, unsent edits are dropped, the screen turns view-only, and the next pull takes the server's copy`() =
        runTest {
            val screen = open()
            assertFalse(screen.content.isReadOnly)
            backend.offline = true
            screen.vm.toggle(milk.id)
            runCurrent()
            assertTrue(screen.engine.hasUnsentItems(shared.id))
            assertEquals(true, screen.ticked(milk))
            backend.offline = false

            ourRoleChanged("viewer")

            assertEquals(ShareRole.VIEWER, screen.content.list.shareRole)
            assertTrue(screen.content.isReadOnly)
            assertFalse(screen.content.offersBudget || screen.content.offersReorder || screen.content.canEditItems)
            assertFalse(screen.engine.hasUnsentItems(shared.id))
            afterThePause()
            assertTrue(backend.patches.isEmpty() && backend.upserted.isEmpty())
            assertFalse(screen.vm.addItem("Eggs"))
            // The tick stays on this copy until the server's comes back.
            assertEquals(true, screen.ticked(milk))

            // The next pull (here the app coming back to the foreground) is a full one, and takes the server's copy.
            screen.engine.handleForeground()
            runCurrent()
            assertEquals(listOf<Pair<UUID, Instant?>>(shared.id to null), backend.pulls)
            assertEquals(false, screen.ticked(milk))
            assertTrue(backend.patches.isEmpty() && backend.upserted.isEmpty())
            screen.vm.hidden()
            runCurrent()
        }

    @Test
    fun `made an editor again, the add bar comes back and the first change sends only itself`() =
        runTest {
            val screen = open(ShareRole.VIEWER)
            assertTrue(screen.content.isReadOnly)

            ourRoleChanged("editor")

            assertEquals(ShareRole.EDITOR, screen.content.list.shareRole)
            assertFalse(screen.content.isReadOnly)
            screen.vm.toggle(milk.id)
            runCurrent()
            afterThePause()
            // A field patch from the server's copy, not a whole new row.
            assertTrue(backend.upserted.isEmpty())
            val (itemId, body) = backend.patches.single()
            assertEquals(milk.id, itemId)
            assertEquals(setOf("is_checked", "checked_by", "checked_at"), body.keys)
            screen.vm.hidden()
            runCurrent()
        }

    @Test
    fun `an item deleted just before the list became view-only goes when its Undo window ends, unsent, and the next pull brings it back`() =
        runTest {
            val screen = open()
            assertTrue(screen.vm.deleteItem(milk))
            runCurrent()
            assertEquals(milk, screen.vm.state.value.pendingDelete)

            ourRoleChanged("viewer")
            advanceTimeBy(ItemDeleteUndo.UNDO_WINDOW)
            runCurrent()

            // Gone here, as the person asked (iOS deletes it locally), but no deletion for everyone.
            assertNull(screen.vm.state.value.pendingDelete)
            assertNull(screen.stored(milk))
            assertEquals(listOf("Sourdough"), screen.content.items.map { it.name })
            assertFalse("delete" in backend.calls)
            assertTrue(backend.activity.none { it.action == ActivityAction.DELETED })

            screen.engine.handleForeground()
            runCurrent()
            assertNotNull(screen.stored(milk))
            assertEquals(
                setOf("Milk", "Sourdough"),
                screen.content.items
                    .map { it.name }
                    .toSet(),
            )
            screen.vm.hidden()
            runCurrent()
        }

    // The activity feed and Mute Alerts (iOS `moreMenu`'s last section, ViewsListDetailView.swift:1052-1060)

    @Test
    fun `the feed is the list's newest fifty in iOS's words, and takes new entries as they happen`() =
        runTest {
            backend.activityRows =
                listOf(
                    ListActivityRow("a1", owner, "Jo", "checked", "Milk", "🥛", "2026-10-28T09:30:00+00:00"),
                    ListActivityRow("a2", owner, "Jo", "teleported", null, null, "2026-10-28T09:20:00+00:00"),
                    ListActivityRow("a3", account, "Sam", "joined", null, null, "2026-10-28T09:10:00+00:00"),
                )
            val screen = open()
            assertEquals(
                listOf("Jo checked off 🥛 Milk", "Sam joined the list"),
                screen.vm.activity.value
                    .map { it.line },
            )

            receive(
                change(
                    "list_activity",
                    "INSERT",
                    record =
                        """{"id":"a4","user_id":"$owner","user_name":"Jo","action":"assigned","item_name":"Bread",""" +
                            """"item_emoji":"🍞","target_name":"Sam","created_at":"2026-10-28T09:40:00+00:00"}""",
                ),
            )
            assertEquals(
                "Jo gave 🍞 Bread to Sam",
                screen.vm.activity.value
                    .first()
                    .line,
            )
            repeat(60) { n ->
                receive(
                    change(
                        "list_activity",
                        "INSERT",
                        record =
                            """{"id":"n$n","user_id":"$owner","user_name":"Jo","action":"added","item_name":"Item $n",""" +
                                """"created_at":"2026-10-28T09:41:00+00:00"}""",
                    ),
                )
            }
            assertEquals(50, screen.vm.activity.value.size)
            // A personal list has no feed (More doesn't offer it).
            val personal = screen(groceries) { it.insertList(groceries, listOf(milk)) }
            assertTrue(
                personal.vm.activity.value
                    .isEmpty(),
            )
            screen.vm.hidden()
            runCurrent()
        }

    @Test
    fun `Mute Alerts asks the server, says so for two and a half seconds, and the menu then offers Unmute`() =
        runTest {
            val screen = open()
            assertFalse(screen.vm.state.value.alertsMuted)

            backend.members = listOf(me("editor").copy(alertsMuted = true), jo)
            screen.vm.setAlertsMuted(true)
            runCurrent()
            assertEquals(listOf("mute:true", "members"), backend.requests())
            assertTrue(screen.vm.state.value.alertsMuted)
            assertEquals(
                ListToast.Kind.ALERTS_MUTED,
                screen.vm.state.value.toast
                    ?.kind,
            )
            advanceTimeBy(MESSAGE_TOAST_MILLIS - 1)
            runCurrent()
            assertNotNull(screen.vm.state.value.toast)
            advanceTimeBy(2)
            runCurrent()
            assertNull(screen.vm.state.value.toast)

            backend.members = listOf(me("editor"), jo)
            screen.vm.setAlertsMuted(false)
            runCurrent()
            assertFalse(screen.vm.state.value.alertsMuted)
            assertEquals(
                ListToast.Kind.ALERTS_ON,
                screen.vm.state.value.toast
                    ?.kind,
            )
            screen.vm.hidden()
            runCurrent()
        }

    @Test
    fun `a mute the server didn't take says alerts couldn't change, and a view-only copy can mute too`() =
        runTest {
            val screen = open(ShareRole.VIEWER)
            backend.failAt = "mute:true"
            screen.vm.setAlertsMuted(true)
            runCurrent()
            assertFalse(screen.vm.state.value.alertsMuted)
            assertEquals(
                ListToast.Kind.ALERTS_FAILED,
                screen.vm.state.value.toast
                    ?.kind,
            )

            // A newer message replaces it and restarts the wait.
            backend.failAt = null
            backend.members = listOf(me("viewer").copy(alertsMuted = true), jo)
            advanceTimeBy(2_000)
            screen.vm.setAlertsMuted(true)
            runCurrent()
            assertEquals(
                ListToast.Kind.ALERTS_MUTED,
                screen.vm.state.value.toast
                    ?.kind,
            )
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(
                ListToast.Kind.ALERTS_MUTED,
                screen.vm.state.value.toast
                    ?.kind,
            )
            assertTrue(screen.vm.state.value.alertsMuted)

            // A personal list has nothing to mute.
            val personal = screen(groceries) { it.insertList(groceries, listOf(milk)) }
            backend.calls.clear()
            personal.vm.setAlertsMuted(true)
            runCurrent()
            assertTrue(backend.requests().isEmpty())
            assertNull(personal.vm.state.value.toast)
            screen.vm.hidden()
            runCurrent()
        }
}

/** The entry as the feed reads it: the name, then iOS's description. */
private val ActivityEntry.line: String get() = "$collaboratorName $description"
