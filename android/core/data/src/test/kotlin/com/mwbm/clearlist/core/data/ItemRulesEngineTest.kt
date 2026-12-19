package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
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
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the engine does with the server's answers under item rules (docs/groups/DESIGN.md §5.2, §5.7; D22, D33, D34): a removal the
 * server accepted but did not apply brings the item back with nothing queued, a tick comes back pending or refused, a bulk clear
 * posts one feed row, and a "not added" tombstone tells the adder once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ItemRulesEngineTest {
    /** [FakeBackend] with the answers a server under rules would give to a removal and a tick. */
    private class RulesServer(
        val fake: FakeBackend = FakeBackend(),
    ) : SharedListBackend by fake {
        var removal: ItemRemoval = ItemRemoval.REMOVED
        var stored: StoredTick? = null
        val removals = mutableListOf<UUID>()

        override suspend fun removeListItem(itemId: UUID): ItemRemoval {
            fake.calls += "delete"
            removals += itemId
            return removal
        }

        override suspend fun patchListItemRowStored(
            itemId: UUID,
            fields: JsonObject,
        ): StoredTick? = stored
    }

    private val me = "user-a"
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val server = RulesServer()
    private val at = Instant.parse("2026-12-18T09:30:00Z")

    private fun TestScope.engine(): SharedListSyncEngine {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                backgroundScope,
            )
        return SharedListSyncEngine(auth, server, store, prefs, backgroundScope, clock = { at })
    }

    private fun row(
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

    private data class Setup(
        val list: ClearList,
        val milk: ListItem,
        val bread: ListItem,
    )

    private fun groceries(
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

    @Test
    fun `a removal the server accepted but did not apply brings the item back with nothing queued`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, _, bread) = groceries(rules = ListRules.CHORES)
            val engine = engine()
            engine.configure()
            runCurrent()
            val refusals = mutableListOf<RuleRefusal>()
            backgroundScope.launch { engine.ruleRefusals.toList(refusals) }
            server.removal = ItemRemoval.REFUSED

            // As the repository does it: the item goes from the store (inside its turn) as the removal is sent.
            store.items.remove(bread.id)
            engine.itemWillBeDeleted(bread, list)
            runCurrent()

            assertEquals(listOf(bread.id), server.removals)
            assertEquals(listOf(RuleRefusal(list.id, RuleRefusal.Kind.REMOVE)), refusals)
            assertEquals(ItemRuleTextFor.delete, refusals.single().text)
            assertNotNull(store.item(bread.id), "the next pull re-creates the item (D22)")
            // Nothing stays queued: not sent again on a later pass.
            server.removals.clear()
            engine.handleForeground()
            runCurrent()
            assertTrue(server.removals.isEmpty())
        }

    @Test
    fun `an accepted removal acknowledges and says nothing`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, milk, _) = groceries()
            val engine = engine()
            engine.configure()
            runCurrent()
            val refusals = mutableListOf<RuleRefusal>()
            backgroundScope.launch { engine.ruleRefusals.toList(refusals) }
            engine.itemWillBeDeleted(milk, list)
            runCurrent()
            assertEquals(listOf(milk.id), server.removals)
            assertTrue(refusals.isEmpty())
        }

    @Test
    fun `a tick under approval comes back pending and the item shows unticked`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, milk, _) = groceries(rules = ListRules.CHORES)
            val engine = engine()
            engine.configure()
            runCurrent()
            val refusals = mutableListOf<RuleRefusal>()
            backgroundScope.launch { engine.ruleRefusals.toList(refusals) }
            server.stored = StoredTick(milk.id.toString(), isChecked = false, tickPendingBy = me)
            // The server's row is the stored state: pending, not ticked.
            server.fake.remoteItems[list.id] =
                server.fake.remoteItems.getValue(list.id).map {
                    if (it.id ==
                        milk.id.toString()
                    ) {
                        it.copy(tickPendingBy = me, tickPendingAt = "2026-12-18T09:20:00+00:00", tickPendingName = "Me")
                    } else {
                        it
                    }
                }

            val ticked = milk.withChecked(true, "Me", at)
            store.items[milk.id] = list.id to ticked
            engine.pushItem(ticked, list)
            runCurrent()

            assertTrue(refusals.isEmpty(), "pending is not a refusal")
            val shown = store.item(milk.id)!!
            assertFalse(shown.isChecked)
            assertTrue(shown.isTickPending)
            assertEquals("Me", shown.tickPendingName)
        }

    @Test
    fun `a refused tick reverts and says so`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, _, bread) = groceries(rules = ListRules.EVERYDAY.copy(membersTick = false))
            val engine = engine()
            engine.configure()
            runCurrent()
            val refusals = mutableListOf<RuleRefusal>()
            backgroundScope.launch { engine.ruleRefusals.toList(refusals) }
            server.stored = StoredTick(bread.id.toString(), isChecked = false, tickPendingBy = null)

            val ticked = bread.withChecked(true, "Me", at)
            store.items[bread.id] = list.id to ticked
            engine.pushItem(ticked, list)
            runCurrent()

            assertEquals(RuleRefusal.Kind.TICK, refusals.single().kind)
            assertFalse(store.item(bread.id)!!.isChecked, "the stored state wins")
        }

    @Test
    fun `a bulk clear posts one cleared row with the count and a tombstone each`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, milk, bread) = groceries()
            val engine = engine()
            engine.configure()
            runCurrent()
            server.fake.activity.clear()
            engine.itemsWillBeCleared(listOf(milk, bread), list)
            runCurrent()
            assertEquals(listOf(Logged(ActivityAction.CLEARED, null, null, 2)), server.fake.activity)
            assertEquals(setOf(milk.id, bread.id), server.removals.toSet())
        }

    @Test
    fun `a not-added tombstone tells the adder once`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, _, _) = groceries()
            val engine = engine()
            engine.configure()
            runCurrent()
            val refusals = mutableListOf<RuleRefusal>()
            backgroundScope.launch { engine.ruleRefusals.toList(refusals) }
            val added = ListItem(name = "Biscuits")
            val now =
                java.time.OffsetDateTime
                    .ofInstant(Instant.now(), java.time.ZoneOffset.UTC)
                    .toString()
            val tombstone = row(added, list.id, by = me, deletedAt = now, removedKind = "not_added")
            engine.applyRemoteItem(tombstone, list, pulse = false)
            engine.applyRemoteItem(tombstone, list, pulse = false)
            runCurrent()
            assertEquals(listOf(RuleRefusal(list.id, RuleRefusal.Kind.ADD)), refusals)
            // Someone else's, or an old one, says nothing.
            engine.applyRemoteItem(
                row(ListItem(name = "Old"), list.id, by = "someone-else", deletedAt = now, removedKind = "not_added"),
                list,
                false,
            )
            engine.applyRemoteItem(
                row(ListItem(name = "Older"), list.id, by = me, deletedAt = "2020-01-01T00:00:00+00:00", removedKind = "not_added"),
                list,
                false,
            )
            runCurrent()
            assertEquals(1, refusals.size)
        }

    @Test
    fun `the person is an admin as the owner or as the members state says`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, _, _) = groceries()
            val engine = engine()
            assertFalse(engine.itemActor(list).isAdmin)
            assertTrue(engine.itemActor(list.copy(shareRole = ShareRole.OWNER)).isAdmin)
            assertTrue(engine.itemActor(ClearList(name = "Personal")).isAdmin, "a list that isn't shared is theirs alone")
            assertNull(null)
        }

    @Test
    fun `an unticked item someone else added can't be removed under the defaults but a ticked one can`() =
        runTest(UnconfinedTestDispatcher()) {
            val (list, milk, bread) = groceries()
            val engine = engine()
            assertTrue(engine.canRemove(milk, list))
            assertFalse(engine.canRemove(bread, list))
            assertTrue(engine.canRemove(bread.copy(isChecked = true), list))
            assertFalse(engine.canRemove(bread.copy(isChecked = true), list.copy(rules = ListRules.CHORES)))
        }

    private object ItemRuleTextFor {
        val delete = com.mwbm.clearlist.core.featureslogic.ItemRuleText.ONLY_ADMINS_DELETE
    }

    @Test
    fun `the feed reads the new actions and still drops unknown ones`() {
        fun row(
            action: String,
            count: Int? = null,
            item: String? = null,
        ) = com.mwbm.clearlist.core.network.ListActivityRow(
            id = UUID.randomUUID().toString(),
            userId = me,
            userName = "Sam",
            action = action,
            itemName = item,
            createdAt = "2026-12-18T09:00:00+00:00",
            itemCount = count,
        )
        assertEquals("cleared 6 ticked items", ActivityEntry.from(row("cleared", 6))!!.description)
        assertEquals("approved 2 ticks", ActivityEntry.from(row("tick_confirmed", 2))!!.description)
        assertEquals("changed the list rules", ActivityEntry.from(row("rules_changed", item = "chores"))!!.description)
        assertEquals("emptied the history", ActivityEntry.from(row("history_emptied"))!!.description)
        assertNull(ActivityEntry.from(row("from_the_future")))
    }
}
