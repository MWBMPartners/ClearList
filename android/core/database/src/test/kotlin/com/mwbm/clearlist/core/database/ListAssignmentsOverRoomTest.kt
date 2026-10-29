package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * Who's getting what (M9a), through [ListRepository] over Room with the real engine against its scripted server and
 * the real alert batcher: what giving an item out sends (the assignee pair together, SYNC_SPEC), what the feed says
 * (iOS `itemAssigned`, ServicesSharedListSyncEngine.swift:642-653), who's told (`given`, after its pause), and that
 * giving several out at once (`applyAssignments`) sends each once with no feed entries.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListAssignmentsOverRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now: Instant = T0.plusSeconds(3_600)
    private val notified = mutableListOf<Triple<UUID, ListAlertKind, List<UUID>>>()

    private val shared =
        ClearList(
            id = id(1),
            name = "Party",
            isSharedRemotely = true,
            sharedAccountScope = ACCOUNT_A,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = "owner",
            createdAt = T0,
            updatedAt = T0,
        )
    private val personal = ClearList(id = id(2), name = "Chores", createdAt = T0, updatedAt = T0)
    private val milk = ListItem(id = id(10), name = "Milk", sortOrder = 0, createdAt = T0)
    private val eggs = ListItem(id = id(11), name = "Eggs", sortOrder = 1, createdAt = T0)
    private val bread = ListItem(id = id(12), name = "Bread", sortOrder = 2, createdAt = T0)

    private val me = AssignablePerson("Xavi", ACCOUNT_A, "#5856D6", isMe = true)
    private val sam = AssignablePerson("Sam", "5A5A5A5A-0000-4000-8000-000000000001", "#FF6B6B")
    private val grandma = AssignablePerson("Grandma", null, "#2DD4BF")

    private inner class App(
        val db: ClearlistDatabase,
        val engine: SharedListSyncEngine,
        val alerts: ListAlerts,
    ) {
        val store = RoomListStore(db)
        lateinit var auth: AuthClient
        val repository by lazy { ListRepository(store, engine, auth, clock = { now }) }

        suspend fun item(
            list: ClearList,
            itemId: UUID,
        ) = store.items(list.key).single { it.id == itemId }
    }

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.start(seed: suspend RoomListStore.() -> Unit = {}): App {
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        RoomListStore(db).seed()
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
                backgroundScope,
            )
        lateinit var engine: SharedListSyncEngine
        val host =
            object : ListAlertsHost {
                override val isAuthenticated get() = auth.isAuthenticated
                override val accountScope get() = auth.accountScope

                override suspend fun notifyList(
                    listId: UUID,
                    kind: ListAlertKind,
                    itemIds: List<UUID>,
                ): NotifyReply {
                    notified += Triple(listId, kind, itemIds)
                    return NotifyReply(200, "{}")
                }

                override suspend fun registerPushDevice(
                    token: String,
                    environment: String,
                    platform: PushPlatform,
                ) = Unit

                override suspend fun unregisterPushDevice(token: String) = Unit

                override fun hasUnsentItems(listId: UUID) = engine.hasUnsentItems(listId)
            }
        val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
        engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope, alerts)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        return App(db, engine, alerts).also { it.auth = auth }
    }

    private suspend fun RoomListStore.put(
        list: ClearList,
        vararg items: ListItem,
    ) = insertList(list, items.toList())

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content

    @Test
    fun `giving an item to a member sends who together, updates the list, and the feed says who it went to`() =
        runTest {
            val app = start { put(shared, milk) }

            val given = app.repository.assign(shared, milk.id, sam)!!
            runCurrent()

            assertEquals("Sam", given.assignedTo)
            assertEquals(sam.userId!!.lowercase(), given.assignedToUserId)
            assertEquals(given, app.item(shared, milk.id))
            val (patched, patch) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("assignee_id", "assignee_name"), patch.keys)
            assertEquals(sam.userId!!.lowercase(), patch.text("assignee_id"))
            assertEquals("Sam", patch.text("assignee_name"))
            assertEquals(listOf(Logged(ActivityAction.ASSIGNED, "Milk", "Sam")), backend.activity)
            assertEquals(now, app.store.list(shared.key)?.updatedAt)
        }

    @Test
    fun `claiming an item says claimed, and giving it to nobody clears both with explicit nulls`() =
        runTest {
            val app = start { put(shared, milk) }

            app.repository.assign(shared, milk.id, me)
            runCurrent()
            assertEquals(
                ACCOUNT_A,
                backend.patches
                    .last()
                    .second
                    .text("assignee_id"),
            )
            assertEquals(Logged(ActivityAction.CLAIMED, "Milk"), backend.activity.last())

            val nobody = app.repository.assign(shared, milk.id, null)!!
            runCurrent()
            assertNull(nobody.assigneeKey)
            val cleared = backend.patches.last().second
            assertEquals(setOf("assignee_id", "assignee_name"), cleared.keys)
            assertEquals(JsonNull, cleared["assignee_id"])
            assertEquals(JsonNull, cleared["assignee_name"])
            assertEquals(Logged(ActivityAction.UNASSIGNED, "Milk"), backend.activity.last())
        }

    @Test
    fun `someone without the app goes by name alone`() =
        runTest {
            val app = start { put(shared, milk) }

            app.repository.assign(shared, milk.id, grandma)
            runCurrent()

            val patch = backend.patches.single().second
            assertEquals(JsonNull, patch["assignee_id"])
            assertEquals("Grandma", patch.text("assignee_name"))
            assertEquals(listOf(Logged(ActivityAction.ASSIGNED, "Milk", "Grandma")), backend.activity)
        }

    @Test
    fun `a member an item is given to is told once the pause is over, and claiming tells nobody`() =
        runTest {
            val app = start { put(shared, milk, eggs) }

            app.repository.assign(shared, eggs.id, me)
            app.repository.assign(shared, milk.id, sam)
            runCurrent()
            advanceTimeBy(ListAlerts.GIVEN_PAUSE - 1.seconds)
            runCurrent()
            assertTrue(notified.isEmpty())

            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(listOf(Triple(shared.id, ListAlertKind.GIVEN, listOf(milk.id))), notified)
            // Handing it to someone without the app tells nobody either.
            app.repository.assign(shared, milk.id, grandma)
            advanceTimeBy(ListAlerts.GIVEN_PAUSE * 2)
            runCurrent()
            assertEquals(1, notified.size)
        }

    @Test
    fun `giving several out at once sends each that changed once, with no feed entries`() =
        runTest {
            val app = start { put(shared, milk, eggs.assignedTo(sam), bread) }

            val changed = app.repository.assignAll(shared, mapOf(milk.id to sam, eggs.id to sam, bread.id to grandma))
            runCurrent()

            assertEquals(listOf(milk.id, bread.id), changed.map { it.id })
            assertEquals(setOf(milk.id, bread.id), backend.patches.map { it.first }.toSet())
            assertEquals(2, backend.patches.size)
            assertTrue(backend.activity.isEmpty())
            assertEquals("Grandma", app.item(shared, bread.id).assignedTo)
            assertEquals(now, app.store.list(shared.key)?.updatedAt)
        }

    @Test
    fun `clearing who's getting what sends each given item back to nobody, and an unchanged list stays as it was`() =
        runTest {
            val app = start { put(shared, milk.assignedTo(sam), eggs.assignedTo(grandma), bread) }

            app.repository.assignAll(shared, listOf(milk, eggs, bread).associate { it.id to null })
            runCurrent()

            assertEquals(setOf(milk.id, eggs.id), backend.patches.map { it.first }.toSet())
            assertTrue(backend.patches.all { (_, patch) -> patch["assignee_id"] == JsonNull && patch["assignee_name"] == JsonNull })
            assertTrue(app.store.items(shared.key).all { it.assigneeKey == null })

            // Nothing left to clear: nothing is written or sent.
            backend.patches.clear()
            assertTrue(app.repository.assignAll(shared, listOf(milk, eggs, bread).associate { it.id to null }).isEmpty())
            runCurrent()
            assertTrue(backend.patches.isEmpty())
        }

    @Test
    fun `a view-only copy can't give anything out`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val app = start { put(viewer, milk) }

            assertNull(app.repository.assign(viewer, milk.id, me))
            assertTrue(app.repository.assignAll(viewer, mapOf(milk.id to sam)).isEmpty())
            runCurrent()

            assertNull(app.item(viewer, milk.id).assigneeKey)
            assertTrue(backend.requests().isEmpty())
            assertTrue(backend.activity.isEmpty())
        }

    @Test
    fun `on a personal list items go to household people, and nothing is sent`() =
        runTest {
            val app = start { put(personal, milk) }

            app.repository.assign(personal, milk.id, grandma)
            runCurrent()

            assertEquals("Grandma", app.item(personal, milk.id).assignedTo)
            assertNull(app.item(personal, milk.id).assignedToUserId)
            assertTrue(backend.requests().isEmpty())
            assertTrue(notified.isEmpty())
        }

    @Test
    fun `household people are saved oldest first`() =
        runTest {
            val app = start()
            val jo = HouseholdMember(id = id(50), name = "Jo", colorHex = "#2DD4BF", createdAt = T0)
            val kim = jo.copy(id = id(51), name = "Kim", createdAt = T0.plusSeconds(1))

            app.store.saveHouseholdMember(kim)
            app.store.saveHouseholdMember(jo)
            app.store.saveHouseholdMember(jo.copy(colorHex = "#FF6B6B"))

            val members = app.store.householdMembers().first()
            assertEquals(listOf("Jo", "Kim"), members.map { it.name })
            assertEquals("#FF6B6B", members.first().colorHex)
        }

    private fun ListItem.assignedTo(person: AssignablePerson) =
        copy(assignedTo = person.name, assignedToUserId = person.userId?.lowercase())
}
