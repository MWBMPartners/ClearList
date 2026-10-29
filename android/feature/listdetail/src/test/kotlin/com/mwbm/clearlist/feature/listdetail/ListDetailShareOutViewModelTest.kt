package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.component.MESSAGE_TOAST_MILLIS
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ShareOut
import com.mwbm.clearlist.core.featureslogic.ShareOutStrategy
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Share Out and Take Turns on the list screen (M9b; iOS ViewsShareOutSheet.swift, ViewsListDetailView.swift:313-315,
 * 1018-1029, 1479-1497), over Room, the real repository and engine, its scripted server and a fake realtime socket:
 * the sheet's plan given out (one push each with who together, no feed entries), Add Someone, Take Turns and its
 * toast, and nothing on a view-only copy, a template, or (sending) a personal list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailShareOutViewModelTest : ViewModelTestBase() {
    private val owner = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"
    private val grandma = HouseholdMember(id = id(80), name = "Grandma", colorHex = "#FFCC00", createdAt = t0)

    /** The shared list's screen, shown, with Jo (its owner) and the household's Grandma; Milk and Sourdough open. */
    private suspend fun TestScope.openShared(
        role: ShareRole = ShareRole.EDITOR,
        rows: List<ListItem> = listOf(milk, bread),
    ): Screen {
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
                it.insertList(list, rows)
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
    fun `Share Out gives each item its person, one push each with who together, and no feed entries`() =
        runTest {
            val screen = openShared()
            // As the sheet opens: everyone helping, by aisle (Sourdough's bakery, then Milk's dairy), claims kept.
            val sheet = ShareOut.of(screen.content.items, screen.content.people)
            assertEquals(mapOf(bread.id to "Xavi", milk.id to "Jo"), sheet.plan.mapValues { it.value.name })

            screen.vm.shareOut(sheet.plan)
            runCurrent()

            assertEquals(setOf(milk.id, bread.id), backend.patches.map { it.first }.toSet())
            backend.patches.forEach { (_, patch) -> assertEquals(setOf("assignee_id", "assignee_name"), patch.keys) }
            assertEquals(JsonPrimitive(owner), backend.patches.single { it.first == milk.id }.second["assignee_id"])
            assertEquals(JsonPrimitive(account), backend.patches.single { it.first == bread.id }.second["assignee_id"])
            assertTrue(backend.activity.isEmpty())
            assertEquals("Jo", screen.stored(milk).assignedTo)
            assertEquals(owner, screen.stored(milk).assignedToUserId)
            assertEquals("Xavi", screen.content.assignee(screen.content.items.single { it.id == bread.id })?.name)
            assertEquals(now, screen.content.list.updatedAt)
        }

    @Test
    fun `Share Out writes only what it changes, and an empty plan writes nothing`() =
        runTest {
            val screen = openShared()
            screen.vm.assign(milk.id, screen.person("Jo"))
            runCurrent()
            backend.patches.clear()

            // Evenly without keeping claims, Grandma left out: dealt in list order, Milk to Xavi, Sourdough to Jo.
            val sheet =
                ShareOut.of(
                    screen.content.items,
                    screen.content.people,
                    setOf(screen.person("Grandma").id),
                    ShareOutStrategy.EVENLY,
                    false,
                )
            assertEquals(mapOf(milk.id to "Xavi", bread.id to "Jo"), sheet.plan.mapValues { it.value.name })
            // A plan that leaves Milk with Jo sends only Sourdough.
            screen.vm.shareOut(sheet.plan + (milk.id to screen.person("Jo")))
            runCurrent()
            assertEquals(listOf(bread.id), backend.patches.map { it.first })

            backend.patches.clear()
            screen.vm.shareOut(emptyMap())
            runCurrent()
            assertTrue(backend.patches.isEmpty())
        }

    @Test
    fun `Add Someone adds a household person in the first free colour, gives them nothing, and a name already there adds nobody`() =
        runTest {
            val screen = openShared()

            screen.vm.addPerson("  Kim ")
            runCurrent()
            val kim =
                screen.store
                    .householdMembers()
                    .first()
                    .single { it.name == "Kim" }
            assertEquals(now, kim.createdAt)
            assertEquals(kim.colorHex, screen.person("Kim").colorHex)
            assertEquals(listOf("Xavi", "Jo", "Grandma", "Kim"), screen.content.people.map { it.name })
            assertTrue(screen.content.items.all { it.assigneeKey == null })
            assertTrue(backend.patches.isEmpty())

            screen.vm.addPerson("GRANDMA")
            screen.vm.addPerson("jo")
            screen.vm.addPerson("  ")
            runCurrent()
            assertEquals(
                listOf("Grandma", "Kim"),
                screen.store
                    .householdMembers()
                    .first()
                    .map { it.name },
            )
        }

    @Test
    fun `Take Turns moves everyone's items on by one, collected ones too, with no feed entries and its toast for 2,5 s`() =
        runTest {
            val collected = eggs
            val screen = openShared(rows = listOf(milk, bread, collected))
            screen.vm.assign(milk.id, screen.person("Jo"))
            screen.vm.assign(bread.id, screen.person("Xavi"))
            screen.vm.assign(collected.id, screen.person("Grandma"))
            runCurrent()
            backend.patches.clear()
            backend.activity.clear()
            assertEquals(
                mapOf(milk.id to "Grandma", bread.id to "Jo", collected.id to "Xavi"),
                checkNotNull(screen.content.takeTurnsPlan).mapValues { it.value.name },
            )

            screen.vm.takeTurns()
            runCurrent()

            assertEquals("Grandma", screen.stored(milk).assignedTo)
            assertEquals("Jo", screen.stored(bread).assignedTo)
            assertEquals("Xavi", screen.stored(collected).assignedTo)
            assertEquals(setOf(milk.id, bread.id, collected.id), backend.patches.map { it.first }.toSet())
            assertTrue(backend.activity.isEmpty())
            assertEquals(
                ListToast.Kind.TOOK_TURNS,
                screen.vm.state.value.toast
                    ?.kind,
            )
            advanceTimeBy(MESSAGE_TOAST_MILLIS + 1)
            assertNull(screen.vm.state.value.toast)
        }

    @Test
    fun `Take Turns does nothing until two people have items`() =
        runTest {
            val screen = openShared()
            screen.vm.assign(milk.id, screen.person("Jo"))
            screen.vm.assign(bread.id, screen.person("Jo"))
            runCurrent()
            backend.patches.clear()
            assertNull(screen.content.takeTurnsPlan)

            screen.vm.takeTurns()
            runCurrent()
            assertTrue(backend.patches.isEmpty())
            assertNull(screen.vm.state.value.toast)
        }

    @Test
    fun `a view-only copy shares nothing out, takes no turns and adds nobody`() =
        runTest {
            val screen =
                openShared(
                    ShareRole.VIEWER,
                    rows =
                        listOf(
                            milk.copy(assignedTo = "Jo", assignedToUserId = owner),
                            bread.copy(assignedTo = "Xavi", assignedToUserId = account),
                        ),
                )
            val jo = screen.person("Jo")
            assertTrue(!screen.content.offersShareOut)
            assertNull(screen.content.takeTurnsPlan)

            screen.vm.shareOut(mapOf(milk.id to screen.person("Xavi"), bread.id to jo))
            screen.vm.takeTurns()
            screen.vm.addPerson("Kim")
            runCurrent()
            assertEquals("Jo", screen.stored(milk).assignedTo)
            assertTrue(backend.patches.isEmpty())
            assertNull(screen.vm.state.value.toast)
            assertEquals(
                listOf("Grandma"),
                screen.store
                    .householdMembers()
                    .first()
                    .map { it.name },
            )
        }

    @Test
    fun `a template isn't shared out`() =
        runTest {
            val template = groceries.copy(isTemplate = true)
            val screen =
                screen(template) {
                    it.insertList(template, listOf(milk, bread))
                    it.saveHouseholdMember(grandma)
                }
            screen.vm.shareOut(mapOf(milk.id to screen.person("Grandma")))
            runCurrent()
            assertNull(screen.stored(milk).assigneeKey)
        }

    @Test
    fun `on a personal list Share Out gives items to the household, and sends nothing`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk, bread, apples))
                    it.saveHouseholdMember(grandma)
                }
            assertEquals(listOf("You", "Grandma"), screen.content.people.map { it.name })
            val sheet = ShareOut.of(screen.content.items, screen.content.people)
            // Produce (Apples), bakery (Sourdough), dairy (Milk): whole aisles to whoever has least.
            assertEquals(mapOf(apples.id to "You", bread.id to "Grandma", milk.id to "You"), sheet.plan.mapValues { it.value.name })

            screen.vm.shareOut(sheet.plan)
            runCurrent()
            assertEquals("Grandma", screen.stored(bread).assignedTo)
            assertEquals("You", screen.stored(milk).assignedTo)
            assertTrue(backend.requests().isEmpty())
        }
}
