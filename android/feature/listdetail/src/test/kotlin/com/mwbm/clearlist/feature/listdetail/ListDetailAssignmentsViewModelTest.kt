package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.PeopleFilterChip
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Who's getting what on the list screen (M9a; iOS ViewsListDetailView.swift:196-206, 316-342, 1436-1493), over Room,
 * the real repository and engine, its scripted server and a fake realtime socket: who the people are, giving an item
 * out from its row (sent, in the feed), Someone Else, the people filter (and an add while it's on), and Clear Who's
 * Getting What.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailAssignmentsViewModelTest : ViewModelTestBase() {
    private val owner = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"
    private val grandma = HouseholdMember(id = id(80), name = "Grandma", colorHex = "#FFCC00", createdAt = t0)

    private val me = AssignablePerson("Xavi", account, "#000000", isMe = true)

    /** The shared list's screen, shown, with its members (Jo owns it) loaded and the household's Grandma. */
    private suspend fun TestScope.openShared(role: ShareRole = ShareRole.EDITOR): Screen {
        val list = shared.copy(shareRole = role, shareOwnerId = owner)
        backend.members =
            listOf(
                ListShareMember("row-me", shared.id.toString(), account, role.raw, "Xavi"),
                ListShareMember("row-jo", shared.id.toString(), owner, "owner", "Jo"),
            )
        backend.remoteLists[shared.id] =
            RemoteList(
                id = shared.id.toString(),
                userId = owner,
                name = shared.name,
                emoji = shared.emoji,
                listType = shared.listType.raw,
                accentColorHex = shared.accentColorHex,
                updatedAt = "2026-10-28T09:00:00+00:00",
            )
        val screen =
            screen(list) {
                it.insertList(list, listOf(milk, bread))
                it.saveHouseholdMember(grandma)
            }
        screen.vm.shown()
        runCurrent()
        joinAccepted(CoopChannel.topic(shared.id))
        backend.calls.clear()
        backend.patches.clear()
        backend.activity.clear()
        return screen
    }

    private suspend fun Screen.stored(item: ListItem): ListItem = store.items(content.list.key).single { it.id == item.id }

    private fun Screen.person(name: String): AssignablePerson = content.people.single { it.name == name }

    @Test
    fun `a shared list's people are the user, its members and the household, and its rows offer giving items out`() =
        runTest {
            val screen = openShared()

            assertEquals(listOf("Xavi", "Jo", "Grandma"), screen.content.people.map { it.name })
            assertTrue(
                screen.content.people
                    .first()
                    .isMe,
            )
            assertEquals(owner, screen.person("Jo").userId)
            assertNull(screen.person("Grandma").userId)
            assertTrue(screen.content.roster.showsControls)
            assertTrue(screen.content.roster.offersAssigning)
            // Nothing is anyone's yet: no filter bar, and nothing to clear.
            assertFalse(screen.content.showsPeopleFilter)
            assertFalse(screen.content.offersClearAssignments)
        }

    @Test
    fun `giving an item out sends who together with the feed entry, and the filter bar shows them`() =
        runTest {
            val screen = openShared()

            screen.vm.assign(milk.id, screen.person("Jo"))
            runCurrent()

            val patch = backend.patches.single().second
            assertEquals(setOf("assignee_id", "assignee_name"), patch.keys)
            assertEquals(JsonPrimitive(owner), patch["assignee_id"])
            assertEquals(listOf(Logged(ActivityAction.ASSIGNED, "Milk", "Jo")), backend.activity)
            assertEquals("Jo", screen.content.assignee(screen.content.items.single { it.id == milk.id })?.name)
            assertTrue(screen.content.showsPeopleFilter)
            assertTrue(screen.content.offersClearAssignments)
            assertEquals(
                listOf(PersonFilter.Everyone, PersonFilter.Person("u:$owner"), PersonFilter.Nobody),
                screen.content.peopleFilterChips.map { it.filter },
            )

            screen.vm.assign(bread.id, screen.content.people.first())
            runCurrent()
            assertEquals(Logged(ActivityAction.CLAIMED, "Sourdough"), backend.activity.last())
            screen.vm.assign(milk.id, null)
            runCurrent()
            assertEquals(JsonNull, backend.patches.last().second["assignee_id"])
            assertEquals(Logged(ActivityAction.UNASSIGNED, "Milk"), backend.activity.last())
        }

    @Test
    fun `Someone Else adds a household person in the first colour nobody has, and a name already there is reused`() =
        runTest {
            val screen = openShared()

            assertTrue(screen.vm.assignToSomeoneElse(milk.id, "  Kim "))
            runCurrent()
            val kim =
                screen.store
                    .householdMembers()
                    .first()
                    .single { it.name == "Kim" }
            // Teal, Coral, Indigo …: the first that neither Grandma nor the members' colours use.
            assertEquals(screen.person("Kim").colorHex, kim.colorHex)
            assertEquals(now, kim.createdAt)
            assertEquals("Kim", screen.stored(milk).assignedTo)
            assertNull(screen.stored(milk).assignedToUserId)
            assertEquals(Logged(ActivityAction.ASSIGNED, "Milk", "Kim"), backend.activity.last())

            assertTrue(screen.vm.assignToSomeoneElse(bread.id, "GRANDMA"))
            // Nobody for a blank name, so the screen plays no haptic.
            assertFalse(screen.vm.assignToSomeoneElse(bread.id, "   "))
            runCurrent()
            assertEquals(
                listOf("Grandma", "Kim"),
                screen.store
                    .householdMembers()
                    .first()
                    .map { it.name },
            )
            assertEquals("Grandma", screen.stored(bread).assignedTo)
        }

    @Test
    fun `choosing a person shows their items only, an add then is theirs, and Everyone shows all again`() =
        runTest {
            val screen = openShared()
            screen.vm.assign(milk.id, screen.person("Jo"))
            runCurrent()

            screen.vm.setFilter(PersonFilter.Person("u:$owner"))
            runCurrent()
            assertEquals(listOf(listOf("Milk")), screen.names())
            screen.vm.addItem("Cake")
            runCurrent()
            assertEquals(
                "Jo",
                screen.content.items
                    .single { it.name == "Cake" }
                    .assignedTo,
            )
            assertEquals(setOf("Milk", "Cake"), screen.names().flatten().toSet())

            screen.vm.setFilter(PersonFilter.Nobody)
            runCurrent()
            assertEquals(listOf("Sourdough"), screen.names().flatten())
            screen.vm.setFilter(PersonFilter.Everyone)
            runCurrent()
            assertEquals(3, screen.names().flatten().size)
        }

    @Test
    fun `Clear Who's Getting What sends every given item back to nobody, with no feed entries`() =
        runTest {
            val screen = openShared()
            screen.vm.assign(milk.id, screen.person("Jo"))
            screen.vm.assign(bread.id, screen.person("Grandma"))
            runCurrent()
            backend.patches.clear()
            backend.activity.clear()

            screen.vm.clearAssignments()
            runCurrent()

            assertEquals(setOf(milk.id, bread.id), backend.patches.map { it.first }.toSet())
            assertTrue(backend.activity.isEmpty())
            assertTrue(screen.content.items.all { it.assigneeKey == null })
            assertFalse(screen.content.showsPeopleFilter)
            assertFalse(screen.content.offersClearAssignments)
            assertEquals(listOf(PeopleFilterChip.Everyone(2), PeopleFilterChip.UpForGrabs(2)), screen.content.peopleFilterChips)
        }

    @Test
    fun `a view-only copy offers no person buttons and gives nothing out`() =
        runTest {
            val screen = openShared(ShareRole.VIEWER)

            assertFalse(screen.content.roster.showsControls)
            assertFalse(screen.content.roster.offersAssigning)
            screen.vm.assign(milk.id, me)
            screen.vm.assignToSomeoneElse(milk.id, "Kim")
            runCurrent()
            assertNull(screen.stored(milk).assigneeKey)
            assertEquals(
                listOf("Grandma"),
                screen.store
                    .householdMembers()
                    .first()
                    .map { it.name },
            )
            assertTrue(backend.patches.isEmpty())
        }

    @Test
    fun `a personal list offers person buttons only once the household has someone besides the user`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            assertFalse(screen.content.roster.showsControls)
            // Long-press still offers it, as iOS's menu does (`offersAssigning`).
            assertTrue(screen.content.roster.offersAssigning)

            screen.vm.assignToSomeoneElse(milk.id, "Sam")
            runCurrent()
            assertTrue(screen.content.roster.showsControls)
            assertEquals(listOf("You", "Sam"), screen.content.people.map { it.name })
            assertEquals("Sam", screen.stored(milk).assignedTo)
            // A personal list sends nothing.
            assertTrue(backend.requests().isEmpty())
        }
}
