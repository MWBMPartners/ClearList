package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ItemRemoval
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.StoredTick
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

/** What the engine's tests under item rules share: a scripted server under rules, the person and a shared list of groceries. */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class RulesEngineFixture {
    /** [FakeBackend] with the answers a server under rules would give to a removal and a tick. */
    protected class RulesServer(
        val fake: FakeBackend = FakeBackend(),
    ) : SharedListBackend by fake {
        var removal: ItemRemoval = ItemRemoval.REMOVED
        var stored: StoredTick? = null
        val removals = mutableListOf<UUID>()
        var patches = 0

        override suspend fun removeListItem(itemId: UUID): ItemRemoval {
            fake.calls += "delete"
            removals += itemId
            return removal
        }

        override suspend fun patchListItemRowStored(
            itemId: UUID,
            fields: JsonObject,
        ): StoredTick? {
            if (fake.offline) throw java.io.IOException("offline")
            patches++
            return stored
        }
    }

    protected val me = "user-a"
    protected val prefs = InMemoryPreferenceStore()
    protected val store = InMemoryStore()
    protected val server = RulesServer()
    protected val at = Instant.parse("2026-12-18T09:30:00Z")

    protected fun TestScope.engine(): SharedListSyncEngine {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                backgroundScope,
            )
        return SharedListSyncEngine(auth, server, store, prefs, backgroundScope, clock = { at })
    }

    protected fun row(
        item: ListItem,
        listId: UUID,
        by: String = "someone-else",
        checked: Boolean = item.isChecked,
        pendingBy: String? = null,
        deletedAt: String? = null,
        removedKind: String? = null,
    ) = RemoteListItem(
        id = item.id.toString(),
        listId = listId.toString(),
        name = item.name,
        quantity = 1.0,
        unit = "each",
        category = "other",
        sortOrder = item.sortOrder,
        isChecked = checked,
        deletedAt = deletedAt,
        updatedAt = "2026-12-18T09:00:00.000001+00:00",
        userId = by,
        tickPendingBy = pendingBy,
        tickPendingAt = pendingBy?.let { "2026-12-18T09:20:00+00:00" },
        tickPendingName = pendingBy?.let { "Me" },
        removedKind = removedKind,
        removedAt = deletedAt,
    )

    protected data class Setup(
        val list: ClearList,
        val milk: ListItem,
        val bread: ListItem,
    )

    protected fun groceries(
        role: ShareRole = ShareRole.EDITOR,
        rules: ListRules = ListRules.EVERYDAY,
    ): Setup {
        val owner = if (role == ShareRole.OWNER) me else "owner-x"
        val list =
            ClearList(
                name = "Chores",
                isSharedRemotely = true,
                sharedAccountScope = me,
                shareRole = role,
                shareOwnerId = owner,
                rules = rules,
            )
        val milk = ListItem(name = "Milk", sortOrder = 0, addedByUserId = me)
        val bread = ListItem(name = "Bread", sortOrder = 1, addedByUserId = "someone-else")
        store.put(list, milk, bread)
        server.fake.remoteLists[list.id] =
            RemoteList(
                id = list.id.toString(),
                userId = owner,
                name = "Chores",
                emoji = list.emoji,
                listType = list.listType.raw,
                accentColorHex = list.accentColorHex,
                updatedAt = "2026-12-18T09:00:00+00:00",
                ruleTickApproval = rules.tickApproval,
                ruleMembersClear = rules.membersClear,
                ruleMembersDeleteOwn = rules.membersDeleteOwn,
            )
        server.fake.remoteItems[list.id] = listOf(row(milk, list.id, me), row(bread, list.id))
        server.fake.members = listOf(ListShareMember("m-me", list.id.toString(), me, role.name.lowercase()))
        return Setup(list, milk, bread)
    }
}
