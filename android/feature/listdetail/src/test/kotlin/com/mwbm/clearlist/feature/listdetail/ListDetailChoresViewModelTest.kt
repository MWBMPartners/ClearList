package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.component.MESSAGE_TOAST_MILLIS
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The chores cheer on the list screen (M9c; iOS ViewsListDetailView.swift:278-282), over Room, the real repository
 * and engine, its scripted server and a fake realtime socket: on a to-do list, the tick that finishes someone's jobs
 * shows "🌟 You finished all your jobs!" or "🌟 {name} finished every job!" for 2.5 s, a collaborator's tick arriving
 * too; nothing for what was already done when the screen opened, nor on any other list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailChoresViewModelTest : ViewModelTestBase() {
    private val owner = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"
    private val sam = HouseholdMember(id = id(80), name = "Sam", colorHex = "#FF6B6B", createdAt = t0)
    private val jo = HouseholdMember(id = id(81), name = "Jo", colorHex = "#2DD4BF", createdAt = t0.plusSeconds(60))

    private val chores = ClearList(id = id(3), name = "Example", listType = ListType.TODO, createdAt = t0, updatedAt = t0)
    private val hall = ListItem(id = id(70), name = "Book the hall", sortOrder = 0, assignedTo = "You", createdAt = t0)
    private val cake =
        ListItem(id = id(71), name = "Order the cake", category = AisleCategory.BAKERY, sortOrder = 1, assignedTo = "Sam", createdAt = t0)
    private val invites =
        ListItem(id = id(72), name = "Send invites", sortOrder = 2, assignedTo = "Jo", isChecked = true, checkedAt = t0, createdAt = t0)
    private val balloons = ListItem(id = id(73), name = "Balloons", sortOrder = 3, createdAt = t0)

    /** The Example list as a to-do list in a household of Sam and Jo: Jo's job already done. */
    private suspend fun TestScope.openChores(list: ClearList = chores): Screen =
        screen(list) {
            it.insertList(list, listOf(hall, cake, invites, balloons))
            it.saveHouseholdMember(sam)
            it.saveHouseholdMember(jo)
        }

    private val Screen.toast: ListToast? get() = vm.state.value.toast

    @Test
    fun `ticking your last job cheers you for 2,5 s, and opening on someone already done cheers nobody`() =
        runTest {
            val screen = openChores()
            // Jo had finished before the screen opened.
            assertNull(screen.toast)

            screen.vm.toggle(hall.id)
            runCurrent()

            assertEquals(ListToast.Kind.CHORES_DONE_MINE, screen.toast?.kind)
            advanceTimeBy(MESSAGE_TOAST_MILLIS - 1)
            assertEquals(ListToast.Kind.CHORES_DONE_MINE, screen.toast?.kind)
            advanceTimeBy(2)
            assertNull(screen.toast)
        }

    @Test
    fun `someone else's last job cheers them by name, and unticking then ticking it again cheers them again`() =
        runTest {
            val screen = openChores()

            screen.vm.toggle(cake.id)
            runCurrent()
            assertEquals(ListToast.Kind.CHORES_DONE, screen.toast?.kind)
            assertEquals("Sam", screen.toast?.personName)
            advanceTimeBy(MESSAGE_TOAST_MILLIS + 1)

            // Unticked, Sam isn't done: no cheer.
            screen.vm.toggle(cake.id)
            runCurrent()
            assertNull(screen.toast)
            screen.vm.toggle(cake.id)
            runCurrent()
            assertEquals("Sam", screen.toast?.personName)
        }

    @Test
    fun `ticking nobody's item, or a job that doesn't finish anyone, cheers nobody`() =
        runTest {
            val more = ListItem(id = id(74), name = "Hire a band", sortOrder = 4, assignedTo = "You", createdAt = t0)
            val screen =
                screen(chores) {
                    it.insertList(chores, listOf(hall, cake, invites, balloons, more))
                    it.saveHouseholdMember(sam)
                    it.saveHouseholdMember(jo)
                }

            screen.vm.toggle(balloons.id)
            screen.vm.toggle(hall.id)
            runCurrent()
            // One of your two jobs: not finished yet.
            assertNull(screen.toast)
            screen.vm.toggle(more.id)
            runCurrent()
            assertEquals(ListToast.Kind.CHORES_DONE_MINE, screen.toast?.kind)
        }

    @Test
    fun `any list but a to-do list cheers nobody`() =
        runTest {
            val screen = openChores(chores.copy(listType = ListType.GENERAL))

            screen.vm.toggle(hall.id)
            screen.vm.toggle(cake.id)
            runCurrent()
            assertNull(screen.toast)
        }

    @Test
    fun `a collaborator's tick arriving on a shared to-do list cheers them`() =
        runTest {
            val list =
                chores.copy(
                    isSharedRemotely = true,
                    sharedAccountScope = account,
                    shareRole = ShareRole.EDITOR,
                    shareOwnerId = owner,
                )
            backend.members =
                listOf(
                    ListShareMember("row-me", list.id.toString(), account, "editor", "Xavi"),
                    ListShareMember("row-jo", list.id.toString(), owner, "owner", "Jo"),
                )
            backend.remoteLists[list.id] =
                RemoteList(
                    id = list.id.toString(),
                    userId = owner,
                    name = list.name,
                    emoji = list.emoji,
                    listType = list.listType.raw,
                    accentColorHex = list.accentColorHex,
                    updatedAt = "2026-10-28T09:00:00+00:00",
                )
            val josJob = cake.copy(assignedTo = "Jo", assignedToUserId = owner)
            val screen = screen(list) { it.insertList(list, listOf(hall.copy(assignedTo = "Xavi", assignedToUserId = account), josJob)) }
            screen.vm.shown()
            runCurrent()
            val topic = CoopChannel.topic(list.id)
            joinAccepted(topic)
            assertNull(screen.toast)

            receive(
                """{"topic":"$topic","event":"postgres_changes","payload":{"data":{"type":"UPDATE","table":"list_items",""" +
                    """"record":{"id":"${josJob.id}","list_id":"${list.id}","name":"Order the cake","emoji":"","quantity":1.0,""" +
                    """"unit":"each","category":"bakery","sort_order":1,"is_checked":true,"checked_at":"2026-10-28T09:59:00Z",""" +
                    """"checked_by":"Jo","assignee_id":"$owner","assignee_name":"Jo","updated_at":"2026-10-28T09:59:00.000001+00:00",""" +
                    """"last_modified_by":"$owner"},"old_record":{}}}}""",
            )

            assertEquals(
                true,
                screen.content.items
                    .single { it.id == josJob.id }
                    .isChecked,
            )
            assertEquals(ListToast.Kind.CHORES_DONE, screen.toast?.kind)
            assertEquals("Jo", screen.toast?.personName)
        }
}
