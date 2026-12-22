package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Projects through the sync engine, with and without the server's migration (iOS `ProjectSyncTests`). */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectSyncTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val server = FakeBackend()
    private val project =
        ClearList(
            name = "Party",
            layout = ProjectLayout.PROJECT,
            projectType = "dinner_party",
            isSharedRemotely = true,
            sharedAccountScope = "user-a",
            shareRole = ShareRole.OWNER,
            shareOwnerId = "user-a",
        )

    private fun row(
        list: ClearList,
        layout: String? = list.layout,
        type: String? = RemoteList.NO_COLUMN,
        minor: Long? = null,
        currency: String? = null,
    ) = RemoteList(
        id = list.id.toString(),
        userId = "user-a",
        name = list.name,
        emoji = list.emoji,
        listType = list.listType.raw,
        accentColorHex = list.accentColorHex,
        updatedAt = "2026-12-22T09:00:00+00:00",
        layout = layout,
        projectTypeColumn = type,
        projectBudgetMinor = minor,
        projectBudgetCurrency = currency,
    )

    private suspend fun TestScope.engine(): SharedListSyncEngine {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, server, store, prefs, backgroundScope)
        // Unreachable while it starts, so only what a test asks for reaches the server.
        server.offline = true
        engine.configure()
        runCurrent()
        server.offline = false
        server.calls.clear()
        return engine
    }

    private val stored get() = store.lists.getValue(project.id)

    private fun projectKeys(fields: JsonObject) = fields.keys.filter { it.startsWith("project_") }.toSet()

    @Test
    fun `an old server takes the rest of an edit and the project stays on the device`() =
        runTest(UnconfinedTestDispatcher()) {
            store.put(project)
            val engine = engine()
            server.metadataFailure =
                SupabaseError.http(400, """{"code":"PGRST204","message":"Could not find the 'project_type' column"}""")
            val edited = project.copy(name = "Birthday", projectBudgetMinor = 4_000, projectBudgetCurrency = "GBP")
            store.put(edited)
            engine.pushListMetadata(edited)
            runCurrent()
            val sent = server.metadataPatches.single().second
            assertEquals(JsonPrimitive("Birthday"), sent["name"])
            assertEquals(emptySet(), projectKeys(sent))
            assertEquals(4_000, stored.projectBudgetMinor)
            assertEquals("dinner_party", stored.projectType)
        }

    @Test
    fun `a pull without the columns keeps the project, and once they exist the device's are sent`() =
        runTest(UnconfinedTestDispatcher()) {
            store.put(project.copy(projectBudgetMinor = 900, projectBudgetCurrency = "GBP"))
            val engine = engine()
            server.remoteLists[project.id] = row(project)
            engine.reconcile(project.id)
            runCurrent()
            assertEquals(900, stored.projectBudgetMinor)
            assertEquals("dinner_party", stored.projectType)

            // The migration arrives: the server's columns are empty, and no baseline ever held the device's (iOS `merging`).
            server.remoteLists[project.id] = row(project, type = "meal_plan")
            engine.reconcile(project.id)
            runCurrent()
            assertEquals("dinner_party", stored.projectType)
            assertEquals(900, stored.projectBudgetMinor)
        }

    @Test
    fun `a pull with the columns sets the project, and a later change replaces it`() =
        runTest(UnconfinedTestDispatcher()) {
            store.put(project)
            val engine = engine()
            server.remoteLists[project.id] = row(project, type = "dinner_party", minor = 900, currency = "GBP")
            engine.reconcile(project.id)
            runCurrent()
            assertEquals(900, stored.projectBudgetMinor)

            server.remoteLists[project.id] = row(project, type = "meal_plan", minor = 1_500, currency = "EUR")
            engine.reconcile(project.id)
            runCurrent()
            assertEquals("meal_plan", stored.projectType)
            assertEquals(1_500, stored.projectBudgetMinor)
            assertEquals("EUR", stored.projectBudgetCurrency)
        }

    @Test
    fun `an older app turning a project into something else leaves what it was`() =
        runTest(UnconfinedTestDispatcher()) {
            store.put(project)
            val engine = engine()
            server.remoteLists[project.id] = row(project, type = "dinner_party", minor = 900, currency = "GBP")
            engine.reconcile(project.id)
            runCurrent()
            server.remoteLists[project.id] = row(project, layout = null, type = "dinner_party", minor = 900, currency = "GBP")
            engine.reconcile(project.id)
            runCurrent()
            assertTrue(stored.wasProject && !stored.isProject)
            assertEquals(900, stored.projectBudgetMinor)
        }

    @Test
    fun `a stale write keeps only what this device changed`() =
        runTest(UnconfinedTestDispatcher()) {
            val budgeted = project.copy(projectBudgetMinor = 900, projectBudgetCurrency = "GBP")
            store.put(budgeted)
            val engine = engine()
            server.remoteLists[project.id] = row(project, type = "dinner_party", minor = 900, currency = "GBP")
            engine.reconcile(project.id)
            runCurrent()

            // Changed here while offline; the type changed elsewhere meanwhile.
            server.offline = true
            val edited = stored.copy(projectBudgetMinor = 1_200)
            store.put(edited)
            engine.pushListMetadata(edited)
            runCurrent()
            server.offline = false
            server.remoteLists[project.id] = row(project, type = "meal_plan", minor = 900, currency = "GBP")
            engine.reconcile(project.id)
            runCurrent()
            assertEquals("meal_plan", stored.projectType)
            assertEquals(1_200, stored.projectBudgetMinor)

            engine.pushListMetadata(stored)
            runCurrent()
            val sent = server.metadataPatches.last().second
            assertEquals(setOf("project_budget_minor", "project_budget_currency"), projectKeys(sent))
        }

    @Test
    fun `a server without the link functions hides links`() =
        runTest(UnconfinedTestDispatcher()) {
            store.put(project)
            val engine = engine()
            server.projectReply = { HttpResponse(404, """{"code":"PGRST202"}""") }
            engine.projectLinks.refresh(project.id)
            assertTrue(engine.projectLinks.isUnavailable.value)
            assertTrue(
                engine.projectLinks.links.value
                    .isEmpty(),
            )
        }

    @Test
    fun `a private link holds nothing but its role, and a link touching the row is read again`() =
        runTest(UnconfinedTestDispatcher()) {
            store.put(project)
            val engine = engine()
            server.projectReply = {
                HttpResponse(200, """{"canEdit":false,"links":[{"id":"${UUID.randomUUID()}","role":"menu","state":"private"}]}""")
            }
            val touched =
                RealtimePostgresChange(
                    RealtimePostgresChange.Kind.UPDATE,
                    "grocery_lists",
                    JsonObject(mapOf("id" to JsonPrimitive(project.id.toString()), "last_modified_by" to JsonPrimitive("user-a"))),
                    JsonObject(emptyMap()),
                )
            engine.handleRemoteChange(touched, project.id)
            runCurrent()
            val link =
                engine.projectLinks.links.value
                    .getValue(project.id)
                    .links
                    .single()
            assertEquals(ProjectWire.Link(link.id, ProjectRole.MENU, ProjectWire.Link.State.PRIVATE), link)
        }

    @Test
    fun `sharing uploads the target then the link, and shares nothing else`() =
        runTest(UnconfinedTestDispatcher()) {
            val shopping = ClearList(name = "Shop")
            val personal = project.copy(isSharedRemotely = false, sharedAccountScope = null, shareRole = null, shareOwnerId = null)
            store.put(personal)
            store.put(shopping)
            val engine = engine()
            engine.projectLinks.add(shopping.id, ProjectRole.SHOPPING, project.id)
            assertTrue(server.calls.isEmpty())
            assertEquals(listOf(shopping.id), stored.projectLinks.map { it.target })

            store.put(stored.copy(isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER))
            engine.projectLinks.uploadPending(project.id)
            runCurrent()
            assertEquals(listOf("listRow", "project"), server.calls.take(2))
            val add = server.projectCalls.first()
            assertEquals(ProjectWire.ADD_PATH, add.first)
            assertEquals(JsonPrimitive(shopping.id.toString()), add.second["p_list"])
            assertTrue(stored.projectLinks.isEmpty())
            assertFalse(store.lists.getValue(shopping.id).isSharedRemotely, "an upload shares nothing")
        }

    @Test
    fun `a link that can't be added offline is not queued`() =
        runTest(UnconfinedTestDispatcher()) {
            val shopping = ClearList(name = "Shop", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER)
            store.put(project)
            store.put(shopping)
            val engine = engine()
            server.offline = true
            assertTrue(runCatching { engine.projectLinks.add(shopping.id, ProjectRole.SHOPPING, project.id) }.isFailure)
            assertTrue(stored.projectLinks.isEmpty())
        }

    @Test
    fun `losing access clears the links the device kept`() =
        runTest(UnconfinedTestDispatcher()) {
            val link = LocalProjectLink(role = ProjectRole.OTHER, kind = LocalProjectLink.Kind.RECIPE, target = UUID.randomUUID())
            store.put(project.copy(shareRole = ShareRole.EDITOR, shareOwnerId = "owner-x", projectLinks = listOf(link)))
            val engine = engine()
            // The server no longer shows the row.
            engine.reconcile(project.id)
            runCurrent()
            assertEquals(ShareRole.REVOKED, stored.shareRole)
            assertTrue(stored.projectLinks.isEmpty())
        }

    @Test
    fun `stopping sharing keeps the open links on the device, under a target's new id too`() =
        runTest(UnconfinedTestDispatcher()) {
            val target = UUID.randomUUID()
            val link = UUID.randomUUID()
            val personal = ClearList(name = "Plan", layout = ProjectLayout.PROJECT)
            store.put(project)
            val engine = engine()
            server.projectReply = {
                HttpResponse(
                    200,
                    """{"canEdit":true,"links":[{"id":"$link","role":"menu","state":"open","kind":"list",""" +
                        """"targetId":"$target","name":"Menu"}]}""",
                )
            }
            store.put(
                personal.copy(
                    projectLinks =
                        listOf(LocalProjectLink(role = ProjectRole.OTHER, kind = LocalProjectLink.Kind.LIST, target = project.id)),
                ),
            )
            val newId = engine.stopSharing(project.id)
            assertEquals(
                listOf(link to target),
                store.lists
                    .getValue(newId)
                    .projectLinks
                    .map { it.id to it.target },
            )
            assertEquals(
                listOf(newId),
                store.lists
                    .getValue(personal.id)
                    .projectLinks
                    .map { it.target },
            )
        }

    @Test
    fun `a project whose links can't be read stays shared`() =
        runTest(UnconfinedTestDispatcher()) {
            store.put(project)
            val engine = engine()
            server.projectReply = { HttpResponse(503, "{}") }
            assertFailsWith<SharedListError.StopSharingFailed> { engine.stopSharing(project.id) }
            assertTrue(store.lists.getValue(project.id).isSharedRemotely)
        }
}
