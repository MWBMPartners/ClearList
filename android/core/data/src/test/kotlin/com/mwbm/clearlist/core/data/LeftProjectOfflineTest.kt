package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Edits queued offline for a project the person has since left (iOS `LeftProjectOfflineTests`, ClearList V2 G12). */
@OptIn(ExperimentalCoroutinesApi::class)
class LeftProjectOfflineTest {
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
            shareRole = ShareRole.EDITOR,
            shareOwnerId = "someone",
        )
    private val invite = ListItem(name = "Invite", sortOrder = 0)
    private val cook = ListItem(name = "Cook", sortOrder = 1)

    private fun row(item: ListItem) =
        RemoteListItem(
            id = item.id.toString(),
            listId = project.id.toString(),
            name = item.name,
            emoji = item.emoji,
            quantity = item.quantity,
            unit = item.unit,
            category = item.category.raw,
            sortOrder = item.sortOrder,
            isChecked = false,
            updatedAt = "2026-12-22T09:00:00+00:00",
        )

    /** Back online, the pull sees the removal before anything queued is sent: nothing is written and the edits are dropped. */
    @Test
    fun `queued edits are dropped and never written`() =
        runTest(UnconfinedTestDispatcher()) {
            store.put(project, invite, cook)
            server.remoteLists[project.id] =
                RemoteList(
                    id = project.id.toString(),
                    userId = "someone",
                    name = project.name,
                    emoji = project.emoji,
                    listType = project.listType.raw,
                    accentColorHex = project.accentColorHex,
                    updatedAt = "2026-12-22T09:00:00+00:00",
                    layout = project.layout,
                )
            server.remoteItems[project.id] = listOf(row(invite), row(cook))
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val engine = SharedListSyncEngine(auth, server, store, prefs, backgroundScope)
            engine.configure()
            runCurrent()

            server.offline = true
            val renamed = invite.copy(name = "Invite everyone")
            val added = ListItem(name = "Tidy", sortOrder = 2)
            store.put(project, renamed, added)
            engine.pushItem(renamed, project)
            engine.itemAdded(added, project)
            engine.itemWillBeDeleted(cook, project)
            store.items.remove(cook.id)
            val birthday = project.copy(name = "Birthday")
            store.put(birthday)
            engine.pushListMetadata(birthday)
            runCurrent()
            assertTrue(engine.pendingUpserts.isNotEmpty())

            // RLS no longer shows the row.
            server.remoteLists.clear()
            server.remoteItems.clear()
            server.offline = false
            server.calls.clear()
            server.upserted.clear()
            server.patches.clear()
            server.metadataPatches.clear()
            engine.handleForeground()
            runCurrent()

            val reads = server.requests().toSet() - setOf("myShares", "list")
            assertEquals(emptySet(), reads, "only reads: ${server.requests()}")
            assertTrue(server.upserted.isEmpty() && server.patches.isEmpty() && server.metadataPatches.isEmpty())
            assertTrue(engine.pendingUpserts.isEmpty() && engine.journal.entries.isEmpty())
            // The copy stays, read only.
            assertEquals(ShareRole.REVOKED, store.lists.getValue(project.id).shareRole)
            assertEquals("Tidy", store.item(added.id)?.name)

            // Nothing comes back on the next foreground either.
            server.calls.clear()
            engine.handleForeground()
            runCurrent()
            assertEquals(emptySet(), server.requests().toSet() - setOf("myShares", "list"))
        }
}
