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
import com.mwbm.clearlist.core.network.RecipeWire
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Stop Sharing on a meal plan (iOS `stoppingSharingKeepsTheRecipeLinksUnderTheirIDs`). */
@OptIn(ExperimentalCoroutinesApi::class)
class RecipeStopSharingTest {
    private val server = FakeBackend()

    private suspend fun TestScope.engine(store: InMemoryStore): SharedListSyncEngine {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, server, store, InMemoryPreferenceStore(), backgroundScope)
        server.offline = true
        engine.configure()
        runCurrent()
        server.offline = false
        return engine
    }

    private fun ok(body: String) = HttpResponse(200, body)

    private fun low(id: UUID) = id.toString().lowercase()

    @Test
    fun `stopping sharing keeps the recipe links under their ids, but not someone else's recipe`() =
        runTest(UnconfinedTestDispatcher()) {
            val list =
                ClearList(
                    name = "Week",
                    layout = ProjectLayout.PROJECT,
                    projectType = "meal_plan",
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.OWNER,
                    shareOwnerId = "user-a",
                )
            val store = InMemoryStore().apply { put(list) }
            val engine = engine(store)
            val mine = UUID.randomUUID()
            val mineRecipe = UUID.randomUUID()
            val theirs = UUID.randomUUID()

            fun row(
                link: UUID,
                target: UUID,
            ) = """{"id":"${low(link)}","role":"menu","state":"open","kind":"recipe","targetId":"${low(target)}","name":"Pie"}"""
            server.projectReply = { path ->
                when (path) {
                    ProjectWire.LINKS_PATH ->
                        ok("""{"canEdit":true,"links":[${row(mine, mineRecipe)},${row(theirs, UUID.randomUUID())}]}""")
                    RecipeWire.LINKED_PATH ->
                        ok(
                            """{"recipes":[{"linkId":"${low(theirs)}","recipeId":"${low(UUID.randomUUID())}","name":"Pie",
                               "revision":1,"mine":false}]}""",
                        )
                    else -> HttpResponse(404, "")
                }
            }
            engine.projectLinks.recipes.refresh(list.id)
            assertTrue(engine.projectLinks.readBeforeUnsharing(list.id))
            engine.projectLinks.keepOnDevice(list.id)
            assertEquals(
                listOf(LocalProjectLink(mine, ProjectRole.MENU, LocalProjectLink.Kind.RECIPE, mineRecipe)),
                store.lists.getValue(list.id).projectLinks,
            )
        }
}
